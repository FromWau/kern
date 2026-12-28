package com.fromwau.kern.terminal

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import java.io.IOException
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.Optional

/** Whether the stream of [descriptor] is a terminal, asked for it alone; false too where nothing can be asked. */
internal fun isTerminal(descriptor: Int): Boolean = linksToTerminal(descriptor) ?: isatty(descriptor) ?: false

/** What Linux says of where [descriptor] goes, or null where it does not say, as on any other system. */
private fun linksToTerminal(descriptor: Int): Boolean? {
    if (hostOs != HostOs.Linux) return null
    val target = try {
        Files.readSymbolicLink(Path.of("/proc/self/fd/$descriptor")).toString()
    } catch (_: IOException) {
        return null
    } catch (_: InvalidPathException) {
        // A file whose name this JVM cannot decode.
        return false
    }
    return TERMINAL_DEVICES.any { target.startsWith(it) }
}

// A terminal emulator's or ssh's, a virtual console or a serial line, the system console, and a virtual machine's.
private val TERMINAL_DEVICES = listOf("/dev/pts/", "/dev/tty", "/dev/console", "/dev/hvc")

/**
 * The C library's `isatty` for [descriptor], or null where it may not be called: before JDK 22, or without native
 * access, as the JDK would then print a warning of its own. Not for Windows, whose `isatty` takes `NUL` for a terminal.
 */
internal fun isatty(descriptor: Int): Boolean? {
    if (hostOs == HostOs.Windows || !PlatformIo::class.java.module.mayCallNative()) return null
    return try {
        isattyHandle().invokeWithArguments(descriptor) as Int != 0
    } catch (_: ReflectiveOperationException) {
        // A native image knows only the methods it was built with.
        null
    }
}

/** Whether code in this module calls into C without a warning. */
internal fun Module.mayCallNative(): Boolean =
    Runtime.version().feature() >= 22 && try {
        Module::class.java.getMethod("isNativeAccessEnabled").invoke(this) as Boolean
    } catch (_: ReflectiveOperationException) {
        false
    }

/**
 * `Linker.nativeLinker().downcallHandle(isatty, FunctionDescriptor.of(JAVA_INT, JAVA_INT))`, looked up by name, because
 * the artifacts are built for JDK 17.
 */
private fun isattyHandle(): MethodHandle {
    val linkerType = foreign("Linker")
    val layoutType = foreign("MemoryLayout")
    val descriptorType = foreign("FunctionDescriptor")
    val optionsType = foreign("Linker\$Option").arrayType()

    val int = foreign("ValueLayout").getField("JAVA_INT").get(null)
    val parameters = java.lang.reflect.Array.newInstance(layoutType, 1)
    java.lang.reflect.Array.set(parameters, 0, int)
    val signature = descriptorType.getMethod("of", layoutType, layoutType.arrayType()).invoke(null, int, parameters)

    val linker = linkerType.getMethod("nativeLinker").invoke(null)
    val library = linkerType.getMethod("defaultLookup").invoke(linker)
    val symbol = foreign("SymbolLookup").getMethod("find", String::class.java).invoke(library, "isatty") as Optional<*>
    val address = symbol.orElse(null) ?: throw NoSuchMethodException("isatty")

    val noOptions = java.lang.reflect.Array.newInstance(optionsType.componentType, 0)
    return linkerType.getMethod("downcallHandle", foreign("MemorySegment"), descriptorType, optionsType)
        .invoke(linker, address, signature, noOptions) as MethodHandle
}

private fun foreign(name: String): Class<*> = Class.forName("java.lang.foreign.$name")
