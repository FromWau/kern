package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi
import com.sun.security.auth.module.UnixSystem
import java.nio.file.Files
import java.nio.file.Paths

/**
 * This process's effective user id, which owns the files it makes and decides what it may open, as `geteuid` answers
 * natively: the owner of Linux's `/proc/self`, else the JDK's [UnixSystem] uid, the real one, where there is no `/proc`
 * (macOS); null where neither answers, as on Windows or a runtime without `jdk.security.auth`.
 */
@InternalKernApi
public val effectiveUserId: Int? by lazy { procSelfOwner() ?: unixSystemUid() }

private fun procSelfOwner(): Int? = try {
    Files.getAttribute(Paths.get("/proc/self"), "unix:uid") as Int
} catch (_: Exception) {
    null
}

private fun unixSystemUid(): Int? = try {
    UnixSystem().uid.toInt()
} catch (_: LinkageError) {
    null
}
