package com.syrok0010.nextgallery.app.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.syrok0010.nextgallery.R
import com.syrok0010.nextgallery.core.ui.theme.NextGalleryTheme
import com.syrok0010.nextgallery.feature.deletion.FreeSpaceSort
import com.syrok0010.nextgallery.string
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FreeSpaceSummaryTest {
    @get:Rule val rule = createComposeRule()

    @Test fun narrowRussianSortButtonFitsBesideSummaryAtLargeFontScale() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(base.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ru"))
            fontScale = 1.3f
        }
        val context = base.createConfigurationContext(config)
        rule.setContent {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides config,
                LocalDensity provides Density(
                    base.resources.displayMetrics.density,
                    config.fontScale,
                ),
            ) {
                NextGalleryTheme {
                    Box(Modifier.width(320.dp)) {
                        var sort by remember { mutableStateOf(FreeSpaceSort.SizeDescending) }
                        FreeSpaceSummary(1_600_000_000L, 25, sort) { sort = it }
                    }
                }
            }
        }

        val cloud = rule.onNodeWithText("В Nextcloud").fetchSemanticsNode().boundsInRoot
        // The popup has its own window and uses the device locale.
        for ((label, option) in listOf(
            "Размер ↓" to R.string.free_space_sort_oldest,
            "Старые" to R.string.free_space_sort_newest,
            "Новые" to R.string.free_space_sort_size,
        )) {
            val button = rule.onNodeWithText(label).assertIsDisplayed()
            val bounds = button.fetchSemanticsNode().boundsInRoot
            assertTrue(cloud.right <= bounds.left && cloud.bottom > bounds.top)
            val layouts = mutableListOf<TextLayoutResult>()
            rule
                .onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(label, 1, layout.lineCount)
            assertEquals(label, label.length, layout.getLineEnd(0))
            assertTrue(label, layout.getLineLeft(0) >= 0f)
            assertTrue(label, layout.getLineRight(0) <= layout.size.width)
            button.performClick()
            rule.onNodeWithText(string(option)).performClick()
        }
        rule.onNodeWithText("Размер ↓").performClick()
        rule.onNodeWithText(string(R.string.free_space_sort_size)).assertIsSelected()
    }
}
