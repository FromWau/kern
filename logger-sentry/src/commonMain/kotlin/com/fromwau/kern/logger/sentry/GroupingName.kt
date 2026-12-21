package com.fromwau.kern.logger.sentry

import com.fromwau.kern.result.ResultError
import kotlin.reflect.KClass

/** The class's qualified name, or null where it has none or the target keeps none at run time. */
internal expect val KClass<*>.qualifiedNameIfKept: String?

/**
 * The name Sentry groups this error under: its class's name below its package, such as `PaymentError.Declined`, so
 * cases of the same name in two hierarchies stay apart. A local class, or any class on Kotlin/JS, has only its simple
 * name, and an anonymous object is `ResultError`.
 *
 * Native and wasm keep only the qualified name, with nothing marking where the package ends, so on every target the
 * package is the leading names that start lowercase, as Kotlin's naming conventions have it. A package name that
 * starts uppercase, as in `com.Acme.billing.PaymentError`, stays in the grouping name: `Acme.billing.PaymentError`.
 */
internal fun ResultError.groupingName(): String {
    // Kotlin/Wasm from 2.5.0 names an anonymous object `<no name provided>`; no declared name may hold `<`.
    val simpleName = this::class.simpleName?.takeUnless { '<' in it } ?: return "ResultError"
    val qualifiedName = this::class.qualifiedNameIfKept ?: return simpleName
    val classNames = qualifiedName.split('.').filter { it.isNotEmpty() }.dropWhile { it.first().isLowerCase() }
    return classNames.joinToString(".").ifEmpty { simpleName }
}
