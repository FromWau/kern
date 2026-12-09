package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/**
 * This process's effective user id, which owns the files it makes and decides what it may open, as `geteuid` answers:
 * the unsigned 32-bit `uid_t`, 0 for root, widened so that an id above [Int.MAX_VALUE] stays positive. Null where a
 * user has no number, as on Windows (a SID), in a browser and on WASI.
 */
@InternalKernApi
public expect val effectiveUserId: Long?
