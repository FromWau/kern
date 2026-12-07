package com.fromwau.kern.result

/**
 * The root of every error a [Result] can carry. Seal your own hierarchy under it, one case per failure, and match it
 * with an exhaustive `when`: a failure added later is a compile error wherever a caller has to react.
 *
 * ```kotlin
 * sealed interface CrudError : ResultError {
 *     data class NotFound(val id: Long) : CrudError
 *     data class NotPositive(val id: Long) : CrudError
 * }
 * ```
 *
 * A reason a caller can tell apart is a case of its own, not a string on a shared case. A string can only be printed
 * or compared, and no compiler tells you which comparisons a new reason breaks.
 */
public interface ResultError
