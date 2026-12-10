package com.fromwau.kern.env

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.isNode

// Node looks a name up as getenv does, and on Windows in any case: there only the exact name counts.
internal actual fun variableHere(name: String): String? = when {
    !isNode() -> null
    hostOs == HostOs.Windows -> if (name in nodeVariableNames().split('\u0000')) nodeVariable(name) else null
    else -> nodeVariable(name)
}

internal actual fun variablesHere(): Map<String, String> {
    if (!isNode()) return emptyMap()
    // NUL can end a C string but never sit inside one, so no name holds it.
    return nodeVariableNames()
        .split('\u0000')
        .mapNotNull { name -> nodeVariable(name)?.let { name to it } }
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
