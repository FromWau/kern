package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess

/** Whether this runtime sets permission bits, which WASI has none of. */
internal val chmodHere: Boolean by lazy {
    probing { dir ->
        val file = (dir / "probe").also { it.writeText("").assertSuccess() }
        file.chmod(0b110_100_100) is Result.Success
    }
}

/** Why a test that sets permission bits checks nothing where [chmodHere] is false. */
internal const val NO_CHMOD = "skipped: WASI has no permission bits to set"

/** Whether this runtime makes a symlink to any target, which WASI does not. */
internal val anyLinkTargetHere: Boolean by lazy { probing { dir -> (dir / "probe").symlinkTo(dir) is Result.Success } }

/** Why a test that makes a link leading out of its folder checks nothing where [anyLinkTargetHere] is false. */
internal const val NO_LINK_OUT = "skipped: WASI refuses a symlink to an absolute target"

/** What [probe] answers in a scratch folder of its own, which is removed after. */
private fun probing(probe: (Path) -> Boolean): Boolean {
    val dir = scratchDir()
    return try {
        probe(dir)
    } finally {
        dir.deleteRecursively().assertSuccess()
    }
}

/** Whether the tests run on WASI. */
internal expect val onWasi: Boolean
