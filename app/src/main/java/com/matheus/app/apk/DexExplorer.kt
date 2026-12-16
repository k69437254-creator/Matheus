package com.matheus.app.apk

import com.android.tools.smali.baksmali.Baksmali
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import java.io.ByteArrayInputStream
import java.io.File

/** Real DEX parser and Baksmali-backed disassembler. Limits are explicit resource guards, never display filters. */
object DexExplorer {
    const val DEFAULT_MAX_DEX_BYTES = 32 * 1024 * 1024
    private const val MAX_STRINGS = 100_000
    private const val MAX_CLASSES = 12_000
    private const val MAX_METHODS = 100_000
    private const val MAX_FIELDS = 150_000
    private const val MAX_INSTRUCTIONS_PER_METHOD = 60_000
    private const val MAX_TOTAL_INSTRUCTIONS = 1_000_000

    data class DexFileIndex(val source: String, val classes: List<DexClass>, val strings: List<String>, val truncated: Boolean)
    data class DexClass(
        val descriptor: String, val packageName: String, val superclass: String?, val interfaces: List<String>,
        val accessFlags: Int, val fields: List<DexField>, val methods: List<DexMethod>, val dependencies: List<String>
    )
    data class DexField(val name: String, val type: String, val accessFlags: Int, val signature: String)
    data class DexMethod(
        val name: String, val signature: String, val accessFlags: Int, val instructionCount: Int,
        val methodReferences: List<String>, val fieldReferences: List<String>, val stringReferences: List<String>,
        val referencedTypes: List<String>
    )

    fun analyze(source: String, bytes: ByteArray, maxDexBytes: Int = DEFAULT_MAX_DEX_BYTES): Result<DexFileIndex> = runCatching {
        require(bytes.isNotEmpty()) { "DEX فارغ: $source" }
        require(bytes.size <= maxDexBytes) { "DEX $source يتجاوز حد التحليل ($maxDexBytes بايت)" }
        val dex = DexBackedDexFile.fromInputStream(Opcodes.getDefault(), ByteArrayInputStream(bytes))
        val stringSection = dex.stringSection
        // StringSection exposes size as a Kotlin property; classes are exposed as an Iterable.
        val stringCountInDex = stringSection.size
        val classDefinitions = dex.classes.toList()
        val strings = ArrayList<String>(minOf(stringCountInDex, MAX_STRINGS))
        val stringCount = minOf(stringCountInDex, MAX_STRINGS)
        repeat(stringCount) { strings += stringSection.get(it) }
        var truncated = stringCountInDex > MAX_STRINGS || classDefinitions.size > MAX_CLASSES
        val classes = ArrayList<DexClass>(minOf(classDefinitions.size, MAX_CLASSES))
        var methodsSeen = 0
        var fieldsSeen = 0
        var instructionsSeen = 0
        for (classDef in classDefinitions.take(MAX_CLASSES)) {
            if (methodsSeen >= MAX_METHODS) { truncated = true; break }
            val fieldDefinitions = classDef.fields.toList()
            val fieldLimit = minOf(fieldDefinitions.size, MAX_FIELDS - fieldsSeen)
            if (fieldLimit < fieldDefinitions.size) truncated = true
            val fields = fieldDefinitions.take(fieldLimit).map { field ->
                fieldsSeen++
                DexField(field.name, field.type, field.accessFlags, "${field.type} ${field.definingClass}->${field.name}")
            }
            val methods = ArrayList<DexMethod>()
            val dependencies = linkedSetOf<String>()
            classDef.superclass?.let(dependencies::add)
            classDef.interfaces.forEach { dependencies.add(it) }
            for (method in classDef.methods) {
                if (methodsSeen >= MAX_METHODS) { truncated = true; break }
                methodsSeen++
                val parameters = method.parameterTypes.joinToString(separator = "") { it.toString() }
                val signature = "${method.definingClass}->${method.name}($parameters)${method.returnType}"
                val methodRefs = linkedSetOf<String>(); val fieldRefs = linkedSetOf<String>()
                val stringRefs = linkedSetOf<String>(); val typeRefs = linkedSetOf<String>()
                var instructionCount = 0
                val implementation = method.implementation
                if (implementation != null) for (instruction in implementation.instructions) {
                    if (instructionsSeen >= MAX_TOTAL_INSTRUCTIONS || instructionCount >= MAX_INSTRUCTIONS_PER_METHOD) {
                        truncated = true
                        break
                    }
                    instructionsSeen++
                    instructionCount++
                    if (instruction is ReferenceInstruction) {
                        when (val reference = instruction.reference) {
                            is MethodReference -> {
                                val ref = "${reference.definingClass}->${reference.name}(${reference.parameterTypes.joinToString("")})${reference.returnType}"
                                if (instruction.opcode.name.startsWith("invoke")) methodRefs += ref
                                dependencies += reference.definingClass
                                reference.parameterTypes.forEach { parameter ->
                                    val descriptor = parameter.toString()
                                    if (descriptor.startsWith("L") || descriptor.startsWith("[")) typeRefs.add(descriptor)
                                }
                                val returnType = reference.returnType.toString()
                                if (returnType.startsWith("L") || returnType.startsWith("[")) typeRefs.add(returnType)
                            }
                            is FieldReference -> {
                                fieldRefs += "${reference.definingClass}->${reference.name}:${reference.type}"
                                dependencies += reference.definingClass
                                if (reference.type.startsWith("L") || reference.type.startsWith("[")) typeRefs += reference.type
                            }
                            is StringReference -> stringRefs += reference.string
                            is TypeReference -> { typeRefs += reference.type; dependencies += reference.type }
                        }
                    }
                }
                methods += DexMethod(method.name, signature, method.accessFlags, instructionCount, methodRefs.toList(), fieldRefs.toList(), stringRefs.toList(), typeRefs.toList())
            }
            fieldDefinitions.forEach { field ->
                dependencies += field.definingClass
                if (field.type.startsWith("L") || field.type.startsWith("[")) dependencies += field.type
            }
            val descriptor = classDef.type
            val packageName = descriptor.removePrefix("L").substringBeforeLast('/', "").replace('/', '.')
            classes += DexClass(descriptor, packageName, classDef.superclass, classDef.interfaces.toList(), classDef.accessFlags, fields, methods, dependencies.filter { it != descriptor }.distinct())
        }
        DexFileIndex(source, classes, strings, truncated)
    }

    /** Returns the exact Baksmali output for one class; offsets and debug/source info are requested. */
    fun disassemble(bytes: ByteArray, classDescriptor: String, maxDexBytes: Int = DEFAULT_MAX_DEX_BYTES): Result<String> = runCatching {
        require(bytes.size in 1..maxDexBytes) { "DEX فارغ أو يتجاوز حد التحليل" }
        require(classDescriptor.matches(Regex("L[A-Za-z0-9_$/-]+;")) && !classDescriptor.contains("..")) { "معرّف class غير صالح" }
        val dex = DexBackedDexFile.fromInputStream(Opcodes.getDefault(), ByteArrayInputStream(bytes))
        require(dex.classes.any { it.type == classDescriptor }) { "Class غير موجود في DEX" }
        val directory = kotlin.io.path.createTempDirectory("matheus-smali-").toFile()
        try {
            val options = BaksmaliOptions().apply { codeOffsets = true; debugInfo = true }
            require(Baksmali.disassembleDexFile(dex, directory, 1, options)) { "Baksmali تعذر عليه تفكيك DEX" }
            val relative = classDescriptor.removePrefix("L").removeSuffix(";") + ".smali"
            val output = File(directory, relative).canonicalFile
            require(output.toPath().startsWith(directory.canonicalFile.toPath())) { "مسار Smali خارج مساحة العمل المؤقتة" }
            require(output.isFile && output.length() <= 32L * 1024 * 1024) { "ملف Smali غير موجود أو يتجاوز حد العرض 32 MiB؛ لم تُرجع نتيجة مبتورة" }
            output.readText(Charsets.UTF_8)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun Iterable<ClassDef>.take(limit: Int): List<ClassDef> = iterator().asSequence().take(limit).toList()
}
