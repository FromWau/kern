package com.fromwau.kern.logger.slf4j

import java.util.concurrent.ConcurrentHashMap
import org.slf4j.ILoggerFactory
import org.slf4j.IMarkerFactory
import org.slf4j.Logger
import org.slf4j.helpers.BasicMarkerFactory
import org.slf4j.spi.MDCAdapter
import org.slf4j.spi.SLF4JServiceProvider

/** Connects SLF4J to the global `Log`. SLF4J finds it by its name in `META-INF/services`. */
internal class KernServiceProvider : SLF4JServiceProvider {
    private val loggers = ConcurrentHashMap<String, Logger>()
    private val loggerFactory = ILoggerFactory { name -> loggers.getOrPut(name) { KernLogger(name) } }
    private val markerFactory = BasicMarkerFactory()
    private val mdcAdapter = KernMdcAdapter()

    override fun getLoggerFactory(): ILoggerFactory = loggerFactory

    override fun getMarkerFactory(): IMarkerFactory = markerFactory

    override fun getMDCAdapter(): MDCAdapter = mdcAdapter

    // SLF4J asks for the highest version that works, and compares only the "2.0".
    override fun getRequestedApiVersion(): String = "2.0.99"

    override fun initialize() = Unit
}
