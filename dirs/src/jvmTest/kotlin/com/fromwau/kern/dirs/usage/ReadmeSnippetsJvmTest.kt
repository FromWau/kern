package com.fromwau.kern.dirs.usage

import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.BaseDirsFactory
import com.fromwau.kern.dirs.current
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import com.fromwau.kern.result.onError
import com.fromwau.kern.result.onSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReadmeSnippetsJvmTest {
    private val printed = mutableListOf<String>()

    /** Stands in for the `println` the README's examples call, so a test can read what they print. */
    private fun println(message: String) {
        printed += message
    }

    /** The README's quick start `main`, as written there. */
    private fun quickStart() {
        BaseDirs.current()
            .flatMap { it.forApp("myapp") }
            .onSuccess { dirs -> println("config: ${dirs.config}, cache: ${dirs.cache}") }
            .onError { println("no folders for myapp: $it") }
    }

    @Test
    fun `the quick start prints the app's config folder under this platform's config root`() {
        val config = Path(BaseDirsFactory().create().assertSuccess().configHome, "myapp")

        quickStart()

        assertEquals(1, printed.size)
        assertTrue(printed.single().startsWith("config: $config, cache: "), printed.single())
    }
}
