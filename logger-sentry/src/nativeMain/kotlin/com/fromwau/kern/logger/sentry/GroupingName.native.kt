package com.fromwau.kern.logger.sentry

import kotlin.reflect.KClass

internal actual val KClass<*>.qualifiedNameIfKept: String? get() = qualifiedName
