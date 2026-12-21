@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.env

import com.fromwau.kern.host.isNode
import com.fromwau.kern.path.OsString

// Asked only off Windows, where Node looks a name up exactly, as getenv does.
internal actual fun variableHere(name: String): OsString? = if (isNode()) nodeVariable(name)?.let(::OsString) else null

internal actual fun variablesHere(): Map<OsString, OsString> {
    if (!isNode()) return emptyMap()
    // NUL can end a C string but never sit inside one, so no name holds it.
    return nodeVariableNames()
        .split('\u0000')
        .mapNotNull { name -> nodeVariable(name)?.let { OsString(name) to OsString(it) } }
        .toMap()
}

// A name process.env does not hold falls through to Object.prototype: "toString" is a function, not a variable. A host
// that refuses the environment, as Deno does without --allow-env, throws, which here reads as not set.
private fun nodeVariable(name: String): String? =
    js(
        "(() => { try { const v = process.env[name]; return typeof v === 'string' ? v : null } " +
            "catch (e) { return null } })()",
    )

private fun nodeVariableNames(): String =
    js("(() => { try { return Object.keys(process.env).join('\\u0000') } catch (e) { return '' } })()")
