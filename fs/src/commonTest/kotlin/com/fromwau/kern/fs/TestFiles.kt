package com.fromwau.kern.fs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.test.hardLinkTo
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.map
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.readString
import kotlinx.io.writeString

// One folder per test process, so two concurrent runs, such as jvmTest beside linuxX64Test, never share files. It
// sits directly in the temp directory, so the last cleanup leaves nothing behind.
private val runDir: Path by lazy { scratchDir() }

/** A fresh, empty directory under this test process's run folder. Delete it with [deleteTree] in an `@AfterTest`. */
internal fun newTempDir(): Path = (runDir / Uuid.random().toString()).also(::createDirectoriesRaw)

/**
 * Makes [path] and the missing folders on the way with fs's own lowest calls, each one it makes [mode] whatever the
 * umask, since `002` would leave them `775`, a folder others may write that kern refuses. A private writer's root
 * takes [OWNER_ONLY_FOLDER].
 */
internal fun createDirectoriesRaw(
    path: Path,
    mode: Int = 0b111_101_101,
) {
    val missing = generateSequence(path) { it.parentOrNull() }
        .takeWhile { !followedExists(it) }
        .toList()
        .asReversed()
    missing.forEach { val _ = makeFolder(it, mode) }
    missing.filter { permissionBits(it) != null }.forEach { it.chmod(mode).assertSuccess() }
}

// The helpers below use fs's lowest calls rather than its public ones, so a test's setup never depends on the code
// under test, and take any path the platform does, Windows' long and non-ASCII ones included.

/** What is at [path] once links are followed, or null when nothing is there or it may not be looked up. */
internal fun followedFoundOrNull(path: Path): Found? = (probePath(path) as? PathProbe.Present)?.found

/** Writes [content] straight to the file, creating or emptying it. */
@IgnorableReturnValue
internal fun Path.writeRaw(content: String): Path = also { path ->
    openFileSink(path, append = false)
        .buffered()
        .use { it.writeString(content) }
}

internal fun Path.readRaw(): String = openFileSource(this)
    .buffered()
    .use { it.readString() }

/**
 * Deletes a tree, each symlink in it as a link, then removes the run folder once it holds no more test directories.
 * A folder in it still held open by this process, as by a writer left unclosed, fails the test once it is deleted.
 */
internal fun Path.deleteTree() {
    val held = if (parentOrNull() == runDir) heldFoldersBelow(this) else emptyList()
    deleteTreeOnly()
    check(held.isEmpty()) { "still held open: $held" }
}

// A folder that is a reparse point of a kind Windows has no filter for can be deleted, but not listed. Where a listing
// fails for another reason, the delete of the folder that is not empty tells.
private fun listedOrEmpty(folder: Path): Collection<Path> = try {
    fileCalls.list(folder)
} catch (_: IOException) {
    emptyList()
}

private fun Path.deleteTreeOnly() {
    val type = ownFileTypeAt(this)
    if (type == FileType.Symlink) {
        deleteLink(this)?.let { throw it }
    } else {
        if (type == FileType.Directory) listedOrEmpty(this).forEach { it.deleteTreeOnly() }
        fileCalls.delete(this, mustExist = false)
    }
    if (parentOrNull() == runDir && fileCalls.list(runDir).isEmpty()) {
        fileCalls.delete(runDir, mustExist = false)
    }
}

/** [WriteFolder.copyFile] of [from] to a new [to] beside it, as an in-place write backs a file up. */
internal fun copyFile(
    from: Path,
    to: Path,
    ownerOnly: Boolean = false,
): HeldFile = PathFolder(from.parentOrNull()).copyFile(from.nameOrEmpty(), to.nameOrEmpty(), ownerOnly)

/** A write id spelled the way a real one is, so a name a test puts beside a file reads as a write's backup. */
internal const val A_WRITE_ID = "0192d3a4-5b6c-7d8e-9f01-23456789abcd"

/** When the write [A_WRITE_ID] names started: the millisecond its first 48 bits count. */
internal val A_WRITE_START: Instant = Instant.fromEpochMilliseconds(0x0192d3a45b6c)

/** The copies of this file's leftovers of kind [K], for a test about one kind. */
internal inline fun <reified K : Leftover> Path.leftoverCopies(): Result<List<Path>, FileError> =
    leftovers().map { found -> found.filterIsInstance<K>().map { it.copy } }

/** What a walk yielded with every skipped entry left out, each file as its path, for a test about files alone. */
internal fun Sequence<Result<WalkEntry, WalkFailure>>.walkedFiles(): List<Result<Path, WalkFailure>> =
    mapNotNull { step ->
        when (step) {
            is Result.Success -> (step.value as? WalkEntry.File)?.let { Ok(it.path) }
            is Result.Error -> step
        }
    }.toList()

/** The [WalkEntry.File] a walk yields for [path] at [relative], timed as [info] reads it now. */
internal fun walkedFile(
    path: Path,
    relative: Path,
    size: Long,
    viaLink: Boolean,
): WalkEntry.File = WalkEntry.File(path, relative, size, path.info().assertSuccess().modifiedAt, viaLink)

/** How this write replaced its file, for a test about the way alone; [Copied.Unchanged] reads as null. */
internal fun Result<Copied, FileError>.way(): Result<WriteWay?, FileError> = map { (it as? Written)?.way }

/** Which file this name stands for, so a test can tell a file replaced by rename from one written in place. */
internal fun Path.fileKey(): FileKey = checkNotNull(fileKeyOrNull(this)) { "no file key for $this" }

/** Asserts this path's permissions are [bits] where the platform has any; Windows has none. */
internal fun Path.assertPermissions(bits: Int) {
    permissions().assertSuccess()?.let { assertEquals(Permissions(bits), it) }
}

/**
 * The mode a shared writer gives a folder under this process's umask, `755` narrowed by it, read from a folder made
 * at [probe] with fs's lowest call, asking for `777`. Windows keeps no modes, so there it is `755`.
 */
internal fun sharedFolderBits(probe: Path): Int {
    val _ = makeFolder(probe, 0b111_111_111)
    return (probe.permissions().assertSuccess()?.bits ?: 0b111_111_111) and 0b111_101_101
}

/** [sharedFolderBits] for a file: `644` narrowed by the umask, read from a file written at [probe]. */
internal fun sharedFileBits(probe: Path): Int {
    probe.writeRaw("")
    return (probe.permissions().assertSuccess()?.bits ?: 0b110_110_110) and 0b110_100_100
}

/**
 * Runs [block] with this path at mode [bits], `700` again afterwards so the cleanup can remove it. [block] is skipped
 * where [stillWorks] answers true under the mode, as for root or on Windows, which leaves nothing to observe.
 */
internal fun Path.withMode(
    bits: Int,
    stillWorks: () -> Boolean,
    block: () -> Unit,
) {
    chmod(bits).assertSuccess()
    try {
        if (stillWorks()) return
        block()
    } finally {
        chmod(0b111_000_000).assertSuccess()
    }
}

/**
 * Runs [block] with this folder at mode `000`, open again afterwards so the cleanup can remove it. [block] is skipped
 * where the folder can still be listed, as for root or on Windows, which leaves nothing to observe.
 */
internal fun Path.whileUnlistable(block: () -> Unit) = withMode(0, stillWorks = { list() is Result.Success }, block)

/** Whether the file system the tests run in keeps POSIX permissions, which Windows does not. */
internal fun hasPermissions(): Boolean = runDir.permissions().assertSuccess() != null

/** The symlinks a test made, removed before its folders so clearing a tree never follows one back into it. */
internal class TestLinks {
    private val made = mutableListOf<Path>()

    /** Makes [link] a symlink to [target]. */
    @IgnorableReturnValue
    fun make(
        link: Path,
        target: Path,
    ): Path {
        link.createSymlink(target).assertSuccess()
        made += link
        return link
    }

    /** Makes [link] a symlink holding [target] byte for byte, as [symlinkHolding] makes it. */
    @IgnorableReturnValue
    fun makeHolding(
        link: Path,
        target: String,
    ): Path {
        link.symlinkHolding(target)
        made += link
        return link
    }

    /** Removes each link that is still one, since a test may have put a file in its place. */
    fun removeAll() {
        made.forEach { if (it.isSymlink() == Ok(true)) it.delete().assertSuccess() }
    }
}

/**
 * Opens and judges this file as a judged read does, without the type check and folder judgement before the open, and
 * reads it whole; [onOpened] runs right after the open, so a test can change the file in between.
 */
internal fun Path.readWhole(
    maxBytes: Long?,
    accept: ((FileInfo) -> Boolean)? = null,
    trusted: Boolean = false,
    streams: Boolean = false,
    onOpened: () -> Unit = {},
): Result<ByteArray, FileError.ReadFileError> =
    openChecked(accept, trusted, streams, onOpened).flatMap { readOpened(it, maxBytes) }

/** Makes this path a symlink holding [target] byte for byte, a trailing slash kept, which a kotlinx-io Path drops. */
@IgnorableReturnValue
internal expect fun Path.symlinkHolding(target: String): Path

/**
 * This path made a hard link to [target]; false where the system refuses an app one, as Android does, so a test of
 * hard links has nothing to check there.
 */
internal fun Path.hardLinkedTo(target: Path): Boolean {
    val refused = hardLinkTo(target).errorOrNull()
    if (refused is FileError.WriteFailed && refused.cause == SystemCause.Denied) return false
    assertEquals(null, refused)
    return true
}

/**
 * What this process holds open at [folder] or below it, as `/proc/self/fd` names each, one removed since included; null
 * where there is no such folder to read, as on Apple and Windows.
 */
internal fun heldOpenAtOrBelow(folder: Path): List<String>? {
    val fds = Path("/proc/self/fd").list().getOrNull() ?: return null
    val real = folder.realPath().getOrNull() ?: folder
    return fds
        .mapNotNull { fd -> fd.readSymlink().getOrNull()?.toString()?.removeSuffix(" (deleted)") }
        .filter { it == real.toString() || it.startsWith("$real/") }
}

// Files are left out: a test that stands in for a killed write leaves its temp open on purpose.
private fun heldFoldersBelow(folder: Path): List<String> = heldOpenAtOrBelow(folder)
    .orEmpty()
    .filter { followedFoundOrNull(Path(it))?.type == FileType.Directory }

/**
 * How many descriptors this process holds open on the folder at [path] itself, as [heldOpenAtOrBelow] reads them; null
 * where there is nothing to count, as where no folder is [held open][foldersHeldOpen].
 */
internal fun heldOpenCount(path: Path): Int? =
    if (rootsHeldOpen) heldOpenAtOrBelow(path)?.count { it == path.toString() } else null

/** Whether a walk holds the folder it lists open; WASI, Windows and Node outside Linux reach each by its path. */
internal val foldersHeldOpen: Boolean by lazy {
    openFolder(runDir, followLast = true, toList = false).also { it?.close() } != null
}

/** Why a test of what kern holds open checks nothing where [foldersHeldOpen] is false. */
internal const val NO_FOLDER_HELD = "skipped: kern holds no folder open here, it reaches each by its path"

/**
 * Whether a writer holds its root open, as it does on every host but Windows, where a folder held open could not be
 * removed or renamed, and WASI, which cannot tell a Windows host.
 */
internal val rootsHeldOpen: Boolean get() = hostOs != HostOs.Windows && !underWasi

/**
 * The OS of the machine the tests run on, also under WASI, whose runtime hides it: the build names it there in
 * `KERN_WASI_HOST`, as Gradle's `os.name`.
 */
internal val testHostOs: HostOs by lazy {
    if (underWasi) HostOs.of(SystemVariables["KERN_WASI_HOST"].getOrNull()) else hostOs
}

/** Whether a file kern holds open cannot be moved or deleted: wasmtime on Windows opens without FILE_SHARE_DELETE. */
internal val heldFilesStayPut: Boolean get() = underWasi && testHostOs == HostOs.Windows

/** Asserts a move or delete of a file kern holds open was refused as Denied, as it is where [heldFilesStayPut]. */
internal fun EmptyResult<FileError>.assertHeldFileRefused() {
    assertEquals(SystemCause.Denied, assertError<FileError.WriteFailed>().cause)
}

/** The longest path in bytes this host's system calls take: Apple's PATH_MAX is 1024, Linux's 4096. */
internal val hostPathMaxBytes: Int
    get() = if (testHostOs is HostOs.Apple) 1024 else 4096

/**
 * How many folders named [name] below [from] are enough for two such chains joined to pass [pathMax] a folder or two
 * before their end, each path a test hands the system staying under it with room for a few more short names.
 */
internal fun foldersUnderPathMax(
    from: Path,
    name: String,
    pathMax: Int = hostPathMaxBytes,
): Int {
    val left = pathMax - from.toString().encodeToByteArray().size
    val step = name.encodeToByteArray().size + 1
    return minOf(left / (2 * step) + 2, (left - 64) / step)
}

/**
 * Makes [from] and [levels] folders named [name] below it, one in the other, and answers the last. None is looked up
 * first, as [createDirectoriesRaw] does: on Windows a lookup of a missing one goes through every name on its way.
 */
@IgnorableReturnValue
internal fun makeChain(
    from: Path,
    name: String,
    levels: Int,
): Path {
    val folders = generateSequence(from) { it / name }.take(levels + 1).toList()
    for (folder in folders) {
        val _ = makeFolder(folder, 0b111_101_101)
    }
    return folders.last()
}

/** Why a test that needs a removed root's file key kept from a new folder checks nothing under WASI. */
internal const val NO_ROOT_HELD_UNDER_WASI =
    "skipped: under WASI a writer holds no root open, so a new folder may take a removed root's file key"

/** Why a test of a writer's held root checks nothing where [rootsHeldOpen] is false. */
internal const val NO_ROOT_HELD = "skipped: a writer holds no root open on Windows or WASI"

/** Whether this runtime takes an OS lock on a file, which WASI does not. */
internal val locksHere: Boolean
    // Decided by host, never by a probe, so Node on Windows, which answers Unsupported, fails the lock tests.
    get() = !underWasi

/** Why a test that takes a lock checks nothing where [locksHere] is false. */
internal const val NO_LOCKS = "skipped: this runtime takes no file lock"

/** Whether this runtime sets permission bits, which WASI has none of. */
internal val chmodHere: Boolean by lazy { runDir.chmod(0b111_101_101) is Result.Success }

/** Why a test that sets permission bits checks nothing where [chmodHere] is false. */
internal const val NO_CHMOD = "skipped: WASI has no permission bits to set"

/** Whether this runtime makes a symlink to any target, which wasmtime does not. */
internal val anyLinkTargetHere: Boolean by lazy {
    val probe = runDir / "link-probe-${Uuid.random()}"
    val made = probe.createSymlink(runDir) is Result.Success
    if (made) probe.delete().assertSuccess()
    made
}

/** Why a test that makes a link leading out of its folder checks nothing where [anyLinkTargetHere] is false. */
internal const val NO_LINK_OUT = "skipped: wasmtime refuses a symlink to an absolute target"

/** Whether the tests run under WASI. */
internal expect val underWasi: Boolean

/** Whether kern reads and sets who may reach an open file, which it does not on Windows, Node and WASI. */
internal expect val readsAccess: Boolean

/** Whether this runtime can run a program at all, which WASI cannot. */
internal val programsRunHere: Boolean get() = !underWasi

/** Why a test of whether a file may be run checks nothing where [programsRunHere] is false. */
internal const val NO_PROGRAMS = "skipped: WASI has no execute bit and no call that runs a program"

/** Whether `.` resolves here; WASI pre-opens no folder above its working directory `/`, so it is NotFound there. */
internal val workingDirectoryHere: Boolean by lazy { Path(".").realPath() is Result.Success }

/** Why a test of a path read from the working directory checks nothing where [workingDirectoryHere] is false. */
internal const val NO_WORKING_DIRECTORY = "skipped: WASI pre-opens no folder above the working directory /"

/** Each of [names] as the units a listing gives it. */
internal fun osNames(vararg names: String): List<OsString> = names.map(::OsString)

/** Whether this file system takes only names in UTF-8, as APFS and wasmtime do. */
internal val onlyUtf8NamesHere: Boolean
    // Decided by host, never by a probe, so a Linux that stops taking such names fails rather than skips.
    get() = testHostOs is HostOs.Apple || underWasi

/** Why a test of a name not in UTF-8 checks nothing where [onlyUtf8NamesHere] is true. */
internal const val ONLY_UTF8_NAMES = "skipped: this file system takes only names in UTF-8, as APFS and wasmtime"

/**
 * Names a system may hold that are not text: `caf`, the byte E9 and `.txt`, which a Windows host cannot hold, and
 * `caf`, a lone surrogate and `.txt`, its WTF-8 bytes on a POSIX host and its one UTF-16 unit on Windows.
 */
internal fun oddNames(): List<OsString> = listOfNotNull(
    OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x2E, 0x74, 0x78, 0x74)),
    OsString("caf" + Char(0xD800) + ".txt"),
)
