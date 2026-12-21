@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.fs.test

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.modifiedAt
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.text.InternalKernApi
import kotlin.time.Instant

/** Whether this runtime sets permission bits, which WASI has none of. */
internal val chmodHere: Boolean by lazy {
    probing { dir ->
        val file = (dir / "probe").also { it.writeText("").assertSuccess() }
        file.chmod(0b110_100_100) is Result.Success
    }
}

/** Why a test that sets permission bits checks nothing where [chmodHere] is false. */
internal const val NO_CHMOD = "skipped: WASI has no permission bits to set"

/** Whether this runtime makes a symlink to any target, which neither Node's WASI nor wasmtime does. */
internal val anyLinkTargetHere: Boolean by lazy { probing { dir -> (dir / "probe").symlinkTo(dir) is Result.Success } }

/** Why a test that makes a link leading out of its folder checks nothing where [anyLinkTargetHere] is false. */
internal const val NO_LINK_OUT =
    "skipped: WASI refuses a symlink to an absolute target, on Node and on wasmtime"

/** Whether this runtime keeps a file time finer than the second, which Node's WASI does not. */
internal val exactTimesHere: Boolean
    // Decided by host, never by a probe, so Node on Windows, which keeps a time less finely, fails the time tests.
    get() = wasiRuntime != WasiRuntime.Node

/** Whether a file time finer than the second set on a file reads back as it was set. */
internal fun keepsExactTimes(): Boolean = probing { dir ->
    val file = (dir / "probe").also { it.writeText("").assertSuccess() }
    val time = Instant.fromEpochSeconds(1_000_000_000, 500_000_000)
    file.setModifiedAt(time).assertSuccess()
    file.modifiedAt() == Ok(time)
}

/** Why a test that needs a file time finer than the second checks nothing where [exactTimesHere] is false. */
internal const val NO_EXACT_TIMES = "skipped: Node's WASI keeps a file time to the second"

/** What [probe] answers in a scratch folder of its own, which is removed after. */
private fun probing(probe: (Path) -> Boolean): Boolean {
    val dir = scratchDir()
    return try {
        probe(dir)
    } finally {
        dir.removeScratch()
    }
}

/** The WASI runtime the tests run on, which the build names in `KERN_WASI_RUNTIME`; null off WASI. */
internal expect val wasiRuntime: WasiRuntime?

/**
 * The OS of the machine the tests run on, also under WASI, whose runtime hides it: the build names it there in
 * `KERN_WASI_HOST`, as Gradle's `os.name`.
 */
internal val testHostOs: HostOs by lazy {
    if (wasiRuntime == null) hostOs else HostOs.of(SystemVariables["KERN_WASI_HOST"].getOrNull())
}

/**
 * Whether this runtime lists a folder, which Node's WASI does not on Windows: its uvwasi answers ENOSYS to every
 * `fd_readdir` there.
 */
internal val foldersListHere: Boolean
    // Decided by host, never by a probe, so a runtime that stops listing anywhere else fails rather than skips.
    get() = !(wasiRuntime == WasiRuntime.Node && testHostOs == HostOs.Windows)

/** Deletes this scratch folder; where [foldersListHere] is false it is left for the build to remove. */
internal fun Path.removeScratch() {
    if (foldersListHere) deleteRecursively().assertSuccess()
}
