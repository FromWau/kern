package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.io.IOException

/**
 * Each [FileError] prints by hand, so a field added later can be left out of its print. Every case is built here by
 * reflection, a value for each field, and its print is checked to name each field.
 */
class FileErrorPrintsJvmTest {
    @Test
    fun `every FileError case is found`() {
        assertTrue(cases().size > 30, "only ${cases().map { it.simpleName }}")
    }

    @Test
    fun `each FileError print names every field of its case`() {
        val unnamed = cases()
            .filter { it !in TERSE }
            .flatMap { case -> unnamedFields(case).map { "${case.simpleName}.$it" } }

        assertEquals(emptyList(), unnamed)
    }

    private fun cases(): List<Class<*>> = concreteBelow(FileError::class.java)
}

// Refused prints as a sentence, `Refused(/srv/app for /srv/app/config: OtherOwner, rwxrwxrwx)`, so it names no field.
private val TERSE = setOf<Class<*>>(FileError.Refused::class.java)

private fun concreteBelow(type: Class<*>): List<Class<*>> {
    val below = type.permittedSubclasses ?: return listOf(type)
    return below.flatMap { concreteBelow(it) }.distinct()
}

/** The fields of [case] its print does not name as `field=` at its own level, not inside a value it prints. */
private fun unnamedFields(case: Class<*>): List<String> {
    val named = topLevelNames(sample(case).toString())
    return case.declaredFields
        .filterNot { Modifier.isStatic(it.modifiers) }
        .map { it.name }
        .filter { it !in named }
}

/** The `name=` names directly inside the outer parentheses of [printed], as `Case(a=1, b=X(c=2))` gives a and b. */
private fun topLevelNames(printed: String): Set<String> {
    val names = mutableSetOf<String>()
    var depth = 0
    var start = -1
    for ((val index, val char = value) in printed.withIndex()) {
        when (char) {
            '(', '[' -> depth++
            ')', ']' -> depth--
        }
        val opensName = depth == 1 && (char == '(' || char == ',')
        if (opensName) start = index + 1
        if (depth == 1 && char == '=' && start >= 0) {
            names += printed.substring(start, index).trim()
            start = -1
        }
    }
    return names
}

/** A value of [type]: a fixed one for the types fs errors hold, else the first case of a sealed type, built alike. */
private fun sample(type: Class<*>): Any? = when {
    type == Path::class.java -> Path("/a")
    type == OsString::class.java -> OsString("n")
    type == SystemCause::class.java -> SystemCause.Denied
    type == Throwable::class.java || type == Exception::class.java -> IOException("x")
    type == String::class.java -> "s"
    type == Instant::class.java -> Instant.fromEpochSeconds(0)
    type == List::class.java -> emptyList<Any>()
    type == Long::class.javaPrimitiveType -> 1L
    type == Int::class.javaPrimitiveType -> 1
    type == Boolean::class.javaPrimitiveType -> true
    type == Long::class.javaObjectType -> 1L
    type == Int::class.javaObjectType -> 1
    type.isEnum -> type.enumConstants.first()
    type.permittedSubclasses != null -> sample(concreteBelow(type).first())
    else -> type.declaredFields.firstOrNull { it.name == "INSTANCE" && Modifier.isStatic(it.modifiers) }?.get(null)
        ?: construct(type)
}

private const val MARKER = "DefaultConstructorMarker"

private fun construct(type: Class<*>): Any {
    val constructor = type.declaredConstructors.maxBy { it.parameterCount }
    constructor.isAccessible = true
    // A constructor with defaults or value class fields ends in a DefaultConstructorMarker, always passed as null.
    val arguments = constructor.parameterTypes.map { if (it.name.endsWith(MARKER)) null else sample(it) }
    return constructor.newInstance(*arguments.toTypedArray())
}
