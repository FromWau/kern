package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi
import com.sun.security.auth.module.UnixSystem
import java.nio.file.Files
import java.nio.file.Paths

// The owner of Linux's /proc/self, else the JDK's UnixSystem uid, the real one, where there is no /proc (macOS); null
// where neither answers, as on Windows or a runtime without jdk.security.auth.
@InternalKernApi
public actual val effectiveUserId: Long? by lazy { procSelfOwner() ?: unixSystemUid() }

// java.nio answers unix:uid as the uid_t's bits in a signed Int.
private fun procSelfOwner(): Long? = try {
    (Files.getAttribute(Paths.get("/proc/self"), "unix:uid") as Int).toUInt().toLong()
} catch (_: Exception) {
    null
}

private fun unixSystemUid(): Long? = try {
    UnixSystem().uid
} catch (_: LinkageError) {
    null
}
