package com.shoppi.feature.catalog.csv

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogCsvImportProgressTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun loadingShowsUnknownThenLabelsActualProcessedRows() {
        val processed = mutableStateOf<Int?>(null)
        composeRule.setContent {
            ShoppiTheme { CatalogCsvImportProgress(processed.value, total = 4) }
        }
        composeRule.onNodeWithText("Importing rows…").assertExists()
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
        ).assertExists()

        composeRule.runOnIdle { processed.value = 2 }
        composeRule.onNodeWithText("Importing rows… 2 of 4 processed").assertExists()
        composeRule.onNodeWithTag("csvImportProgress").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.5f, 0f..1f)),
        )
    }
}
