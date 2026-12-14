package com.medcabine.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Central visual tokens for the Android UI.
 *
 * Keep visual decisions here so a future theme refresh does not require
 * touching repositories, persistence, financial calculations, or navigation.
 */
object MedCabineSpacing {
    val xSmall = 4.dp
    val small = 8.dp
    val medium = 12.dp
    val large = 16.dp
    val xLarge = 20.dp
    val xxLarge = 24.dp
    val xxxLarge = 32.dp
}

object MedCabineCornerRadius {
    val small = 8.dp
    val medium = 12.dp
    val large = 16.dp
    val xLarge = 20.dp
    val xxLarge = 28.dp
}

/** Standard dimensions for reusable controls and visualizations. */
object MedCabineControlSize {
    val minimumTouchTarget = 48.dp
    val inputHeight = 56.dp
    val iconSmall = 16.dp
    val iconMedium = 24.dp
    val iconLarge = 32.dp
    val chartHeight = 150.dp
}

private val BaseTypography = Typography()
private val AppFontFamily = FontFamily.Default

val MedCabineTypography = BaseTypography.copy(
    headlineLarge = BaseTypography.headlineLarge.copy(
        fontFamily = AppFontFamily,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold
    ),
    headlineMedium = BaseTypography.headlineMedium.copy(
        fontFamily = AppFontFamily,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold
    ),
    headlineSmall = BaseTypography.headlineSmall.copy(
        fontFamily = AppFontFamily,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleLarge = BaseTypography.titleLarge.copy(
        fontFamily = AppFontFamily,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = BaseTypography.titleMedium.copy(
        fontFamily = AppFontFamily,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = BaseTypography.titleSmall.copy(
        fontFamily = AppFontFamily,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = BaseTypography.bodyLarge.copy(
        fontFamily = AppFontFamily,
        fontSize = 16.sp,
        lineHeight = 24.sp
    ),
    bodyMedium = BaseTypography.bodyMedium.copy(
        fontFamily = AppFontFamily,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = BaseTypography.bodySmall.copy(
        fontFamily = AppFontFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = BaseTypography.labelLarge.copy(
        fontFamily = AppFontFamily,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium
    ),
    labelMedium = BaseTypography.labelMedium.copy(
        fontFamily = AppFontFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = BaseTypography.labelSmall.copy(
        fontFamily = AppFontFamily,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    )
)

val MedCabineShapes = Shapes(
    extraSmall = RoundedCornerShape(MedCabineCornerRadius.small),
    small = RoundedCornerShape(MedCabineCornerRadius.medium),
    medium = RoundedCornerShape(MedCabineCornerRadius.large),
    large = RoundedCornerShape(MedCabineCornerRadius.xLarge),
    extraLarge = RoundedCornerShape(MedCabineCornerRadius.xxLarge)
)
