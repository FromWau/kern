package com.fromwau.kern.env

import com.fromwau.kern.path.Path

/** The C library's `getcwd`, asked on every call. */
internal fun interface Getcwd {
    fun call(): GetcwdAnswer
}

/** What [Getcwd] answered: the folder, or the errno it failed with. */
internal sealed interface GetcwdAnswer {
    data class Named(val path: Path) : GetcwdAnswer

    data class Failed(val errno: Int) : GetcwdAnswer
}

/** [Getcwd] where the JVM can call the C library, or null. */
internal expect val foreignGetcwd: Getcwd?
