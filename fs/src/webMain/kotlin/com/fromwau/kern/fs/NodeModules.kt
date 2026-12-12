@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.isNode

/** Node's `fs` module; off Node every use throws [NativeUnavailableFailure] for [NativeUnavailable.Browser]. */
internal val nodeFs: NodeFs by lazy { nodeModule("fs").unsafeCast<NodeFs>() }

/** Node's `os` module, as [nodeFs]. */
internal val nodeOs: NodeOs by lazy { nodeModule("os").unsafeCast<NodeOs>() }

/** Node's `path` module, as [nodeFs]. */
internal val nodePath: NodePath by lazy { nodeModule("path").unsafeCast<NodePath>() }

/** The Node built-in module [name], which every Node has; off Node throws [NativeUnavailableFailure]. */
private fun nodeModule(name: String): JsAny {
    if (!isNode()) throw NativeUnavailableFailure(NativeUnavailable.Browser)
    return builtinModuleOrNull(name) ?: error("Node has no built-in module $name")
}

/**
 * The Node built-in module [name], or null when this Node has none by that name. A Node before 20.16 has no
 * `getBuiltinModule`; its CommonJS `require` finds the same modules, and throws for a missing one.
 */
internal fun builtinModuleOrNull(name: String): JsAny? = js(
    "(() => { try { return (typeof process.getBuiltinModule === 'function' ? " +
        "process.getBuiltinModule(name) : require(name)) || null } catch (e) { return null } })()",
)

/** The part of Node's `fs` module kern calls. */
internal external interface NodeFs : JsAny {
    fun lstatSync(
        path: String,
        options: JsAny,
    ): NodeStats

    fun openSync(
        path: String,
        flags: Int,
        mode: Int,
    ): Int

    fun closeSync(fd: Int)

    val constants: NodeFsConstants
}

/** The `fs.constants` kern opens files with. */
internal external interface NodeFsConstants : JsAny {
    val O_RDWR: Int
    val O_CREAT: Int
}

/** What `lstatSync(path, { bigint: true })` answers: every number a BigInt, the times to the nanosecond. */
internal external interface NodeStats : JsAny {
    val dev: JsBigInt
    val ino: JsBigInt
    val mode: JsBigInt
    val nlink: JsBigInt
    val uid: JsBigInt
    val gid: JsBigInt
    val size: JsBigInt
    val mtimeNs: JsBigInt
}

/** This BigInt's low 64 bits as a Long; Kotlin/JS's own `toLong` reads a BigInt only where its Longs are BigInts. */
internal fun JsBigInt.toLongBits(): Long =
    (bigIntHigh(this).toLong() shl 32) or (bigIntLow(this).toLong() and 0xFFFF_FFFFL)

private fun bigIntHigh(value: JsBigInt): Int = js("Number(BigInt.asIntN(32, value >> BigInt(32)))")

private fun bigIntLow(value: JsBigInt): Int = js("Number(BigInt.asIntN(32, value))")

/** Options asking Node's stat calls for BigInt fields, which hold a 64-bit inode and nanosecond times exactly. */
internal val bigintStats: JsAny by lazy { bigintOption() }

private fun bigintOption(): JsAny = js("({ bigint: true })")

/** The part of Node's `os` module kern calls. */
internal external interface NodeOs : JsAny {
    fun tmpdir(): String
}

/** The part of Node's `path` module kern calls. */
internal external interface NodePath : JsAny {
    fun resolve(path: String): String
}

/** A Node `Buffer`, bytes in JavaScript's memory that Node's `fs` calls read and write. */
internal external interface NodeBuffer : JsAny {
    val length: Int
}
