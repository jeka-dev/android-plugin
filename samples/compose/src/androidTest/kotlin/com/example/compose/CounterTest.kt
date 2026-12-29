package com.example.compose

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class CounterTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun countsTheClicks() {
        rule.onNodeWithText(clicksText(0)).assertIsDisplayed()
        rule.onNodeWithText("Click me").performClick()
        rule.onNodeWithText(clicksText(1)).assertIsDisplayed()
    }
}
