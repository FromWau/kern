package sift.scan

import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

/** The library part: other tools could use it. It only knows a [TaggedLogger]. */
sealed interface ScanError : ResultError {
    val path: String

    data class NoSuchPath(override val path: String) : ScanError
    data class UnreadableFolder(override val path: String, val cause: IOException) : ScanError
    data class UnreadableFile(override val path: String, val cause: IOException) : ScanError
}

data class Scanned(val path: String, val lines: Int, val bytes: Long)

class Scanner(logger: Logger = Log) {
    private val walk = logger.tag("sift.walk")
    private val read = logger.tag("sift.read")

    /** Calls [found] from many threads, once for each file or problem. */
    suspend fun scan(
        root: String,
        workers: Int = 8,
        found: (Result<Scanned, ScanError>) -> Unit,
    ): Unit = coroutineScope {
        val files = Channel<Path>(1024)
        launch(Dispatchers.Default) {
            walk(Path(root), files, found)
            files.close()
        }
        repeat(workers) {
            launch(Dispatchers.Default) { for (file in files) found(read(file)) }
        }
    }

    private suspend fun walk(path: Path, files: Channel<Path>, found: (Result<Scanned, ScanError>) -> Unit) {
        currentCoroutineContext().ensureActive()
        val meta = SystemFileSystem.metadataOrNull(path)
        when {
            meta == null -> found(Err(ScanError.NoSuchPath("$path")))
            meta.isDirectory -> {
                walk.d { "entering $path" }
                val children = catching(IOException::class, { ScanError.UnreadableFolder("$path", it) }) {
                    SystemFileSystem.list(path)
                }
                when (children) {
                    is Result.Error -> found(children)
                    is Result.Success -> {
                        walk.v("count" to children.value.size) { "listed $path" }
                        children.value.sortedBy { it.name }.forEach { walk(it, files, found) }
                    }
                }
            }
            meta.isRegularFile -> files.send(path)
            else -> walk.i { "skipping $path, neither a file nor a folder" }
        }
    }

    private fun read(path: Path): Result<Scanned, ScanError> =
        catching(IOException::class, { ScanError.UnreadableFile("$path", it) }) {
            val bytes = SystemFileSystem.source(path).buffered().use { it.readByteArray() }
            val lines = bytes.count { it == '\n'.code.toByte() }
            read.v("bytes" to bytes.size, "lines" to lines) { "read $path" }
            Scanned("$path", lines, bytes.size.toLong())
        }
}
