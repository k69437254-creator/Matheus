package com.matheus.app.network

import com.matheus.app.core.*

enum class Direction { INBOUND, OUTBOUND }
enum class Transport { TCP, UDP, ICMP, OTHER }
data class Endpoint(val address: String, val port: Int?)
data class PacketObservation(val timestampMs: Long, val direction: Direction, val ipVersion: Int, val transport: Transport, val source: Endpoint, val destination: Endpoint, val bytes: Int)
data class FlowKey(val source: Endpoint, val destination: Endpoint, val transport: Transport)
data class FlowSnapshot(
    val key: FlowKey,
    val packets: Long,
    val bytes: Long,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val inboundPackets: Long = 0,
    val outboundPackets: Long = 0
)

/** Parses captured IPv4 packet bytes only; it does not capture traffic or provide a VPN. */
class NetworkPacketParser(private val maxPacketBytes: Int = 65_535) {
    init { require(maxPacketBytes >= 20) }

    fun parse(packet: ByteArray, timestampMs: Long, direction: Direction): Result<PacketObservation> = runCatching {
        require(packet.size >= 20 && packet.size <= maxPacketBytes) { "IPv4 packet size outside configured bounds" }
        val version = u(packet[0]) ushr 4
        require(version == 4) { if (version == 6) "IPv6 is unsupported by this IPv4 parser" else "Invalid IP version" }
        val ihl = (u(packet[0]) and 0x0f) * 4
        require(ihl >= 20 && ihl <= packet.size) { "Invalid IPv4 IHL" }
        val totalLength = (u(packet[2]) shl 8) or u(packet[3])
        require(totalLength >= ihl && totalLength <= packet.size) { "Truncated or invalid IPv4 total length" }
        val protocol = u(packet[9])
        val sourceAddress = (12..15).joinToString(".") { u(packet[it]).toString() }
        val destinationAddress = (16..19).joinToString(".") { u(packet[it]).toString() }
        val transport = when (protocol) { 6 -> Transport.TCP; 17 -> Transport.UDP; 1 -> Transport.ICMP; else -> Transport.OTHER }
        val fragmentField = (u(packet[6]) shl 8) or u(packet[7])
        val fragmentOffset = fragmentField and 0x1fff
        val moreFragments = (fragmentField and 0x2000) != 0
        val payloadBytes = totalLength - ihl
        val canReadPorts = fragmentOffset == 0 && (transport == Transport.TCP || transport == Transport.UDP)
        var sourcePort: Int? = null
        var destinationPort: Int? = null
        if (canReadPorts) {
            require(payloadBytes >= 4) { "Truncated transport ports" }
            sourcePort = (u(packet[ihl]) shl 8) or u(packet[ihl + 1])
            destinationPort = (u(packet[ihl + 2]) shl 8) or u(packet[ihl + 3])
            if (transport == Transport.TCP) {
                require(payloadBytes >= 20) { "Truncated TCP header" }
                val dataOffset = (u(packet[ihl + 12]) ushr 4) * 4
                require(dataOffset >= 20) { "Invalid TCP data offset" }
                require(dataOffset <= payloadBytes) { "TCP header or options exceed IPv4 payload" }
            } else {
                require(payloadBytes >= 8) { "Truncated UDP header" }
                val udpLength = (u(packet[ihl + 4]) shl 8) or u(packet[ihl + 5])
                require(udpLength >= 8) { "Invalid UDP length" }
                if (!moreFragments) require(udpLength <= payloadBytes) { "UDP length exceeds IPv4 payload" }
            }
        }
        PacketObservation(timestampMs, direction, 4, transport, Endpoint(sourceAddress, sourcePort), Endpoint(destinationAddress, destinationPort), totalLength)
    }

    private fun u(value: Byte) = value.toInt() and 0xff
}

/** Bidirectional 5-tuple aggregation with bounded state, per-direction totals and deterministic idle expiry. */
class FlowAggregator(
    private val maxFlows: Int = 1000,
    private val idleTimeoutMs: Long = 5 * 60 * 1000L
) {
    private val values = linkedMapOf<FlowKey, FlowSnapshot>()
    init { require(maxFlows > 0); require(idleTimeoutMs >= 0) }

    @Synchronized fun accept(packet: PacketObservation): FlowSnapshot {
        cleanupExpired(packet.timestampMs)
        val forward = FlowKey(packet.source, packet.destination, packet.transport)
        val reverse = FlowKey(packet.destination, packet.source, packet.transport)
        val key = if (compare(forward, reverse) <= 0) forward else reverse
        val old = values[key]
        val next = if (old == null) FlowSnapshot(
            key, 1, packet.bytes.toLong(), packet.timestampMs, packet.timestampMs,
            inboundPackets = if (packet.direction == Direction.INBOUND) 1 else 0,
            outboundPackets = if (packet.direction == Direction.OUTBOUND) 1 else 0
        ) else old.copy(
            packets = old.packets + 1,
            bytes = old.bytes + packet.bytes,
            firstSeenMs = minOf(old.firstSeenMs, packet.timestampMs),
            lastSeenMs = maxOf(old.lastSeenMs, packet.timestampMs),
            inboundPackets = old.inboundPackets + if (packet.direction == Direction.INBOUND) 1 else 0,
            outboundPackets = old.outboundPackets + if (packet.direction == Direction.OUTBOUND) 1 else 0
        )
        if (old == null && values.size >= maxFlows) values.remove(values.keys.first())
        values[key] = next
        return next
    }

    /** Removes flows idle for at least [idleTimeoutMs] at [nowMs], returning the number removed. */
    @Synchronized fun cleanupExpired(nowMs: Long): Int {
        var removed = 0
        val iterator = values.entries.iterator()
        while (iterator.hasNext()) {
            val flow = iterator.next().value
            // Earlier/out-of-order timestamps cannot expire a flow. Unsigned comparison avoids
            // overflow when a valid increasing timestamp pair spans the signed Long boundary.
            val expired = nowMs > flow.lastSeenMs &&
                java.lang.Long.compareUnsigned(nowMs - flow.lastSeenMs, idleTimeoutMs) >= 0
            if (expired) { iterator.remove(); removed++ }
        }
        return removed
    }

    @Synchronized fun snapshot(): List<FlowSnapshot> = values.values.toList()
    private fun compare(a: FlowKey, b: FlowKey): Int =
        compareValuesBy(a, b, { it.source.address }, { it.source.port ?: -1 }, { it.destination.address }, { it.destination.port ?: -1 }, { it.transport.name })
}
