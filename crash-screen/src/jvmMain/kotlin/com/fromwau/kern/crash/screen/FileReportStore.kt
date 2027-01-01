package com.fromwau.kern.crash.screen

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toJavaPathOrNull
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.encodeUtf8
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.Path as JavaPath

private const val REPORT_NAME = "crash.json"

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
    private val temporaryName = "crash.${ProcessHandle.current().pid()}.tmp"
    private val openOptions = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    private val newFolder = ownerOnly("rwx------")
    private val newFile = ownerOnly("rw-------")

    override fun save(report: CrashReport): Boolean {
        val folder = folder ?: return false
        return withoutInterrupt { orElse(false) { replace(folder, report.toSavedText().encodeUtf8()) } }
    }

    /** By rename, so a process killed during the save leaves the report before, and never half of one. */
    private fun replace(
        folder: JavaPath,
        bytes: ByteArray,
    ): Boolean {
        // Before JDK 19, createDirectories refuses a folder that is there as a symlink.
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
            val _ = Files.move(temporary, folder.resolve(REPORT_NAME), StandardCopyOption.ATOMIC_MOVE)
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
        folder?.let { delete(it.resolve(REPORT_NAME)) }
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

/** What [block] gives, or [other] where the system refuses a file. */
private inline fun <T> orElse(
    other: T,
    block: () -> T,
): T = try {
    block()
} catch (_: IOException) {
    other
} catch (_: SecurityException) {
    other
}
