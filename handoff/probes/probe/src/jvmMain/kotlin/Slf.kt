fun main() {
    org.slf4j.LoggerFactory.getLogger("com.example.db.Pool").info("{} started with {} connections", "main", 10)
    val _ = com.fromwau.kern.logger.Log.close()
}
