import com.fromwau.kern.logger.*
import org.slf4j.MDC

class OrderService(private val log: TaggedLogger, private val audit: TaggedLogger) {
    fun handle(requestId: String, user: String, items: List<String>) {
        MDC.put("requestId", requestId)
        MDC.put("user", user)
        try {
            log.d { "handling ${items.size} items for $user" }
            for (item in items) reserve(item)
            audit.i { "order placed items=${items.size}" }
        } catch (e: IllegalStateException) {
            log.e(e) { "order failed after ${items.size} items" }
        } finally {
            MDC.clear()
        }
    }

    private fun reserve(item: String) {
        if (item.startsWith("!")) log.w("marker" to "SECURITY") { "suspicious item $item" }
        if (item.isBlank()) throw IllegalStateException("blank item", RuntimeException("stock db timeout"))
        log.v { "reserved $item" }
    }
}
