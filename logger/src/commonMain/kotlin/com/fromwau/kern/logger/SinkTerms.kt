package com.fromwau.kern.logger

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher

/**
 * What a logger gives a sink as it is added.
 *
 * @param retireTimeout how long it may still write once it is removed.
 * @param dropReportQuiet how long it must have dropped nothing before its next drop is reported again.
 * @param dispatchers makes what its worker and its deadlines run on.
 */
internal class SinkTerms(
    val retireTimeout: Duration = 5.seconds,
    val dropReportQuiet: Duration = 1.minutes,
    val dispatchers: () -> CoroutineDispatcher = ::sinkDispatcher,
)
