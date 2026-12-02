package com.fromwau.kern.exec

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

/** Where in the jar kern's spawn helper for x86_64 Linux lies. */
internal const val SPAWN_HELPER_RESOURCE = "kern/exec/linux-x86_64/spawn-helper"

/**
 * kern's spawn helper [helper] written to [cache]'s kern/exec folder for this user, its name holding its content's
 * hash, or why it cannot be used: no helper in the jar, a folder it cannot be written to, or a file of that name that
 * holds something else.
 */
internal fun spawnHelperIn(
    cache: Path,
    helper: ByteArray?,
): Result<Path, ExecError.Unsupported> {
    helper ?: return Err(ExecError.Unsupported("this jar holds no spawn helper for x86_64 Linux"))
    val hash = sha256(helper)
    val folder = cache.resolve("kern/exec")
    val file = folder.resolve("spawn-helper-${hash.take(HASH_PREFIX_CHARS)}")
    return try {
        Files.createDirectories(folder, PosixFilePermissions.asFileAttribute(OWNER_ONLY_FOLDER))
        Files.setPosixFilePermissions(folder, OWNER_ONLY_FOLDER)
        if (!Files.exists(file)) {
            write(folder, file, helper)
            removeOthers(folder, file)
        }
        // Another process of this user may have put something else there; only the helper's own bytes run.
        if (sha256(Files.readAllBytes(file)) == hash) {
            Ok(file)
        } else {
            Err(ExecError.Unsupported("$file does not hold this kern's spawn helper"))
        }
    } catch (e: Exception) {
        Err(ExecError.Unsupported("the spawn helper could not be written to $folder: $e"))
    }
}

/** Writes [helper] to a temp file in [folder], readable and runnable by its owner alone, then renames it to [file]. */
private fun write(
    folder: Path,
    file: Path,
    helper: ByteArray,
) {
    val temp = Files.createTempFile(folder, ".spawn-helper-", ".tmp")
    try {
        Files.write(temp, helper)
        Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("r-x------"))
        try {
            Files.move(temp, file, ATOMIC_MOVE)
        } catch (_: FileAlreadyExistsException) {
            // Another start of this user wrote it first; its content is checked like any other.
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, file)
        }
    } finally {
        Files.deleteIfExists(temp)
    }
}

/** Removes every helper in [folder] but [current], from other kern versions; one that will not go is left. */
private fun removeOthers(
    folder: Path,
    current: Path,
) {
    val others = try {
        Files.newDirectoryStream(folder, "spawn-helper-*").use { entries -> entries.filter { it != current } }
    } catch (_: Exception) {
        return
    }
    for (other in others) {
        try {
            Files.deleteIfExists(other)
        } catch (_: Exception) {
            // Left for the next new helper to try again; a start never fails over it.
        }
    }
}

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private val OWNER_ONLY_FOLDER = PosixFilePermissions.fromString("rwx------")

// Enough of the hash to tell two kern versions' helpers apart in one folder.
private const val HASH_PREFIX_CHARS = 16
