@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

// Every JavaScript Error is a Throwable here; only a class of Kotlin's has metadata.
internal actual fun JsAny.kotlinThrowableOrNull(): Throwable? = if (hasKotlinClass(this)) this as? Throwable else null

private fun hasKotlinClass(value: JsAny): Boolean =
    js("(() => { try { return value.constructor.\$metadata\$ != null } catch (e) { return false } })()")
