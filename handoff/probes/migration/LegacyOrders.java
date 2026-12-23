import org.slf4j.*;
import java.util.*;

/** Order service as it runs in production today on SLF4J and Logback. */
public final class LegacyOrders {
    private static final Logger log = LoggerFactory.getLogger(LegacyOrders.class);
    private static final Logger audit = LoggerFactory.getLogger("audit");
    private static final Marker SECURITY = MarkerFactory.getMarker("SECURITY");

    public void handle(String requestId, String user, List<String> items) {
        MDC.put("requestId", requestId);
        MDC.put("user", user);
        try {
            log.debug("handling {} items for {}", items.size(), user);
            for (String item : items) reserve(item);
            audit.info("order placed items={}", items.size());
        } catch (IllegalStateException e) {
            log.error("order failed after {} items", items.size(), e);
        } finally {
            MDC.clear();
        }
    }

    private void reserve(String item) {
        if (item.startsWith("!")) log.warn(SECURITY, "suspicious item {}", item);
        if (item.isBlank()) throw new IllegalStateException("blank item", new RuntimeException("stock db timeout"));
        log.trace("reserved {}", item);
    }
}
