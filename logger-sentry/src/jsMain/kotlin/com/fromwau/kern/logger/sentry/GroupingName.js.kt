package com.fromwau.kern.logger.sentry

import kotlin.reflect.KClass

// Kotlin/JS keeps no package or enclosing class at run time.
internal actual val KClass<*>.qualifiedNameIfKept: String? get() = null
