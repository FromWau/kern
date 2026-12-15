package com.fromwau.kern.fs

import android.system.StructStat

internal fun StructStat.fileKey(): FileKey = FileKey(device = st_dev, inode = st_ino)
