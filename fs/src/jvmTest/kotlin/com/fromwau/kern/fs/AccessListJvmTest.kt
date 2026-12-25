package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

class AccessListJvmTest : AccessListContract() {
    override fun setAttribute(
        path: Path,
        name: String,
        value: ByteArray,
    ): Boolean = FfmFiles.calls().attributes?.of(path)?.set(OsString(name), value) ?: false
}
