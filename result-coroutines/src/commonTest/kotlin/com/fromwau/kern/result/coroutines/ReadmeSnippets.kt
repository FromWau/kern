package com.fromwau.kern.result.coroutines

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

// The README's quick start, run so it keeps matching the API. Its main is left out: js has no runBlocking.
class ReadmeSnippets {
    private data class NoForecast(val city: String) : ResultError

    private suspend fun forecast(city: String): Result<Int, NoForecast> {
        delay(100)  // stands in for a network call
        return if (city == "Atlantis") Err(NoForecast(city)) else Ok(city.length * 3)
    }

    @Test
    fun `the quick start forecasts every city or names the first without one`() = runTest {
        assertEquals(
            Ok(listOf(18, 12, 12)),
            listOf("Vienna", "Oslo", "Lima").parMapResult(concurrency = 2) { forecast(it) },
        )
        assertEquals(
            Err(NoForecast("Atlantis")),
            listOf("Vienna", "Atlantis").parMapResult(concurrency = 2) { forecast(it) },
        )
    }
}
