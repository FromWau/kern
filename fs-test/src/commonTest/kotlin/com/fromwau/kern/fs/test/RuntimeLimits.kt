@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.text.InternalKernApi

/** Whether this runtime sets permission bits, which WASI has none of. */
internal val chmodHere: Boolean by lazy {
    probing { dir ->
        val file = (dir / "probe").also { it.writeText("").assertSuccess() }
        file.chmod(0b110_100_100) is Result.Success
    }
}

/** Why a test that sets permission bits checks nothing where [chmodHere] is false. */
internal const val NO_CHMOD = "skipped: WASI has no permission bits to set"

/** Whether an app may make a hard link. Decided by host, never by a probe, so a host that stops giving one fails. */
internal val hardLinksHere: Boolean = hostOs != HostOs.Android

/** Why a test of what a hard link does checks nothing where [hardLinksHere] is false. */
internal const val NO_HARD_LINKS = "skipped: Android gives an app no hard link"

/** Whether this runtime makes a symlink to any target, which wasmtime does not. */
internal val anyLinkTargetHere: Boolean by lazy { probing { dir -> (dir / "probe").symlinkTo(dir) is Result.Success } }

/** Why a test that makes a link leading out of its folder checks nothing where [anyLinkTargetHere] is false. */
internal const val NO_LINK_OUT = "skipped: wasmtime refuses a symlink to an absolute target"

/** What [probe] answers in a scratch folder of its own, which is removed after. */
private fun probing(probe: (Path) -> Boolean): Boolean {
    val dir = scratchDir()
    return try {
        probe(dir)
    } finally {
        dir.removeScratch()
    }
}

/** Whether the tests run under WASI. */
internal expect val underWasi: Boolean

/** Deletes this scratch folder. */
internal fun Path.removeScratch() {
    deleteRecursively().assertSuccess()
}
