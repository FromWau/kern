package com.fromwau.kern.test.support

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKotlinxPathOrNull

/** This path as kotlinx-io's, for a test that sets up or checks files through kotlinx-io's own calls. */
public val Path.io: kotlinx.io.files.Path get() = checkNotNull(toKotlinxPathOrNull()) { "$this is not text" }
