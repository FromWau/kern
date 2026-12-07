package com.fromwau.kern.logger.sentry

import com.fromwau.kern.result.ResultError
import kotlin.reflect.KClass

/** The class's qualified name, or null where it has none or the target keeps none at run time. */
internal expect val KClass<*>.qualifiedNameIfKept: String?

/**
 * The name Sentry groups this error under: its class's name below its package, such as `PaymentError.Declined`, so
 * cases of the same name in two hierarchies stay apart. A local class, or any class on Kotlin/JS, has only its simple
 * name, and an anonymous object is `ResultError`.
 */
internal fun ResultError.groupingName(): String {
    val simpleName = this::class.simpleName ?: return "ResultError"
    val qualifiedName = this::class.qualifiedNameIfKept ?: return simpleName
    // Packages are lowercase by convention, so the class's own names start at the first one that is not.
    val classNames = qualifiedName.split('.').dropWhile { it.first().isLowerCase() }
    return classNames.joinToString(".").ifEmpty { simpleName }
}
