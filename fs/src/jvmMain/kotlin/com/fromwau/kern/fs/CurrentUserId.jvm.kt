package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.host.hostOs

// Linux tells the effective uid without the C library, and asking for the user alone must not load it there.
public actual fun currentUserId(): Long? = when (hostOs) {
    is HostOs.Apple -> FfmFiles.callsOrNull()?.posix?.user ?: effectiveUserId
    else -> effectiveUserId
}
