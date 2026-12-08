package com.fromwau.kern.text

import java.io.File

internal actual val backslashSeparates: Boolean = File.separatorChar == '\\'
