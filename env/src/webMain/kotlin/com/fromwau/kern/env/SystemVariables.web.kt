package com.fromwau.kern.env

public actual object SystemVariables : Variables {
    // Node looks a name up as getenv does, up to its "=", and on Windows in any case: there only the exact name counts.
    actual override fun get(name: String): String? = when {
        !isNode() || !isVariableName(name) -> null
        isWindows() -> if (name in nodeVariableNames().split('\u0000')) nodeVariable(name) else null
        else -> nodeVariable(name)
    }

    actual override fun all(): Map<String, String> {
        if (!isNode()) return emptyMap()
        // NUL can end a C string but never sit inside one, so no name holds it.
        val variables = nodeVariableNames()
            .split('\u0000')
            .mapNotNull { name -> nodeVariable(name)?.let { name to it } }
            .toMap()
        return variables.named()
    }
}

private fun isNode(): Boolean =
    js("typeof process !== 'undefined' && process.versions != null && typeof process.versions.node === 'string'")

// A name process.env does not hold falls through to Object.prototype: "toString" is a function, not a variable. A host
// that refuses the environment, as Deno does without --allow-env, throws, which here reads as not set.
private fun nodeVariable(name: String): String? =
    js(
        "(() => { try { const v = process.env[name]; return typeof v === 'string' ? v : null } " +
            "catch (e) { return null } })()",
    )

private fun isWindows(): Boolean = js("process.platform === 'win32'")

private fun nodeVariableNames(): String =
    js("(() => { try { return Object.keys(process.env).join('\\u0000') } catch (e) { return '' } })()")
