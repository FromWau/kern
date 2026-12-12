package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun Path.symlinkHolding(target: String): Path = also { nodeSymlink(target, toString()) }

private fun nodeSymlink(
    target: String,
    path: String,
): Unit = js("process.getBuiltinModule('fs').symlinkSync(target, path)")
