@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.native.concurrent.ObsoleteWorkersApi::class)
package trials
import kotlinx.cinterop.staticCFunction
import kotlin.native.concurrent.Worker
private var hook: () -> Unit = {}
actual fun atExit(block: () -> Unit) { hook = block; platform.posix.atexit(staticCFunction<Unit> { runHook() }) }
private fun runHook() = hook()
actual fun exitNow(code: Int): Nothing { platform.posix._exit(code); error("") }
actual fun threads(n: Int, block: (Int) -> Unit) { repeat(n) { i -> Worker.start().executeAfter(0) { block(i) } } }
