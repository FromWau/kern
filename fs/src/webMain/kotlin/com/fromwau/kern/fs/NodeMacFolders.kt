@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.NodeBuffer
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.path.toOsString

/** macOS's calls on a name in an open folder, and on the folder itself. Each answers the errno of a failure. */
internal external interface MacFolderCalls : JsAny {
    /** `openat` of [path], read from [folder]: the descriptor, or the errno below 0. */
    fun open(
        folder: Int,
        path: NodeBuffer,
        flags: Int,
    ): Int

    /** `close`, a failure ignored. Node's own warns in a worker thread about a descriptor Node did not open. */
    fun close(fd: Int)

    /** `fstatat` of [path], read from [folder], a link at its last name followed only with [followLast]. */
    fun status(
        folder: Int,
        path: NodeBuffer,
        followLast: Boolean,
    ): MacStatus

    /** `readlinkat` of the link at [path], read from [folder], cut at 1024 bytes. */
    fun readLink(
        folder: Int,
        path: NodeBuffer,
    ): AttributeRead

    /** The names `readdir_r` gives of the folder [folder], `.` and `..` left out, each ended by a NUL. */
    fun names(folder: Int): AttributeRead

    /** The path `fgetattrlist` gives of what is open as [fd], or null where it gives none of up to 1023 bytes. */
    fun place(fd: Int): NodeBuffer?
}

/** What a `struct stat` held, or null [stats] with the [errno]. */
internal external interface MacStatus : JsAny {
    val errno: Int
    val stats: NodeStats?
}

// The layouts are those of xnu's sys/stat.h, sys/dirent.h and sys/attr.h with a 64-bit inode, the same on x64 and
// arm64: struct stat 144 bytes, struct dirent 1048, struct attrlist 24. x64 has a 32-bit inode behind each plain name
// that takes or gives one of those, and the 64-bit one behind $INODE64; arm64 has only the plain name. openat reads its
// mode, a variadic argument, with O_CREAT alone, which no call here passes.
internal fun openMacFolders(
    ffi: JsAny,
    arch: String,
): FfiOpening = js(
    """(() => {
        const wide = arch === 'x64' ? '\u0024INODE64' : '';
        const FSTATAT = 'fstatat' + wide, FDOPENDIR = 'fdopendir' + wide, READDIR_R = 'readdir_r' + wide;
        const calls = {
            openat: { arguments: ['int32', 'buffer', 'int32'], return: 'int32' },
            close: { arguments: ['int32'], return: 'int32' },
            [FSTATAT]: { arguments: ['int32', 'buffer', 'buffer', 'int32'], return: 'int32' },
            readlinkat: { arguments: ['int32', 'buffer', 'buffer', 'uint64'], return: 'int64' },
            [FDOPENDIR]: { arguments: ['int32'], return: 'pointer' },
            [READDIR_R]: { arguments: ['pointer', 'buffer', 'buffer'], return: 'int32' },
            closedir: { arguments: ['pointer'], return: 'int32' },
            fgetattrlist: { arguments: ['int32', 'buffer', 'buffer', 'uint64', 'uint64'], return: 'int32' },
            __error: { arguments: [], return: 'pointer' },
        };
        let c;
        try {
            c = ffi.dlopen('libSystem.B.dylib', calls).functions;
        } catch (e) {
            return { calls: null, denied: e.code === 'ERR_ACCESS_DENIED' };
        }
        const PATH_MAX = 1024, AT_SYMLINK_NOFOLLOW = 0x20, ATTR_CMN_FULLPATH = 0x08000000, EIO = 5;
        const READABLE = 0x01100000; // O_RDONLY | O_DIRECTORY | O_CLOEXEC
        const zero = BigInt(0), second = BigInt(1000000000);
        const cPath = (path) => Buffer.concat([path, Buffer.alloc(1)]);
        // errno must be read by the very next ffi call, as openLibc does. A 0 would read as success, or as descriptor 0.
        const errno = () => ffi.getInt32(c.__error(), 0) || EIO;
        const time = (b, at) => b.readBigInt64LE(at) * second + b.readBigInt64LE(at + 8);
        // Named before it is returned: Kotlin/JS writes an arrow that only returns a literal without its parentheses.
        const statsIn = (b) => {
            const stats = {
                dev: BigInt(b.readInt32LE(0)),
                mode: BigInt(b.readUInt16LE(4)),
                nlink: BigInt(b.readUInt16LE(6)),
                ino: b.readBigInt64LE(8),
                uid: BigInt(b.readUInt32LE(16)),
                gid: BigInt(b.readUInt32LE(20)),
                mtimeNs: time(b, 48),
                ctimeNs: time(b, 64),
                size: b.readBigInt64LE(96),
            };
            return stats;
        };
        const namesOf = (stream) => {
            const entry = Buffer.alloc(1048), result = Buffer.alloc(8);
            const names = [];
            while (true) {
                const code = c[READDIR_R](stream, entry, result);
                if (code !== 0) return { errno: code, bytes: null };
                if (result.readBigUInt64LE(0) === zero) return { errno: 0, bytes: Buffer.concat(names) };
                const name = Buffer.from(entry.subarray(21, 21 + entry.readUInt16LE(18)));
                const text = name.toString('latin1');
                if (text !== '.' && text !== '..') names.push(name, Buffer.alloc(1));
            }
        };
        return {
            denied: false,
            calls: {
                open: (folder, path, flags) => {
                    const fd = c.openat(folder, cPath(path), flags);
                    return fd < 0 ? -errno() : fd;
                },
                close: (fd) => { c.close(fd) },
                status: (folder, path, followLast) => {
                    const b = Buffer.alloc(144);
                    const failed = c[FSTATAT](folder, cPath(path), b, followLast ? 0 : AT_SYMLINK_NOFOLLOW) !== 0;
                    return failed ? { errno: errno(), stats: null } : { errno: 0, stats: statsIn(b) };
                },
                readLink: (folder, path) => {
                    const b = Buffer.alloc(PATH_MAX);
                    const length = Number(c.readlinkat(folder, cPath(path), b, BigInt(PATH_MAX)));
                    return length < 0
                        ? { errno: errno(), bytes: null }
                        : { errno: 0, bytes: b.subarray(0, length) };
                },
                // Read through a descriptor of its own, since a stream closes the one it is given and moves its place.
                names: (folder) => {
                    const fd = c.openat(folder, cPath(Buffer.from('.')), READABLE);
                    if (fd < 0) return { errno: errno(), bytes: null };
                    const stream = c[FDOPENDIR](fd);
                    if (stream === zero) {
                        const failed = errno();
                        c.close(fd);
                        return { errno: failed, bytes: null };
                    }
                    try {
                        return namesOf(stream);
                    } finally {
                        c.closedir(stream);
                    }
                },
                place: (fd) => {
                    const asked = Buffer.alloc(24);
                    asked.writeUInt16LE(5, 0);
                    asked.writeUInt32LE(ATTR_CMN_FULLPATH, 4);
                    // Room for the 8192 bytes the kernel tells some processes, so what is cut short is never read.
                    const b = Buffer.alloc(12 + 8192);
                    if (c.fgetattrlist(fd, asked, b, BigInt(b.length), zero) !== 0) return null;
                    const start = 4 + b.readInt32LE(4), size = b.readUInt32LE(8);
                    if (size < 2 || size > PATH_MAX || start < 12 || start + size > b.readUInt32LE(0)) return null;
                    const path = b.subarray(start, start + size - 1);
                    return b[start + size - 1] !== 0 || path.includes(0) ? null : path;
                },
            },
        };
    })()""",
)

/**
 * The folders of macOS held open through [calls], for a path Node's own calls refuse as too long; null where there are
 * none, or where they do not answer what Node answers, since a struct laid out otherwise reads as garbage. They are
 * asked about [knownLink], a link to a folder, which `/etc` is on every macOS.
 */
internal fun macFolderOpener(
    calls: MacFolderCalls?,
    knownLink: Path = Path("/etc"),
): FolderOpener? {
    if (calls == null || !calls.answersAsNode(knownLink)) return null
    return { path, followLast, toList -> calls.openFolderIn(WORKING_DIRECTORY, path, followLast, toList) }
}

/** Whether what these calls tell of [link], the folder it is in and the one it leads to is what Node tells. */
private fun MacFolderCalls.answersAsNode(link: Path): Boolean = try {
    val folder = link.folderOrDot()
    val place = nodeFs.nativeRealPath(link.toNodeBuffer())
    openFolderIn(WORKING_DIRECTORY, folder, followLast = true, toList = true).use { above ->
        above.list().toSet() == nodeFs.folderNames(folder.toNodeBuffer()).toSet() &&
            sameAsNode(link) &&
            sameAsNode(place) &&
            above.readLink(link.nameOrEmpty()) == nodeFs.linkTarget(link.toNodeBuffer()) &&
            openFolderIn(WORKING_DIRECTORY, link, followLast = true, toList = false).use { it.placeOrNull() } == place
    } && !opensThrough(link)
} catch (_: Throwable) {
    // Whatever these calls threw, a walk without them answers what it can.
    false
}

/** Whether an open that is to follow no link follows [link] all the same. */
private fun MacFolderCalls.opensThrough(link: Path): Boolean {
    val opened = open(WORKING_DIRECTORY, link.toNodeBuffer(), SEARCH_OPEN)
    if (opened >= 0) close(opened)
    return opened >= 0
}

private fun MacFolderCalls.sameAsNode(path: Path): Boolean {
    val told = status(WORKING_DIRECTORY, path.toNodeBuffer(), followLast = false).stats ?: return false
    return sameStats(told, nodeFs.lstatSync(path.toNodeBuffer(), bigintStats))
}

private fun sameStats(
    told: NodeStats,
    node: NodeStats,
): Boolean = js("Object.keys(told).every(key => told[key] === node[key])")

private fun MacFolderCalls.openFolderIn(
    folder: Int,
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder {
    val flags = if (toList) O_DIRECTORY or O_CLOEXEC else SEARCH_OPEN and O_NOFOLLOW.inv()
    val opened = reaching(folder, path, followLast) { at, name ->
        open(at, name, if (followLast) flags else flags or O_NOFOLLOW)
    }
    if (opened < 0) throw errnoFailure(path, -opened)
    return MacFolder(this, opened, path)
}

/**
 * What [call] answers for [path], read from [folder], or for what its links lead to where the system refused a path
 * shorter than its limit as too long, as native `reaching` has it. A failure is its errno below 0.
 */
private fun MacFolderCalls.reaching(
    folder: Int,
    path: Path,
    followLast: Boolean,
    call: (folder: Int, path: NodeBuffer) -> Int,
): Int {
    val answer = call(folder, path.toNodeBuffer())
    val refused = answer == failed(Errno.ENAMETOOLONG) && path.encodedBytes().size < MAC_PATH_MAX
    // Only a real path or a single name is asked for unfollowed, and no link is on the way to either.
    if (!refused || !followLast) return answer
    return MacHops(this).reachByFolders(path, followLast = true, folder) { at, name ->
        call(at, Path(name).toNodeBuffer())
    }
}

/** The answer of a call here that failed for [reason]. */
private fun failed(reason: Errno): Int = -checkNotNull(reason.valueHere()) { "macOS numbers $reason" }

private class MacHops(private val calls: MacFolderCalls) : HopCalls {
    override val workingDirectory: Int = WORKING_DIRECTORY

    override fun openFolder(
        folder: Int,
        way: OsString,
    ): Int = calls.open(folder, Path(way).toNodeBuffer(), SEARCH_OPEN)

    override fun readTarget(
        folder: Int,
        name: OsString,
    ): TargetRead {
        val read = calls.readLink(folder, Path(name).toNodeBuffer())
        val target = read.bytes
        return when {
            target == null && read.errno == Errno.EINVAL.valueHere() -> TargetRead.NoLink
            target == null -> TargetRead.Failed(-read.errno)
            target.length == 0 -> TargetRead.Failed(failed(Errno.ENOENT))
            // A target that fills the buffer may have been cut short.
            target.length >= MAC_PATH_MAX -> TargetRead.Failed(failed(Errno.ENAMETOOLONG))
            else -> TargetRead.Target(target.toOsString())
        }
    }

    override fun close(folder: Int) = calls.close(folder)

    override fun looped(): Int = failed(Errno.ELOOP)
}

/** An [OpenFolder] open as [fd] through [calls], opened by [path], which names it in a failure. */
private class MacFolder(
    private val calls: MacFolderCalls,
    private val fd: Int,
    private val path: Path,
) : OpenFolder {
    override fun status(): EntryStatus = nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }.entryStatus()

    override fun list(): List<OsString> {
        val read = calls.names(fd)
        return (read.bytes ?: throw errnoFailure(path, read.errno)).namesEndedByNul()
    }

    override fun statusOf(name: OsString): EntryStatus {
        val told = calls.status(fd, Path(name).toNodeBuffer(), followLast = false)
        return (told.stats ?: throw errnoFailure(path / name, told.errno)).entryStatus()
    }

    override fun infoThrough(name: OsString): FileInfo = statsThrough(name).toFileInfo()

    fun statsThrough(name: OsString): NodeStats {
        var stats: NodeStats? = null
        val answer = calls.reaching(fd, Path(name), followLast = true) { folder, at ->
            val told = calls.status(folder, at, followLast = true)
            stats = told.stats
            -told.errno
        }
        return stats ?: throw errnoFailure(path / name, -answer)
    }

    override fun readLink(name: OsString): OsString {
        val read = calls.readLink(fd, Path(name).toNodeBuffer())
        val target = read.bytes ?: throw errnoFailure(path / name, read.errno)
        if (target.length < MAC_PATH_MAX) return target.toOsString()
        throw OsCallFailure(SystemCause.Other, path / name, "link target longer than $MAC_PATH_MAX bytes")
    }

    override fun open(
        path: Path,
        followLast: Boolean,
        toList: Boolean,
    ): OpenFolder = calls.openFolderIn(fd, path, followLast, toList)

    override fun openFile(
        name: OsString,
        followLast: Boolean,
        about: Path,
    ): FileSource {
        val opened = openReadable(streams = false, MacOpening(name, followLast, about))
        return nodeFileSource(opened, about) { calls.close(opened) }
    }

    override fun placeOrNull(): Path? = calls.place(fd)?.toKernPath()?.takeIf { it.isAbsolute }

    override fun close() = calls.close(fd)

    /** One open of the file [name] in this folder for reading; [about] is the path a failure names. */
    private inner class MacOpening(
        private val name: OsString,
        private val followLast: Boolean,
        private val about: Path,
    ) : DescriptorCalls<Int> {
        override fun open(nonBlocking: Boolean): Opened<Int> {
            val flags = O_CLOEXEC or
                (if (followLast) 0 else O_NOFOLLOW) or
                (if (nonBlocking) O_NONBLOCK else 0)
            val opened = calls.reaching(fd, Path(name), followLast) { folder, at -> calls.open(folder, at, flags) }
            return if (opened < 0) Opened.Failed(-opened) else Opened.Fd(opened)
        }

        override fun typeThere(): FileType? = try {
            if (followLast) statsThrough(name).fileType() else statusOf(name).info.type
        } catch (_: OsCallFailure) {
            null
        }

        override fun typeOf(fd: Int): FileType = nodeCall(about) { nodeFs.fstatSync(fd, bigintStats) }.fileType()

        override fun unblock(fd: Int): Exception? = null

        override fun close(fd: Int) = calls.close(fd)

        override fun failure(errno: Int): Exception = errnoFailure(about, errno)
    }
}

// macOS's PATH_MAX and flags from sys/syslimits.h and fcntl.h; the stand-in the tests run on another host takes them.
private const val MAC_PATH_MAX = 1024
private const val WORKING_DIRECTORY = -2
private const val O_NONBLOCK = 0x4
private const val O_NOFOLLOW = 0x100
private const val O_DIRECTORY = 0x100000
private const val O_CLOEXEC = 0x1000000

/** A folder opened to look up names in, which it need not let be listed; systems before macOS 13 open it to read. */
private const val SEARCH_OPEN = 0x40000000 or O_DIRECTORY or O_NOFOLLOW or O_CLOEXEC

internal actual fun foldersPastLimitOrNull(): FolderOpener? =
    if (hostOs == HostOs.Apple.MacOs) macFolderOpener(nodeMacFoldersOrNull) else null
