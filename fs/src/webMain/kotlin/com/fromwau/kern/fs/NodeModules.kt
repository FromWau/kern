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
    fun statSync(
        path: String,
        options: JsAny,
    ): NodeStats

    fun lstatSync(
        path: String,
        options: JsAny,
    ): NodeStats

    fun fstatSync(
        fd: Int,
        options: JsAny,
    ): NodeStats

    fun openSync(
        path: String,
        flags: Int,
        mode: Int,
    ): Int

    fun closeSync(fd: Int)

    /** Reads up to [length] bytes at the file's current position into [buffer] from [offset]; answers how many. */
    fun readSync(
        fd: Int,
        buffer: NodeBuffer,
        offset: Int,
        length: Int,
    ): Int

    /** Writes up to [length] bytes of [buffer] from [offset] at the file's current position; answers how many. */
    fun writeSync(
        fd: Int,
        buffer: NodeBuffer,
        offset: Int,
        length: Int,
    ): Int

    fun ftruncateSync(
        fd: Int,
        length: Int,
    )

    fun fchmodSync(
        fd: Int,
        mode: Int,
    )

    fun chmodSync(
        path: String,
        mode: Int,
    )

    fun mkdirSync(
        path: String,
        mode: Int,
    )

    fun symlinkSync(
        target: String,
        path: String,
    )

    fun readlinkSync(path: String): String

    fun unlinkSync(path: String)

    fun rmdirSync(path: String)

    fun renameSync(
        from: String,
        to: String,
    )

    fun linkSync(
        existing: String,
        created: String,
    )

    fun fsyncSync(fd: Int)

    fun accessSync(
        path: String,
        mode: Int,
    )

    val constants: NodeFsConstants
}

/** The `fs.constants` kern opens files with; the two a Windows host lacks are null there. */
internal external interface NodeFsConstants : JsAny {
    val O_RDONLY: Int
    val O_WRONLY: Int
    val O_RDWR: Int
    val O_CREAT: Int
    val O_EXCL: Int
    val O_APPEND: Int
    val O_NOFOLLOW: Int?
    val O_NONBLOCK: Int?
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
    val ctimeNs: JsBigInt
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

/** A Node `Buffer` of [size] bytes, not cleared, for Node to read into. */
internal fun allocateNodeBuffer(size: Int): NodeBuffer = js("Buffer.allocUnsafe(size)")

/**
 * The names in the folder at [path], decoded as UTF-8 from the bytes the folder holds, `.` and `..` not among them.
 * They cross as one string since no name holds a NUL, which costs one call on Kotlin/Wasm instead of one per name.
 */
internal fun NodeFs.folderNames(path: String): List<String> =
    joinedFolderNames(this, path).let { if (it.isEmpty()) emptyList() else it.split(NUL) }

private fun joinedFolderNames(
    fs: NodeFs,
    path: String,
): String = js("fs.readdirSync(path, { encoding: 'buffer' }).map(name => name.toString('utf8')).join('\\u0000')")

/** The absolute path [path] reaches with every link followed, as the C library's `realpath` gives it. */
internal fun NodeFs.nativeRealPath(path: String): String = realPathOf(this, path)

private fun realPathOf(
    fs: NodeFs,
    path: String,
): String = js("fs.realpathSync.native(path)")
