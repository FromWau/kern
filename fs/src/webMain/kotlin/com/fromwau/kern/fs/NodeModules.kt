@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.isNode
import com.fromwau.kern.path.NodeBuffer
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.toByteArray
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.path.toOsString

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
        path: NodeBuffer,
        options: JsAny,
    ): NodeStats

    fun lstatSync(
        path: NodeBuffer,
        options: JsAny,
    ): NodeStats

    fun fstatSync(
        fd: Int,
        options: JsAny,
    ): NodeStats

    fun openSync(
        path: NodeBuffer,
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
        path: NodeBuffer,
        mode: Int,
    )

    fun mkdirSync(
        path: NodeBuffer,
        mode: Int,
    )

    fun symlinkSync(
        target: NodeBuffer,
        path: NodeBuffer,
    )

    fun readlinkSync(
        path: NodeBuffer,
        options: JsAny,
    ): NodeBuffer

    fun unlinkSync(path: NodeBuffer)

    fun rmdirSync(path: NodeBuffer)

    fun renameSync(
        from: NodeBuffer,
        to: NodeBuffer,
    )

    fun linkSync(
        existing: NodeBuffer,
        created: NodeBuffer,
    )

    fun fsyncSync(fd: Int)

    fun accessSync(
        path: NodeBuffer,
        mode: Int,
    )

    val constants: NodeFsConstants
}

/** The `fs.constants` kern opens files with; the three a Windows host lacks are null there. */
internal external interface NodeFsConstants : JsAny {
    val O_RDONLY: Int
    val O_WRONLY: Int
    val O_RDWR: Int
    val O_CREAT: Int
    val O_EXCL: Int
    val O_APPEND: Int
    val O_DIRECTORY: Int?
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

/** Options asking Node for a name as the bytes the system holds rather than a string decoded from them. */
internal val bufferEncoding: JsAny by lazy { bufferOption() }

private fun bufferOption(): JsAny = js("({ encoding: 'buffer' })")

/** The part of Node's `os` module kern calls. */
internal external interface NodeOs : JsAny {
    fun tmpdir(): String
}

/** The part of Node's `path` module kern calls. */
internal external interface NodePath : JsAny {
    fun resolve(path: String): String
}

/** A Node `Buffer` of [size] bytes, not cleared, for Node to read into. */
internal fun allocateNodeBuffer(size: Int): NodeBuffer = js("Buffer.allocUnsafe(size)")

/**
 * The names in the folder at [path] as the bytes the folder holds, `.` and `..` not among them. They cross as one
 * Buffer with a NUL after each, since no name holds a NUL, which costs one copy on Kotlin/Wasm instead of one per name.
 */
internal fun NodeFs.folderNames(path: NodeBuffer): List<OsString> {
    return joinedFolderNames(this, path).namesEndedByNul()
}

/** The names these bytes hold, a NUL after each. */
internal fun NodeBuffer.namesEndedByNul(): List<OsString> {
    val joined = toByteArray()
    val names = mutableListOf<OsString>()
    var start = 0
    for (end in joined.indices) {
        if (joined[end] != NUL) continue
        names += OsString.fromSystemBytes(joined.copyOfRange(start, end))
        start = end + 1
    }
    return names
}

private const val NUL: Byte = 0

private fun joinedFolderNames(
    fs: NodeFs,
    path: NodeBuffer,
): NodeBuffer = js(
    "Buffer.concat(fs.readdirSync(path, { encoding: 'buffer' }).flatMap(name => [name, Buffer.alloc(1)]))",
)

/** The target of the link at [path], as the bytes the link holds. */
internal fun NodeFs.linkTarget(path: NodeBuffer): OsString = readlinkSync(path, bufferEncoding).toOsString()

/** The absolute path [path] reaches with every link followed, as the C library's `realpath` gives it. */
internal fun NodeFs.nativeRealPath(path: NodeBuffer): Path = realPathOf(this, path).toKernPath()

private fun realPathOf(
    fs: NodeFs,
    path: NodeBuffer,
): NodeBuffer = js("fs.realpathSync.native(path, { encoding: 'buffer' })")
