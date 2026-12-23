package trials
actual fun atExit(block: () -> Unit) = Runtime.getRuntime().addShutdownHook(Thread(block))
actual fun exitNow(code: Int): Nothing { Runtime.getRuntime().halt(code); error("") }
actual fun threads(n: Int, block: (Int) -> Unit) { repeat(n) { i -> Thread { block(i) }.apply { isDaemon = true }.start() } }
