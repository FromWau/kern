# SLF4J calls this method by its name for each entry logged on another thread while the first one starts SLF4J.
-keepclassmembers class com.fromwau.kern.logger.slf4j.KernLogger {
    public void log(org.slf4j.event.LoggingEvent);
}
