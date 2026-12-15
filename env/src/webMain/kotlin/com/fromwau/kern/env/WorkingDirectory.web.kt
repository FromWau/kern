@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.isNode
import com.fromwau.kern.path.NodeBuffer
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

internal actual fun workingDirectoryHere(): Result<Path, WorkingDirectoryError> {
    if (!isNode()) return Err(WorkingDirectoryError.Unsupported)
    val answer = nodeWorkingDirectory()
    answer.text?.let { return Ok(Path(it)) }
    answer.bytes?.let { return Ok(it.toKernPath()) }
    return when (val code = answer.code) {
        "ENOENT" -> Err(WorkingDirectoryError.Deleted)
        else -> Err(WorkingDirectoryError.Refused(SystemCause.ofErrnoName(code), answer.errno))
    }
}

/** The working directory as [text], or as [bytes] where its name is not UTF-8, or the error Node threw reading it. */
private external interface WorkingDirectoryAnswer : JsAny {
    val text: String?
    val bytes: NodeBuffer?
    val code: String
    val errno: Int
}

// process.cwd() needs no read permission but decodes the name, so only a name holding U+FFFD is read again as bytes,
// by realpath, which the permission model refuses without read permission there: that is EACCES, as getcwd's own.
// Node negates the errno of a system error.
private fun nodeWorkingDirectory(): WorkingDirectoryAnswer = js(
    """(() => {
        const module = (name) => typeof process.getBuiltinModule === 'function'
            ? process.getBuiltinModule(name)
            : require(name);
        try {
            const text = process.cwd();
            if (!text.includes('\uFFFD')) return { text: text, bytes: null, code: '', errno: 0 };
            const bytes = module('fs').realpathSync.native('.', { encoding: 'buffer' });
            return { text: null, bytes: bytes, code: '', errno: 0 };
        } catch (e) {
            if (e.code === 'ERR_ACCESS_DENIED') {
                return { text: null, bytes: null, code: 'EACCES', errno: module('os').constants.errno.EACCES };
            }
            return { text: null, bytes: null, code: String(e.code), errno: typeof e.errno === 'number' ? -e.errno : 0 };
        }
    })()""",
)
