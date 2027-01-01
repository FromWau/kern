package com.fromwau.kern.crash.screen

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toJavaPathOrNull
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.encodeUtf8
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.DirectoryIteratorException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicBoolean
import java.nio.file.Path as JavaPath

private const val REPORT_NAME = "crash.json"

// Around the id of the process that saves.
private const val TEMPORARY_PREFIX = "crash."
private const val TEMPORARY_SUFFIX = ".tmp"

/**
 * Keeps the report as `crash.json` in [folder], which a save makes where it is missing. By java.nio, as `kern:fs` has
 * no files on the JVM on Windows.
 *
 * Only the user may read the report. Windows has no permission bits for that: a new file there takes the rights of
 * its folder, which is in the user's own profile.
 */
internal class FileReportStore(folder: Path) : ReportStore {
    // Null for a path Java cannot name, where no report can be.
    private val folder: JavaPath? = folder.toJavaPathOrNull()

    // Made ahead of the crash, when there may be little memory left.
    private val temporaryName = "$TEMPORARY_PREFIX${ProcessHandle.current().pid()}$TEMPORARY_SUFFIX"
    private val openOptions = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    private val newFolder = ownerOnly("rwx------")
    private val newFile = ownerOnly("rw-------")

    private val isClearedForGood = AtomicBoolean()

    /** Held for the move of a save, so that a clear comes before it or after it. */
    private val moving = Any()

    override fun save(report: CrashReport): Boolean {
        val folder = folder ?: return false
        return withoutInterrupt { orElse(false) { replace(folder, report.toSavedText().encodeUtf8()) } }
    }

    /** By rename, so a process killed during the save leaves the report before, and never half of one. */
    private fun replace(
        folder: JavaPath,
        bytes: ByteArray,
    ): Boolean {
        // createDirectories refuses a folder that is there as a symlink in JDK 17 before 17.0.14, in 18 and in 19.
        if (!Files.isDirectory(folder)) {
            val _ = Files.createDirectories(folder, *newFolder)
        }
        // Named by the process, so that two that crash at once do not write into one file.
        val temporary = folder.resolve(temporaryName)
        delete(temporary)
        try {
            FileChannel.open(temporary, openOptions, *newFile).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) {
                    val _ = channel.write(buffer)
                }
                channel.force(true)
            }
            // Java leaves open whether this replaces a file. Its rename(2) and, on Windows, MoveFileEx both do, and
            // both refuse to replace a folder.
            synchronized(moving) {
                if (isClearedForGood.get()) return false
                val _ = Files.move(temporary, folder.resolve(REPORT_NAME), StandardCopyOption.ATOMIC_MOVE)
            }
            return true
        } finally {
            // Gone already after a rename.
            delete(temporary)
        }
    }

    override fun load(): CrashReport? {
        val file = folder?.resolve(REPORT_NAME) ?: return null
        // A failure may pass, and a folder or device in the file's place is not ours to delete.
        val bytes = withoutInterrupt { orElse(null) { readOrNull(file) } } ?: return null
        val report = if (bytes.size > MAX_SAVED_BYTES) null else savedReportOrNull(bytes.decodeUtf8())
        if (report == null) delete(file)
        return report
    }

    /** The bytes of [file], cut after the first one too many; null where it is no file. */
    private fun readOrNull(file: JavaPath): ByteArray? {
        if (!Files.isRegularFile(file)) return null
        return Files.newInputStream(file).use { it.readNBytes(MAX_SAVED_BYTES + 1) }
    }

    override fun clear() {
        val folder = folder ?: return
        delete(folder.resolve(REPORT_NAME))
        // Last, as after a crash on a full heap this may fail.
        deleteCutOffSaves(folder)
    }

    override fun clearForGood() {
        isClearedForGood.set(true)
        synchronized(moving) { clear() }
    }

    /** Deletes what saves left in [folder] that the end of their process cut off. It can hold log lines too. */
    private fun deleteCutOffSaves(folder: JavaPath) = orElse(Unit) {
        Files.newDirectoryStream(folder, "$TEMPORARY_PREFIX*$TEMPORARY_SUFFIX").use { files ->
            for (file in files) {
                val name = file.fileName.toString()
                val pid = name.removeSurrounding(TEMPORARY_PREFIX, TEMPORARY_SUFFIX).toLongOrNull() ?: continue
                // One with this process's own name is of an earlier process with the same id, or not wanted any more.
                if (name == temporaryName || !isRunning(pid)) delete(file)
            }
        }
    }

    /** Deletes [file] unless it is a folder, which Java would delete as well where it is empty. */
    private fun delete(file: JavaPath) = orElse(Unit) {
        if (!Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
            val _ = Files.deleteIfExists(file)
        }
    }
}

/** The attribute that makes a file or folder with [permissions], none where the system has no such permissions. */
private fun ownerOnly(permissions: String): Array<FileAttribute<*>> =
    if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
        arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(permissions)))
    } else {
        emptyArray()
    }

/** Whether a process [pid] runs, true where the system does not say. */
private fun isRunning(pid: Long): Boolean = try {
    ProcessHandle.of(pid).isPresent
} catch (_: RuntimeException) {
    // The JDK throws a plain one where a system call for the process fails.
    true
}

/** What [block] gives, or [other] where the system refuses a file. */
private inline fun <T> orElse(
    other: T,
    block: () -> T,
): T = try {
    block()
} catch (_: IOException) {
    other
} catch (_: DirectoryIteratorException) {
    // An IOException in the middle of a listing.
    other
} catch (_: SecurityException) {
    other
}
