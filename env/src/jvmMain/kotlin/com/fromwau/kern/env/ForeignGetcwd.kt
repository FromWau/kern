package com.fromwau.kern.env

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import java.io.ByteArrayOutputStream
import java.lang.invoke.MethodHandle
import java.lang.reflect.Method
import java.util.Optional
import java.lang.reflect.Array as Arrays

private const val FIRST_JDK_WITH_FFM = 22

/** Where this JVM has the foreign function API and grants env native access, outside Windows. */
internal actual val foreignGetcwd: Getcwd? by lazy {
    if (hostOs == HostOs.Windows || Runtime.version().feature() < FIRST_JDK_WITH_FFM) return@lazy null
    try {
        unlessJdkFails { ForeignGetcwd() }
    } catch (_: ReflectiveOperationException) {
        // Refused native access arrives wrapped in an InvocationTargetException.
        null
    }
}

private fun foreign(name: String): Class<*> = Class.forName("java.lang.foreign.$name")

private fun typedArray(
    element: Class<*>,
    items: List<Any>,
): Any = Arrays.newInstance(element, items.size).also { array ->
    items.forEachIndexed { index, item -> Arrays.set(array, index, item) }
}

/**
 * The C library's `getcwd` through the foreign function API, reached by reflection: env also runs on JDK 17, which
 * has no such API.
 */
private class ForeignGetcwd : Getcwd {
    private val segment = foreign("MemorySegment")
    private val layout = foreign("MemoryLayout")
    private val valueLayout = foreign("ValueLayout")
    private val linkerClass = foreign("Linker")
    private val option = foreign("Linker\$Option")
    private val arena = foreign("Arena")

    private val address = valueLayout.getField("ADDRESS").get(null)
    private val int = valueLayout.getField("JAVA_INT").get(null)
    private val byte = valueLayout.getField("JAVA_BYTE").get(null)
    private val nullSegment = segment.getField("NULL").get(null)

    private val addressOf: Method = segment.getMethod("address")
    private val reinterpret: Method = segment.getMethod("reinterpret", LONG)
    private val getInt: Method = segment.getMethod("get", foreign("ValueLayout\$OfInt"), LONG)
    private val getByte: Method = segment.getMethod("get", foreign("ValueLayout\$OfByte"), LONG)
    private val ofConfined: Method = arena.getMethod("ofConfined")
    private val allocate: Method = arena.getMethod("allocate", layout)

    private val stateLayout = option.getMethod("captureStateLayout").invoke(null)
    private val errnoOffset: Long = run {
        val pathElement = foreign("MemoryLayout\$PathElement")
        val errno = pathElement.getMethod("groupElement", String::class.java).invoke(null, "errno")
        layout.getMethod("byteOffset", typedArray(pathElement, emptyList()).javaClass)
            .invoke(stateLayout, typedArray(pathElement, listOf(errno))) as Long
    }
    private val captureErrno =
        option.getMethod("captureCallState", Array<String>::class.java).invoke(null, arrayOf("errno"))

    // size_t is a long on every 64-bit system the JVM runs on.
    private val sizeT = valueLayout.getField("JAVA_LONG").get(null)
    private val getcwd = downcall("getcwd", descriptor(address, address, sizeT), captureErrno)
    private val free = downcall("free", voidDescriptor(address))

    /** Asks with no buffer, so the C library allocates one as long as the name, as native kern does. */
    override fun call(): GetcwdAnswer = (ofConfined.invoke(null) as AutoCloseable).use { scope ->
        val state = allocate.invoke(scope, stateLayout)
        val name = getcwd.invokeWithArguments(state, nullSegment, 0L)
        if (addressOf.invoke(name) as Long == 0L) {
            return GetcwdAnswer.Failed(getInt.invoke(state, int, errnoOffset) as Int)
        }
        try {
            GetcwdAnswer.Named(Path(OsString.fromSystemBytes(bytesOf(reinterpret.invoke(name, Long.MAX_VALUE)))))
        } finally {
            free.invokeWithArguments(name)
        }
    }

    private fun bytesOf(name: Any): ByteArray {
        val bytes = ByteArrayOutputStream()
        var index = 0L
        while (true) {
            val next = getByte.invoke(name, byte, index++) as Byte
            if (next == 0.toByte()) return bytes.toByteArray()
            bytes.write(next.toInt())
        }
    }

    private fun descriptor(
        result: Any,
        vararg arguments: Any,
    ): Any = foreign("FunctionDescriptor")
        .getMethod("of", layout, typedArray(layout, emptyList()).javaClass)
        .invoke(null, result, typedArray(layout, arguments.toList()))

    private fun voidDescriptor(vararg arguments: Any): Any = foreign("FunctionDescriptor")
        .getMethod("ofVoid", typedArray(layout, emptyList()).javaClass)
        .invoke(null, typedArray(layout, arguments.toList()))

    private fun downcall(
        name: String,
        descriptor: Any,
        vararg options: Any,
    ): MethodHandle {
        val linker = linkerClass.getMethod("nativeLinker").invoke(null)
        val lookup = linkerClass.getMethod("defaultLookup").invoke(linker)
        val find = foreign("SymbolLookup").getMethod("find", String::class.java)
        val symbol = (find.invoke(lookup, name) as Optional<*>).orElseThrow()
        val optionArray = typedArray(option, options.toList())
        return linkerClass
            .getMethod("downcallHandle", segment, foreign("FunctionDescriptor"), optionArray.javaClass)
            .invoke(linker, symbol, descriptor, optionArray) as MethodHandle
    }

    private companion object {
        val LONG: Class<Long> = Long::class.javaPrimitiveType!!
    }
}
