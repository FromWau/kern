# Every call

Every public call of the module, by signature.

Part of [`fs-coroutines`](../README.md).

```kotlin
suspend fun <T> Path.awaitLock(
    wait: Duration = DEFAULT_LOCK_WAIT,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: suspend () -> T,
): Result<T, FileError>
suspend fun <T> Writer.awaitLock(
    name: String,
    wait: Duration = DEFAULT_LOCK_WAIT,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: suspend () -> T,
): Result<T, FileError>
suspend fun <T> AppDirs.awaitSingleInstance(
    name: String,
    wait: Duration = DEFAULT_LOCK_WAIT,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: suspend (instance: InstanceLock) -> T,
): Result<T, FileError>
suspend fun <T> AppDirs.awaitSingleInstance(
    key: Path,
    wait: Duration = DEFAULT_LOCK_WAIT,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: suspend (instance: InstanceLock) -> T,
): Result<T, FileError>
class FileWatcher(
    val path: Path,
    val watch: Watch = Watch.System(),
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(Int.MAX_VALUE),
) {
    val changes: Flow<Result<FileInfo, FileError>>
    val metadata: Flow<Result<FileInfo, FileError>>
    fun text(maxBytes: Long, trusted: Boolean = false): Flow<Result<String, FileError>>
    suspend fun collect(action: suspend (Result<FileInfo, FileError>) -> Unit)
}
fun Path.changes(
    watch: Watch,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(Int.MAX_VALUE),
): Flow<Result<FileInfo, FileError>>
fun Path.textChanges(
    maxBytes: Long,
    trusted: Boolean = false,
    watch: TextWatch,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(Int.MAX_VALUE),
): Flow<Result<String, FileError>>
sealed interface TextWatch {
    data class Read(val every: Duration) : TextWatch
}
sealed interface Watch : TextWatch {
    data class System(val retryAfter: Duration = 1.seconds, val retryAtMost: Duration = 30.seconds) : Watch
    data class Poll(val every: Duration = 1.seconds) : Watch
}
```
