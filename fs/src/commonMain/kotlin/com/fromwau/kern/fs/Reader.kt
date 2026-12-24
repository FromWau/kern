package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.printed
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map

/**
 * A read-only [Reader] on this folder, for a command that only looks: it reads as a [Writer] on the folder
 * reads, under the same rules, and never makes anything. It holds the folder open as a writer does, until
 * [Reader.close].
 *
 * ```kotlin
 * val notes = dirs.data.reader().getOrElse { return warn(it) }.use { data ->
 *     data.list("notes").getOrElse { return warn(it) }
 * }
 * ```
 *
 * @return the reader, its [Reader.root] this folder's real path; [FileError.NotFound] naming this path for a
 *   missing folder; [FileError.NotADirectory] when something else is there; or what resolving the folder answers.
 */
public fun Path.reader(): Result<Reader, FileError> = readOnly(rootRule = null)

/**
 * A read-only [Reader] on this folder that reads as a [privateWriter] reads: it refuses a root another user owns
 * or its group or everyone else may write or read, and reads only a file nobody else may change or read. It makes
 * nothing, as [reader] says.
 *
 * @return the reader; [FileError.Refused] naming the folder with [FileError.Refused.why] saying why it is not yours
 *   alone; otherwise what [reader] answers.
 */
public fun Path.privateReader(): Result<Reader, FileError> = readOnly(RootRule.Private)

private fun Path.readOnly(rootRule: RootRule?): Result<Reader, FileError> =
    newWriter(rootRule, create = false, owners = null).map { ReadOnlyReader(it, ownsWriter = true) }

/**
 * The reads of one folder, its [root], so a name you hand it can never reach outside: a [Writer] is one, and [reader]
 * and [Writer.reader] make one that cannot write. Each call keeps the rules [Writer] lists for names, the root and
 * symlinks.
 *
 * Closing one made by [reader] or [privateReader] lets go of the folder it holds, and its calls then answer
 * [FileError.Closed]. Closing [Writer.reader] does nothing, since its writer holds the folder; it answers
 * [FileError.Closed] once that writer is closed.
 */
public interface Reader : AutoCloseable {
    /** The real path of the folder this reads in, with no symlink in it. */
    public val root: Path

    /**
     * The whole file [name] as UTF-8 text; bytes that are not valid UTF-8 read as U+FFFD, but for an
     * unpaired surrogate as [Path.writeText] writes it, which reads as itself.
     *
     * @param maxBytes the largest file read; a larger one is [FileError.TooLarge]. Null reads it whole.
     * @param trusted refuses a file, the root, or a folder on the way, that someone besides you may change: another
     *   user owns it, or its group or everyone else may write it. For a child writer that includes each folder up to
     *   the root of the writer it was made from. That is [FileError.Refused] naming it, with [FileError.Refused.why]
     *   saying which, and nothing is read. Each call judges them anew. A private writer or reader reads this way
     *   always, and refuses a file its group or everyone else may read too, as [RefusedBecause.OthersMayRead].
     * @param streams reads a FIFO or a character device too, to its end, as `streams` reads it for [Path.readBytes]:
     *   it may block until a writer comes and closes it, and [maxBytes] is checked as it is read.
     * @return the text; [FileError.NotFound] when nothing is at [name]; [FileError.NotRegularFile] for a folder or
     *   anything else that is no file and not let through by [streams]; [FileError.Escapes] when a link leads out; or
     *   [FileError.Inaccessible].
     */
    public fun readText(
        name: String,
        maxBytes: Long? = null,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<String, FileError>

    /** [readText] for a name [list] gave, which may not be text. */
    public fun readText(
        name: OsString,
        maxBytes: Long? = null,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<String, FileError>

    /** [readText] as raw bytes, with the same rules and answers. */
    public fun readBytes(
        name: String,
        maxBytes: Long? = null,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<ByteArray, FileError>

    /** [readBytes] for a name [list] gave, which may not be text. */
    public fun readBytes(
        name: OsString,
        maxBytes: Long? = null,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<ByteArray, FileError>

    /**
     * Up to [maxBytes] from the start of the file [name], all of it when it is shorter, read as [readText] reads.
     *
     * @param maxBytes how many bytes to read at most; zero or less reads none.
     * @param trusted refuses a file, the root, or a folder on the way, that someone besides you may change, as
     *   [readText] refuses it.
     * @param streams reads a FIFO or a character device too, as [readText] reads it, until [maxBytes] came or it ends.
     * @return the bytes; or what [readText] answers for a file it would not read.
     */
    public fun readPrefix(
        name: String,
        maxBytes: Long,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<ByteArray, FileError>

    /** [readPrefix] for a name [list] gave, which may not be text. */
    public fun readPrefix(
        name: OsString,
        maxBytes: Long,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<ByteArray, FileError>

    /**
     * Opens the file [name] for reading in steps, as lines or chunks, as [Path.openRead] opens a path: for a file too
     * large to read whole with [readBytes]. It is found and judged once, here, as [readText] finds and judges it, and
     * the [ReadFile] keeps nothing else open: later reads read that file, wherever it is moved meanwhile.
     *
     * ```kotlin
     * val log = reader.openRead("logs/app.log").getOrElse { return warn(it) }
     * log.use { it.lines(maxLineBytes = 64 * 1024).forEach { line -> line.onSuccess(::println) } }
     * ```
     *
     * @param trusted refuses a file, the root, or a folder on the way, that someone besides you may change, as
     *   [readText] refuses it.
     * @param streams opens a FIFO or a character device too, as [readText] reads it: the open may block until a FIFO's
     *   writer comes, and each read until it writes or closes.
     * @return the open file, its [ReadFile.path] the root and [name]; or what [readText] answers for a file it would
     *   not read.
     */
    public fun openRead(
        name: String,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<ReadFile, FileError>

    /** [openRead] for a name [list] gave, which may not be text. */
    public fun openRead(
        name: OsString,
        trusted: Boolean = false,
        streams: Boolean = false,
    ): Result<ReadFile, FileError>

    /**
     * The target the symlink [name] holds, as it was written: a relative one is read from the link's folder. The link
     * itself is looked at, so its target may lie anywhere, or nowhere. [realName] answers where it leads below the
     * root.
     *
     * @return the target; [FileError.NotASymlink] naming [name] when something else is there; [FileError.NotFound]
     *   when nothing is; [FileError.Escapes] when a link on the way leads out; or [FileError.Inaccessible].
     */
    public fun readSymlink(name: String): Result<Path, FileError>

    /** [readSymlink] for a name [list] gave, which may not be text. */
    public fun readSymlink(name: OsString): Result<Path, FileError>

    /**
     * The names in the folder [folder], or in the root when it is null, in name order, each a name below the root that
     * the other calls take: `pkgs/a` for `a` in `pkgs`, and a bare `a` at the root. Each name is as the system holds
     * it, which may not be text, so hand it back to the calls that take an [OsString]. Each entry is listed as it is,
     * so a symlink is listed and not followed, and a leftover is listed too. A symlink on the way, or at [folder]
     * itself, is followed under the rules.
     *
     * ```kotlin
     * for (name in reader.list().getOrElse { return warn(it) }) {
     *     reader.readText(name).onSuccess { println("$name: $it") }
     * }
     * ```
     *
     * @return the names; [FileError.NotFound] when nothing is at [folder]; [FileError.NotADirectory] when it is no
     *   folder; [FileError.Escapes] when a link leads out; or [FileError.Inaccessible] when it may not be listed.
     */
    public fun list(folder: String? = null): Result<List<OsString>, FileError>

    /** [list] for a folder [list] gave, which may not be text. */
    public fun list(folder: OsString): Result<List<OsString>, FileError>

    /**
     * What is at [name], as [info] describes it.
     *
     * @param followLinks true describes what a symlink at [name] leads to, followed as [readText] follows it. False
     *   describes the link itself, its type [FileType.Symlink], wherever it leads.
     * @return the info; [FileError.NotFound] when nothing is there, [FileError.Escapes] when a link leads out, or
     *   [FileError.Inaccessible].
     */
    public fun info(
        name: String,
        followLinks: Boolean = true,
    ): Result<FileInfo, FileError>

    /** [info] for a name [list] gave, which may not be text. */
    public fun info(
        name: OsString,
        followLinks: Boolean = true,
    ): Result<FileInfo, FileError>

    /**
     * The name below the root of what is really at [name], each symlink on the way and at [name] itself followed as
     * [readText] follows it: `releases/43` for `current` when `current -> releases/43`. A [name] with no link on the
     * way comes back as its names joined by `/`. Null stands for the root itself, as it does for [list], and comes
     * back only when the links end there, such as for `self -> .` at the root or `a/up -> ..`.
     *
     * @return the name, or null for the root; [FileError.Escapes] when a link leads out; [FileError.NotFound] when
     *   nothing is at the end, such as for a link whose target is missing; [FileError.NotADirectory] when a name on
     *   the way is no folder; [FileError.Refused] for a private writer or reader when the root or a folder on the way
     *   is one someone besides you may change, as `trusted` refuses it for [readText]; or [FileError.Inaccessible].
     */
    public fun realName(name: String): Result<OsString?, FileError>

    /** [realName] for a name [list] gave, which may not be text. */
    public fun realName(name: OsString): Result<OsString?, FileError>
}

/** The reads of [writer] and nothing else, so code handed it cannot write; [close] closes [writer] if [ownsWriter]. */
internal class ReadOnlyReader(
    private val writer: Writer,
    private val ownsWriter: Boolean,
) : Reader by writer {
    override fun close() {
        if (ownsWriter) writer.close()
    }

    override fun toString(): String = printed("Reader", "root" to root, "isPrivate" to writer.isPrivate)
}
