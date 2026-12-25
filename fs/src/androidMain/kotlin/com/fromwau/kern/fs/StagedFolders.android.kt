package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

// android.system.Os has no rename that refuses an existing folder, and java.nio's replaces an empty one.
internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename = NoReplaceRename.Unavailable
