package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

class AccessListJvmTest : AccessListContract() {
    override fun setAttribute(
        path: Path,
        name: String,
        value: ByteArray,
    ): Boolean = FfmFiles.calls().attributesOf(path).set(OsString(name), value)
}
