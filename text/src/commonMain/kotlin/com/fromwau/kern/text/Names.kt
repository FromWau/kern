package com.fromwau.kern.text

/** The longest file or folder name, in UTF-8 bytes, kern's modules accept. */
@InternalKernApi
public const val MAX_NAME_BYTES: Int = 255

/** What keeps a string from being one name in a folder, by the rule every kern module judges a name with. */
@InternalKernApi
public enum class OneNameProblem {
    Nul,
    Blank,
    Dot,
    DotDot,
    Separator,
    UnpairedSurrogate,
    TooLong,
}

/**
 * What keeps this string from being one name in a folder, in the order listed by [OneNameProblem], or null: `/` and `\`
 * are both separators on every platform, and a name longer than [MAX_NAME_BYTES] in UTF-8 is too long.
 */
@InternalKernApi
public fun String.oneNameProblem(): OneNameProblem? = when {
    '\u0000' in this -> OneNameProblem.Nul
    isBlank() -> OneNameProblem.Blank
    this == "." -> OneNameProblem.Dot
    this == ".." -> OneNameProblem.DotDot
    '/' in this || '\\' in this -> OneNameProblem.Separator
    hasUnpairedSurrogate() -> OneNameProblem.UnpairedSurrogate
    utf8Size() > MAX_NAME_BYTES -> OneNameProblem.TooLong
    else -> null
}
