package com.matheus.app.network

import com.matheus.app.core.*

enum class Direction { INBOUND, OUTBOUND }
enum class Transport { TCP, UDP, ICMP, OTHER }
data class Endpoint(val address: String, val port: Int?)
data class PacketObservation(val timestampMs: Long, val direction: Direction, val ipVersion: Int, val transport: Transport, val source: Endpoint, val destination: Endpoint, val bytes: Int)
data class FlowKey(val source: Endpoint, val destination: Endpoint, val transport: Transport)
data class FlowSnapshot(val key: FlowKey, val packets: Long, val bytes: Long, val firstSeenMs: Long, val lastSeenMs: Long)

class NetworkPacketParser(private val maxPacketBytes: Int = 65_535) {
    fun parse(packet: ByteArray, timestampMs: Long, direction: Direction): Result<PacketObservation> = runCatching {
        require(packet.size in 20..maxPacketBytes) { "حزمة IP غير صالحة" }
        val version=packet[0].toInt().ushr(4); require(version==4) { "IPv6 غير مدعوم في هذا الإصدار" }; val ihl=(packet[0].toInt() and 15)*4; require(ihl>=20 && ihl<=packet.size) { "IHL غير صالح" }
        val total=((packet[2].toInt() and 255) shl 8) or (packet[3].toInt() and 255); require(total in ihl..packet.size) { "طول IP غير صالح" }; val protocol=packet[9].toInt() and 255
        val src=(6..9).joinToString(".") { (packet[it].toInt() and 255).toString() }; val dst=(10..13).joinToString(".") { (packet[it].toInt() and 255).toString() }; val transport=when(protocol){6->Transport.TCP;17->Transport.UDP;1->Transport.ICMP;else->Transport.OTHER}; val ports=if((transport==Transport.TCP||transport==Transport.UDP)&&packet.size>=ihl+4) (((packet[ihl].toInt() and 255) shl 8) or (packet[ihl+1].toInt() and 255)) to (((packet[ihl+2].toInt() and 255) shl 8) or (packet[ihl+3].toInt() and 255)) else null
        PacketObservation(timestampMs,direction,4,transport,Endpoint(src,ports?.first),Endpoint(dst,ports?.second),total)
    }
}

class FlowAggregator(private val maxFlows: Int = 1000) {
    private val values=linkedMapOf<FlowKey,FlowSnapshot>()
    @Synchronized fun accept(packet: PacketObservation): FlowSnapshot { val key=FlowKey(packet.source,packet.destination,packet.transport); val old=values[key]; val next=if(old==null) FlowSnapshot(key,1,packet.bytes.toLong(),packet.timestampMs,packet.timestampMs) else old.copy(packets=old.packets+1,bytes=old.bytes+packet.bytes,lastSeenMs=packet.timestampMs); if(old==null && values.size>=maxFlows) values.remove(values.keys.first()); values[key]=next; return next }
    @Synchronized fun snapshot(): List<FlowSnapshot> = values.values.toList()
}
