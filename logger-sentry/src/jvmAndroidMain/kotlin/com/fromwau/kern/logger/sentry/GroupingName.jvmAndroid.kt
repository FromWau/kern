package com.fromwau.kern.logger.sentry

import kotlin.reflect.KClass

// R8 drops a nested class's InnerClasses attribute along with an outer class it removes, and the JVM then names the
// class by its binary name, `PaymentError$Declined`.
internal actual val KClass<*>.qualifiedNameIfKept: String? get() = qualifiedName?.replace('$', '.')
