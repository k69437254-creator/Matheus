package com.matheus.app.apk

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bounded parser for Android's compiled XML (AXML) chunks used by APK AndroidManifest.xml. */
object BinaryAndroidManifestParser {
    data class ManifestInfo(
        val packageName: String?, val versionCode: String?, val versionName: String?,
        val minSdk: String?, val targetSdk: String?, val permissions: List<String>,
        val components: List<Component>, val metadata: Map<String, String>,
        val debuggable: Boolean? = null, val allowBackup: Boolean? = null,
        val usesCleartextTraffic: Boolean? = null, val networkSecurityConfig: String? = null
    )
    data class Component(
        val type: String, val name: String, val exported: Boolean?, val permission: String?,
        val intentFilters: List<IntentFilter>
    )
    data class IntentFilter(val actions: List<String>, val categories: List<String>, val data: List<Map<String, String>>) {
        val deepLinks: List<String> get() = data.mapNotNull { d ->
            val scheme = d["scheme"] ?: return@mapNotNull null
            buildString { append(scheme); d["host"]?.let { append("://").append(it) }; d["port"]?.let { append(':').append(it) }; d["path"]?.let { append(it) } }
        }
    }

    private const val RES_XML = 0x0003
    private const val STRING_POOL = 0x0001
    private const val START_ELEMENT = 0x0102
    private const val END_ELEMENT = 0x0103
    private const val UTF8_FLAG = 0x00000100
    private const val MAX_STRINGS = 100_000
    private const val MAX_NODES = 200_000

    fun parse(bytes: ByteArray): ManifestInfo {
        require(bytes.size >= 8) { "AndroidManifest.xml أصغر من ترويسة AXML" }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(u16(b, 0) == RES_XML) { "AndroidManifest.xml ليس Binary Android XML مدعوماً" }
        val rootSize = u32(b, 4)
        require(rootSize in 8..bytes.size) { "حجم AXML غير صالح" }
        var p = u16(b, 2)
        require(p >= 8) { "ترويسة AXML غير صالحة" }
        var strings = emptyList<String>()
        var packageName: String? = null; var versionCode: String? = null; var versionName: String? = null
        var minSdk: String? = null; var targetSdk: String? = null
        val permissions = linkedSetOf<String>()
        val components = mutableListOf<Component>()
        val metadata = linkedMapOf<String, String>()
        var appDepth = -1
        var debuggable: Boolean? = null; var allowBackup: Boolean? = null
        var usesCleartextTraffic: Boolean? = null; var networkSecurityConfig: String? = null
        var currentComponent = -1
        var currentFilter = -1
        val tags = ArrayDeque<String>()
        var nodes = 0
        while (p < rootSize) {
            require(p + 8 <= rootSize) { "جزء AXML مبتور عند $p" }
            val type = u16(b, p); val header = u16(b, p + 2); val size = u32(b, p + 4)
            require(header >= 8 && size >= header && p + size <= rootSize) { "حجم chunk غير صالح عند $p" }
            when (type) {
                STRING_POOL -> strings = parseStringPool(b, p, header, size)
                START_ELEMENT -> {
                    require(++nodes <= MAX_NODES) { "عدد عقد Manifest يتجاوز الحد" }
                    require(size >= 36) { "عقدة start-element مبتورة" }
                    val ns = string(strings, u32(b, p + 16))
                    val tag = string(strings, u32(b, p + 20)) ?: error("اسم عنصر XML مفقود")
                    val attrStart = u16(b, p + 24); val attrSize = u16(b, p + 26); val attrCount = u16(b, p + 28)
                    require(attrSize >= 20 && attrCount <= 10_000) { "جدول خصائص XML غير صالح" }
                    val attrsOffset = p + 16 + attrStart
                    require(attrsOffset + attrCount.toLong() * attrSize <= p + size) { "خصائص XML تتجاوز حدود العقدة" }
                    val attrs = linkedMapOf<String, String>()
                    repeat(attrCount) { i ->
                        val a = attrsOffset + i * attrSize
                        val attrNs = string(strings, u32(b, a)); val name = string(strings, u32(b, a + 4)) ?: return@repeat
                        val raw = string(strings, u32(b, a + 8))
                        val valueType = b.get(a + 15).toInt() and 0xff
                        val valueData = u32(b, a + 16)
                        attrs[if (attrNs == "http://schemas.android.com/apk/res/android") "android:$name" else name] = raw ?: formatTyped(valueType, valueData, strings)
                    }
                    when (tag) {
                        "manifest" -> { packageName = attrs["package"]; versionCode = attrs["android:versionCode"]; versionName = attrs["android:versionName"] }
                        "uses-sdk" -> { minSdk = attrs["android:minSdkVersion"]; targetSdk = attrs["android:targetSdkVersion"] }
                        "uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m" -> attrs["android:name"]?.let(permissions::add)
                        "application" -> {
                            appDepth = tags.size
                            debuggable = attrs["android:debuggable"]?.let(::parseBoolean)
                            allowBackup = attrs["android:allowBackup"]?.let(::parseBoolean)
                            usesCleartextTraffic = attrs["android:usesCleartextTraffic"]?.let(::parseBoolean)
                            networkSecurityConfig = attrs["android:networkSecurityConfig"]
                        }
                        "activity", "activity-alias", "service", "receiver", "provider" -> {
                            val name = attrs["android:name"] ?: attrs["name"]
                            if (name != null) {
                                val normalized = if (name.startsWith(".")) (packageName.orEmpty() + name) else if (!name.contains('.') && !packageName.isNullOrBlank()) "${packageName}.$name" else name
                                components += Component(tag, normalized, attrs["android:exported"]?.let(::parseBoolean), attrs["android:permission"], emptyList())
                                currentComponent = components.lastIndex
                            }
                        }
                        "intent-filter" -> if (currentComponent >= 0) {
                            val old = components[currentComponent]
                            components[currentComponent] = old.copy(intentFilters = old.intentFilters + IntentFilter(emptyList(), emptyList(), emptyList()))
                            currentFilter = components[currentComponent].intentFilters.lastIndex
                        }
                        "action" -> attrs["android:name"]?.let { updateFilter(components, currentComponent, currentFilter) { f -> f.copy(actions = f.actions + it) } }
                        "category" -> attrs["android:name"]?.let { updateFilter(components, currentComponent, currentFilter) { f -> f.copy(categories = f.categories + it) } }
                        "data" -> {
                            val data = attrs.filterKeys { it.startsWith("android:") }.mapKeys { it.key.removePrefix("android:") }
                            if (data.isNotEmpty()) updateFilter(components, currentComponent, currentFilter) { f -> f.copy(data = f.data + data) }
                        }
                        "meta-data" -> if (appDepth >= 0 && tags.size > appDepth) {
                            val key = attrs["android:name"]
                            val value = attrs["android:value"] ?: attrs["android:resource"]
                            if (key != null && value != null) metadata[key] = value
                        }
                    }
                    tags.addLast(tag)
                }
                END_ELEMENT -> {
                    if (tags.isNotEmpty()) {
                        val ended = tags.removeLast()
                        if (ended in setOf("activity", "activity-alias", "service", "receiver", "provider")) currentComponent = -1
                        if (ended == "intent-filter") currentFilter = -1
                        if (ended == "application") appDepth = -1
                    }
                }
            }
            p += size
        }
        require(strings.isNotEmpty()) { "AXML لا يحتوي على String Pool" }
        require(packageName != null) { "لم يُعثر على عنصر manifest أو package" }
        return ManifestInfo(packageName, versionCode, versionName, minSdk, targetSdk, permissions.toList(), components, metadata, debuggable, allowBackup, usesCleartextTraffic, networkSecurityConfig)
    }

    private inline fun updateFilter(components: MutableList<Component>, ci: Int, fi: Int, transform: (IntentFilter) -> IntentFilter) {
        if (ci < 0 || ci >= components.size || fi < 0) return
        val c = components[ci]; if (fi !in c.intentFilters.indices) return
        components[ci] = c.copy(intentFilters = c.intentFilters.toMutableList().also { it[fi] = transform(it[fi]) })
    }
    private fun parseBoolean(value: String) = value.equals("true", true) || value == "1"
    private fun formatTyped(type: Int, data: Int, strings: List<String>): String = when (type) {
        0x03 -> string(strings, data) ?: ""
        0x12 -> if (data != 0) "true" else "false"
        0x10 -> data.toString()
        0x11, 0x01, 0x02 -> "@0x%08x".format(data)
        else -> data.toString()
    }
    private fun parseStringPool(b: ByteBuffer, p: Int, header: Int, size: Int): List<String> {
        require(header >= 28) { "ترويسة String Pool قصيرة" }
        val count = u32(b, p + 8); val flags = u32(b, p + 16); val stringsStart = u32(b, p + 20)
        require(count in 0..MAX_STRINGS && p + header + count * 4L <= p + size && stringsStart >= header + count * 4 && stringsStart < size) { "String Pool غير صالح" }
        val utf8 = flags and UTF8_FLAG != 0
        return List(count) { i ->
            val off = u32(b, p + header + i * 4); val at = p + stringsStart + off
            require(at >= p + stringsStart && at < p + size) { "إزاحة string خارج Pool" }
            if (utf8) {
                var q = at; val (_, afterChars) = length8(b, q); q = afterChars; val (byteCount, afterBytes) = length8(b, q); q = afterBytes
                require(q + byteCount < p + size) { "نص UTF-8 مبتور" }
                val out = ByteArray(byteCount); val view = b.duplicate(); view.position(q); view.get(out)
                String(out, Charsets.UTF_8)
            } else {
                var q = at; val (chars, next) = length16(b, q); q = next
                require(q + chars * 2L + 2 <= p + size) { "نص UTF-16 مبتور" }
                val out = CharArray(chars); repeat(chars) { out[it] = b.getChar(q + it * 2) }
                String(out)
            }
        }
    }
    private fun length8(b: ByteBuffer, at: Int): Pair<Int, Int> { val x = b.get(at).toInt() and 0xff; return if (x and 0x80 == 0) x to at + 1 else (((x and 0x7f) shl 8) or (b.get(at + 1).toInt() and 0xff)) to at + 2 }
    private fun length16(b: ByteBuffer, at: Int): Pair<Int, Int> { val x = u16(b, at); return if (x and 0x8000 == 0) x to at + 2 else (((x and 0x7fff) shl 16) or u16(b, at + 2)) to at + 4 }
    private fun string(strings: List<String>, index: Int): String? = if (index == -1 || index < 0 || index >= strings.size) null else strings[index]
    private fun u16(b: ByteBuffer, at: Int) = b.getShort(at).toInt() and 0xffff
    private fun u32(b: ByteBuffer, at: Int): Int = b.getInt(at)
}
