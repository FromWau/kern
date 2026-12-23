import sift.runTool
import trials.trial

fun main(args: Array<String>) = when (args.firstOrNull()) {
    "trial" -> trial(args.drop(1))
    "plain" -> plain.plainMain(args[1])
    "hello" -> trials.hello(args[1])
    "klap" -> trials.klapMain(args.drop(1))
    else -> runTool(args.toList())
}
