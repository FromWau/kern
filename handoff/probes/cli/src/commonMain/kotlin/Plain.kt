package plain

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

class Scanner {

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
                val children = catching(IOException::class, { ScanError.UnreadableFolder("$path", it) }) {
                    SystemFileSystem.list(path)
                }
                when (children) {
                    is Result.Error -> found(children)
                    is Result.Success -> {
                        children.value.sortedBy { it.name }.forEach { walk(it, files, found) }
                    }
                }
            }
            meta.isRegularFile -> files.send(path)
            else -> Unit
        }
    }

    private fun read(path: Path): Result<Scanned, ScanError> =
        catching(IOException::class, { ScanError.UnreadableFile("$path", it) }) {
            val bytes = SystemFileSystem.source(path).buffered().use { it.readByteArray() }
            val lines = bytes.count { it == '\n'.code.toByte() }
            Scanned("$path", lines, bytes.size.toLong())
        }
}

@OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
fun plainMain(dir: String) {
    val terminal = com.fromwau.kern.terminal.defaultTerminal()
    val files = kotlin.concurrent.atomics.AtomicInt(0)
    runBlocking {
        Scanner().scan(dir) { it.onSuccess { f -> files.addAndFetch(1); terminal.out("${f.lines}\t${f.path}\n") }.onError { e -> terminal.err("sift: $e\n") } }
    }
    terminal.err("sift: finished files=${files.load()}\n")
    com.fromwau.kern.process.exit(0)
}
