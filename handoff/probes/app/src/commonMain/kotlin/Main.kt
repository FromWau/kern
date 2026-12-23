import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*
private val log = Log.tag("Scanner")
fun main() {
    log.i("files" to 412) { "scan complete" }
    log.i("files" to 413) { "second" }
    log.d { "cache hit" }
    Log.close().onError { failed -> println("log entries lost: ${failed.errors}") }
}
