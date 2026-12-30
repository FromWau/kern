package com.fromwau.kern.terminal

import java.lang.reflect.Method
import java.lang.reflect.Array as Arrays

private const val FOREIGN = "java.lang.foreign"
private const val STRING = "java.lang.String"

/**
 * The methods of the foreign function API [isatty] is bound with, by the names reflection finds them under. Each is
 * also an entry of the metadata terminal ships for a GraalVM native image, which finds no other.
 */
internal enum class ForeignMethod(
    val owner: String,
    val method: String,
    vararg val parameters: String,
) {
    DESCRIPTOR_OF("$FOREIGN.FunctionDescriptor", "of", "$FOREIGN.MemoryLayout", "$FOREIGN.MemoryLayout[]"),
    DEFAULT_LOOKUP("$FOREIGN.Linker", "defaultLookup"),
    DOWNCALL_HANDLE(
        "$FOREIGN.Linker",
        "downcallHandle",
        "$FOREIGN.MemorySegment",
        "$FOREIGN.FunctionDescriptor",
        "$FOREIGN.Linker\$Option[]",
    ),
    NATIVE_LINKER("$FOREIGN.Linker", "nativeLinker"),
    FIND("$FOREIGN.SymbolLookup", "find", STRING),
    ;

    fun find(): Method = classNamed(owner).getMethod(method, *parameters.map(::classNamed).toTypedArray())
}

/** The constants of the foreign function API [isatty] is bound with, listed in the metadata as [ForeignMethod] is. */
internal enum class ForeignConstant(
    val owner: String,
    val field: String,
) {
    JAVA_INT("$FOREIGN.ValueLayout", "JAVA_INT"),
    ;

    fun read(): Any = classNamed(owner).getField(field).get(null)
}

/** An array of [items] typed as the class [element] names. */
internal fun foreignArray(
    element: String,
    items: List<Any>,
): Any = Arrays.newInstance(classNamed("$FOREIGN.$element"), items.size).also { array ->
    items.forEachIndexed { index, item -> Arrays.set(array, index, item) }
}

/** The class a Java declaration names [name]. */
private fun classNamed(name: String): Class<*> = when {
    // As a literal, since a native image finds by name only what its metadata lists.
    name == STRING -> String::class.java
    name.endsWith("[]") -> Arrays.newInstance(classNamed(name.removeSuffix("[]")), 0).javaClass
    else -> Class.forName(name)
}
