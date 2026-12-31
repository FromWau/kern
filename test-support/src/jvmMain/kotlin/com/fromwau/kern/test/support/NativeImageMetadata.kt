package com.fromwau.kern.test.support

import java.io.File
import java.lang.invoke.MethodType

private const val FOREIGN = "java.lang.foreign."

/** The metadata a GraalVM native image reads from the jar of [artifact], such as `fs-jvm`, or null for none. */
public fun nativeImageMetadataOrNull(artifact: String): String? = DowncallEntry::class.java.classLoader
    .getResource("META-INF/native-image/com.fromwau.kern/$artifact/reachability-metadata.json")
    ?.readText()

/**
 * A C function as native image metadata lists it, which [toString] spells: the [signature] its `FunctionDescriptor`
 * has as a method type, and the options its handle is made with.
 */
public data class DowncallEntry(
    val signature: MethodType,
    val capturesErrno: Boolean,
    val firstVariadicArg: Int? = null,
) {
    override fun toString(): String {
        val parameters = signature.parameterList().joinToString { "\"${it.nativeImageName()}\"" }
        val options = listOfNotNull(
            if (capturesErrno) "\"captureCallState\": true" else null,
            firstVariadicArg?.let { "\"firstVariadicArg\": $it" },
        )
        val chosen = if (options.isEmpty()) "" else options.joinToString(prefix = ", \"options\": {", postfix = "}")
        val returned = signature.returnType().nativeImageName()
        return "{\"returnType\": \"$returned\", \"parameterTypes\": [$parameters]$chosen}"
    }
}

// By name: MemorySegment is newer than the JDK this module is built for.
private fun Class<*>.nativeImageName(): String = when (name) {
    "void" -> "void"
    "int" -> "jint"
    "long" -> "jlong"
    // A struct passed by value is one too, but kern passes none.
    "${FOREIGN}MemorySegment" -> "void*"
    else -> error("name the native image's type for $this here")
}

/** Metadata of these entries, one a line, each of [reflection] and [resources] as it stands in the file. */
public fun nativeImageMetadata(
    downcalls: Collection<DowncallEntry>,
    reflection: List<String> = emptyList(),
    resources: List<String> = emptyList(),
): String {
    val sections = listOfNotNull(
        if (reflection.isEmpty()) null else entryList("reflection", reflection, indent = "  "),
        if (resources.isEmpty()) null else entryList("resources", resources, indent = "  "),
        "  \"foreign\": {\n${entryList("downcalls", downcalls, indent = "    ")}\n  }",
    )
    return sections.joinToString(separator = ",\n", prefix = "{\n", postfix = "\n}\n")
}

private fun entryList(
    name: String,
    entries: Collection<Any>,
    indent: String,
): String = entries.joinToString(
    separator = ",\n",
    prefix = "$indent\"$name\": [\n",
    postfix = "\n$indent]",
) { "$indent  $it" }

/** What sets the downcalls of [metadata] apart from those [needed], each with the calls it is needed for. */
public fun downcallDifferences(
    metadata: String,
    needed: Map<DowncallEntry, List<String>>,
): List<String> {
    val listed = metadata
        .lines()
        .map { it.trim().removeSuffix(",") }
        .filter { it.startsWith("{\"returnType\": ") }
    val wanted = needed.mapKeys { it.key.toString() }
    val missing = (wanted.keys - listed.toSet()).map { "missing: $it for ${wanted.getValue(it).joinToString()}" }
    val surplus = (listed - wanted.keys).map { "surplus: $it" }
    return missing + surplus
}

/** The names of the class files of [known]'s module that hold [text]. */
public fun classesHolding(
    text: String,
    known: Class<*>,
): List<String> = File(known.protectionDomain.codeSource.location.toURI())
    .walk()
    .filter { it.extension == "class" }
    .filter { text in it.readText(Charsets.ISO_8859_1) }
    .map { it.name }
    .toList()

/** A member of the class [owner] looked up by [name]: a method taking [parameters], or a field where they are null. */
public data class ReflectedMember(
    val owner: String,
    val name: String,
    val parameters: List<String>? = null,
)

/**
 * The `reflection` entries [members] need, sorted by name: each owner's, and each foreign function API type they take,
 * an array's element too, since the array is made from it.
 */
public fun reflectionEntries(members: List<ReflectedMember>): List<String> = members
    .flatMap { listOf(it.owner) + it.parameters.orEmpty() }
    .flatMap { listOf(it, it.removeSuffix("[]")) }
    .filter { it.startsWith(FOREIGN) }
    .distinct()
    .sorted()
    .map { type ->
        val owned = members.filter { it.owner == type }
        val fields = owned.filter { it.parameters == null }
        val methods = owned - fields.toSet()
        val listed = listOfNotNull(
            if (fields.isEmpty()) null else ", \"fields\": [${fields.joinToString { "{\"name\": \"${it.name}\"}" }}]",
            if (methods.isEmpty()) null else ", \"methods\": [${methods.joinToString(transform = ::methodEntry)}]",
        )
        listed.joinToString(separator = "", prefix = "{\"type\": \"$type\"", postfix = "}")
    }

private fun methodEntry(method: ReflectedMember): String {
    val parameters = method.parameters.orEmpty().joinToString { "\"$it\"" }
    return "{\"name\": \"${method.name}\", \"parameterTypes\": [$parameters]}"
}
