@file:OptIn(ExperimentalTestApi::class)

package com.fromwau.kern.crash.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MonospaceFontTest {
    @Test
    fun `narrow and wide letters take the same room`() = runComposeUiTest {
        setContent {
            Column {
                Text("iiiiiiiiii", fontFamily = MonospaceFont)
                Text("MMMMMMMMMM", fontFamily = MonospaceFont)
            }
        }

        val narrow = onNodeWithText("iiiiiiiiii").getUnclippedBoundsInRoot()
        val wide = onNodeWithText("MMMMMMMMMM").getUnclippedBoundsInRoot()

        assertEquals(wide.right - wide.left, narrow.right - narrow.left)
    }
}
