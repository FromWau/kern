package com.fromwau.kern.env.test

import com.fromwau.kern.env.VariableError
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals

class FakeVariablesTest {
    @Test
    fun `a fake holds exactly its variables`() {
        val variables = FakeVariables(mapOf("LANG" to "de_AT.UTF-8", "EMPTY" to ""))

        assertEquals(Ok("de_AT.UTF-8"), variables["LANG"])
        assertEquals(Ok(""), variables["EMPTY"])
        assertEquals(Err(VariableError.NotPresent), variables["PATH"])
        assertEquals(
            mapOf(OsString("LANG") to OsString("de_AT.UTF-8"), OsString("EMPTY") to OsString("")),
            variables.allOs(),
        )
    }

    @Test
    fun `a fake of system values answers a value that is not text as not text`() {
        // A lone surrogate is not text on any host; built from its code, as Kotlin/JS may write a literal one as `?`.
        val raw = OsString("a${Char(0xD800)}")
        val variables = FakeVariables.ofOs(mapOf(OsString("RAW") to raw))

        assertEquals(raw, variables.getOs("RAW"))
        assertEquals(Err(VariableError.NotText(raw)), variables["RAW"])
    }

    @Test
    fun `an empty fake has nothing set`() {
        assertEquals(emptyMap(), FakeVariables().allOs())
    }
}
