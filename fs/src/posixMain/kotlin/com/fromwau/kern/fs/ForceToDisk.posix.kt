package com.fromwau.kern.fs

/** Forces what [descriptor], a file or a folder, holds to the disk itself: 0, or -1 with `errno` set. */
internal expect fun forceToDisk(descriptor: Int): Int
