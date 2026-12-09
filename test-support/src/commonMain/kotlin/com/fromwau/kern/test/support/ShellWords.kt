package com.fromwau.kern.test.support

/** This string as one word for any POSIX `/bin/sh`, whatever it holds. */
public fun String.shellQuoted(): String = "'" + replace("'", "'\\''") + "'"
