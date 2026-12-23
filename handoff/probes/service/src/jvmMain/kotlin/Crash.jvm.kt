actual fun onCrash(block: (Throwable) -> Unit) {
    val before = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, e ->
        block(e)
        before?.uncaughtException(thread, e) ?: e.printStackTrace()
        Runtime.getRuntime().halt(1)
    }
}
