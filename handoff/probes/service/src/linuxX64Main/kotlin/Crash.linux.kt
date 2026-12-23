import kotlin.experimental.ExperimentalNativeApi

@OptIn(ExperimentalNativeApi::class)
actual fun onCrash(block: (Throwable) -> Unit) {
    setUnhandledExceptionHook { e ->
        block(e)
        terminateWithUnhandledException(e)
    }
}
