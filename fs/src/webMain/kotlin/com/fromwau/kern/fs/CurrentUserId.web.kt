package com.fromwau.kern.fs

import com.fromwau.kern.host.effectiveUserId

public actual fun currentUserId(): Long? = effectiveUserId
