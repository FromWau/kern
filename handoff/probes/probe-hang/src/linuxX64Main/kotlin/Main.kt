@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
import com.fromwau.kern.logger.*
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.milliseconds

fun main(args: Array<String>) {
    val _ = Log.configure { LoggerConfig(listOf(ConfiguredSink(if (args[1] == "err") StderrSink() else PlatformSink()))) }
    repeat(5000) { Log.tag("app").i { "line $it with some text to fill the pipe" } }
    val _ = Log.close(300.milliseconds)
    when (args[0]) {
        "return" -> Unit
        "wait" -> platform.posix.sleep(20u)
        "exitProcess" -> exitProcess(3)
        "_exit" -> { platform.posix.fflush(platform.posix.stdout); platform.posix._exit(3) }
    }
}
