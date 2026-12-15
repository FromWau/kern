package com.fromwau.kern.env

import android.system.Os
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes

internal actual fun variableHere(name: String): OsString? = environment.variable(name)

internal actual fun variablesHere(): Map<OsString, OsString> = environment.variables()

/** One way this process reads its environment, chosen once by the first read. */
internal sealed interface AndroidEnvironment {
    fun variable(name: String): OsString?

    fun variables(): Map<OsString, OsString>

    /** The live environment in bytes, as Linux native reads it. */
    class Bytes(private val native: NativeEnviron) : AndroidEnvironment {
        override fun variable(name: String): OsString? =
            native.getenv(name.encodeToByteArray())?.let { OsString.fromSystemBytes(it) }

        override fun variables(): Map<OsString, OsString> {
            val variables = LinkedHashMap<OsString, OsString>()
            native.entries().forEach(variables::putEntry)
            return variables
        }
    }

    /**
     * The live environment through `Os`, when env's JNI library is missing for this ABI. libcore decodes each entry it
     * reads through `NewStringUTF`, which under CheckJNI aborts the process on one that is not Modified UTF-8.
     */
    data object Decoded : AndroidEnvironment {
        override fun variable(name: String): OsString? = Os.getenv(name)?.let(::OsString)

        override fun variables(): Map<OsString, OsString> {
            val variables = LinkedHashMap<OsString, OsString>()
            Os.environ().forEach(variables::putEntry)
            // A name decoded with U+FFFD for bytes that are not UTF-8 is not one getenv can find again.
            return variables.filterKeys { name -> name.toStringOrNull()?.let(Os::getenv) != null }
        }
    }

    /** A local unit test's: the host JVM's environment, where android.jar's `Os` is a stub. */
    data object HostJvm : AndroidEnvironment {
        override fun variable(name: String): OsString? = System.getenv()[name]?.let(::OsString)

        override fun variables(): Map<OsString, OsString> =
            System.getenv().entries.associate { OsString(it.key) to OsString(it.value) }
    }
}

private val environment: AndroidEnvironment by lazy {
    JniEnviron.loadedOrNull()?.let(AndroidEnvironment::Bytes)
        ?: if (osWorks) AndroidEnvironment.Decoded else AndroidEnvironment.HostJvm
}

/**
 * Whether libcore's `Os` is the real one. On the host JVM android.jar's is a stub, which throws, or with
 * unitTests.isReturnDefaultValues answers 0; a host without libcore's native code fails to link it. getpid, since
 * listing the environment would decode every entry, someone else's bad one included.
 */
internal val osWorks: Boolean by lazy {
    try {
        Os.getpid() > 0
    } catch (_: RuntimeException) {
        false
    } catch (_: LinkageError) {
        false
    }
}
