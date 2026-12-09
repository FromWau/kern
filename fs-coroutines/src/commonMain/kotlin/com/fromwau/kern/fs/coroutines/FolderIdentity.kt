package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.fileKeyOrNull
import kotlinx.io.files.Path

/** What tells this folder apart from another later put at its path; null when it cannot be looked up. */
internal fun Path.folderIdentity(): Any? = fileKeyOrNull(this)
