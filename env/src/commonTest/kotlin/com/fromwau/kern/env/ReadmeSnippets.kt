package com.fromwau.kern.env

// The README's examples, compiled so they keep matching the API.

private fun locale(variables: Variables): String? = variables["LC_ALL"] ?: variables["LANG"]

private val shown = locale(SystemVariables)
private val everything: Map<String, String> = SystemVariables.all()
