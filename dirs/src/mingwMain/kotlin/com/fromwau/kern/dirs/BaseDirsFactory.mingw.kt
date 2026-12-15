package com.fromwau.kern.dirs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result

/**
 * @param strict whether a blank variable is [DirsError.Blank], one holding a NUL [DirsError.HoldsNul], and one set to
 *   something other than an absolute path [DirsError.NotAbsolute], rather than listed in [BaseDirs.ignored]. A blank
 *   `USERPROFILE` is that error even when the account's profile folder would give a home.
 */
public actual class BaseDirsFactory(private val strict: Boolean = false) {
    public actual fun create(): Result<BaseDirs, DirsError> {
        val variable = CheckedVariables(SystemVariables::get)
        // Rust's home_dir reads these two, in this order, and never HOME.
        val home = variable("USERPROFILE")?.let(::Path) ?: platformAccountHome()
        return windowsBaseDir(variable::invoke, userHome = home).withIgnored(variable, strict)
    }
}
