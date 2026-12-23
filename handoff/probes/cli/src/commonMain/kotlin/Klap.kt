package trials

import com.fromwau.kern.logger.*
import com.fromwau.kern.logger.file.FileSink
import com.fromwau.kern.path.Path
import com.fromwau.kern.process.exit
import com.fromwau.kern.result.*
import com.fromwau.kern.terminal.defaultTerminal
import com.fromwau.klap.*
import sift.personFormat
import kotlin.time.Duration.Companion.milliseconds

data class Unreadable(val folder: String) : ResultError

/** The logger beside klap's own output: klap runs the action, main closes the log, then ends the process. */
fun klapMain(args: List<String>) {
    val terminal = defaultTerminal()
    val log = Log.tag("sift")
    val cli = cli("sift") {
        val verbose = flag(short = 'v', long = "verbose").count()
        val file = option(long = "log-file")
        val dir = argument("dir")
        action {
            val level = if (verbose() > 0) LogLevel.DEBUG else LogLevel.INFO
            Log.configure {
                LoggerConfig(
                    listOfNotNull(
                        ConfiguredSink(StderrSink(format = personFormat(terminal.errAnsi)), SinkConfig(level)),
                        file()?.let { ConfiguredSink(FileSink(Path(it), onFailure = SinkFailure.Drop()), SinkConfig(LogLevel.VERBOSE)) },
                    ),
                )
            }.onError { error("$it") }
            repeat(5) { log.d { "step $it" } }
            if (dir() == "bad") {
                val failed: Result<String, Unreadable> = Err(Unreadable(dir()))
                failed.logError(log) { "cannot read ${dir()}" }.mapError { CliError.Domain(it, "cannot read ${it.folder}") }
            } else Ok("result line")
        }
    }
    val code = cli.run(args, terminal)
    val closed = Log.close(500.milliseconds)
    exit(if (closed.isError()) maxOf(code, 1) else code)
}
