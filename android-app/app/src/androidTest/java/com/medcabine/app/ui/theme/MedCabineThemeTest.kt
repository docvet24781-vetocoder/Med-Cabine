package com.medcabine.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MedCabineThemeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun lightThemeUsesCentralBrandPaletteAndTypography() {
        var primary = androidx.compose.ui.graphics.Color.Unspecified
        var outlineVariant = androidx.compose.ui.graphics.Color.Unspecified
        var bodyLargeSize = 0.sp

        composeRule.setContent {
            MedCabineTheme(darkTheme = false) {
                primary = MaterialTheme.colorScheme.primary
                outlineVariant = MaterialTheme.colorScheme.outlineVariant
                bodyLargeSize = MaterialTheme.typography.bodyLarge.fontSize
                ThemeProbe()
            }
        }

        composeRule.onNodeWithTag("design-system-probe").fetchSemanticsNode()
        assertEquals(Emerald, primary)
        assertEquals(AppOutline, outlineVariant)
        assertEquals(16.sp, bodyLargeSize)
    }

    @Test
    fun darkThemeUsesCentralDarkPaletteAndSharedTypography() {
        var primary = androidx.compose.ui.graphics.Color.Unspecified
        var background = androidx.compose.ui.graphics.Color.Unspecified
        var outlineVariant = androidx.compose.ui.graphics.Color.Unspecified
        var titleSize = 0.sp

        composeRule.setContent {
            MedCabineTheme(darkTheme = true) {
                primary = MaterialTheme.colorScheme.primary
                background = MaterialTheme.colorScheme.background
                outlineVariant = MaterialTheme.colorScheme.outlineVariant
                titleSize = MaterialTheme.typography.titleLarge.fontSize
                ThemeProbe()
            }
        }

        composeRule.onNodeWithTag("design-system-probe").fetchSemanticsNode()
        assertEquals(androidx.compose.ui.graphics.Color(0xFF6AD6AE), primary)
        assertEquals(Night, background)
        assertEquals(NightOutline, outlineVariant)
        assertEquals(22.sp, titleSize)
    }

    @Test
    fun spacingShapeAndControlTokensRemainConsistent() {
        assertEquals(4.dp, MedCabineSpacing.xSmall)
        assertEquals(16.dp, MedCabineSpacing.large)
        assertEquals(12.dp, MedCabineCornerRadius.medium)
        assertEquals(48.dp, MedCabineControlSize.minimumTouchTarget)
        assertEquals(56.dp, MedCabineControlSize.inputHeight)
        assertEquals(150.dp, MedCabineControlSize.chartHeight)
    }

    @Composable
    private fun ThemeProbe() {
        Text("Design system ready", modifier = Modifier.testTag("design-system-probe"))
    }
}
