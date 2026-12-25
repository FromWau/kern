package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun restrictToOwner(path: Path) = setFilePermissions(path, OWNER_ONLY_FOLDER)
