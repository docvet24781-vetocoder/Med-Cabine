# Med-Cabine Android design system

## Purpose

The Android client uses one shared visual foundation so screens remain coherent and
light/dark theme changes do not require editing business logic, persistence, or navigation.

## Brand and semantic colors

- Brand identity: emerald green, deep green, mint, and neutral ink/surface colors.
- The light and dark Material 3 schemes are defined only in
  `android-app/app/src/main/java/com/medcabine/app/ui/theme/Color.kt` and
  `Theme.kt`.
- Screen code should read semantic roles from `MaterialTheme.colorScheme`
  (for example `primary`, `tertiary`, `error`, and `outlineVariant`).
- Do not add one-off hex values or fixed light-only colors to screens. Use a
  semantic Material color role so the UI adapts to dark mode.

## Layout, shape, and control tokens

- `MedCabineSpacing`: shared spacing scale.
- `MedCabineCornerRadius`: shared corner-radius scale.
- `MedCabineControlSize`: touch target, input, icon, and chart dimensions.
- `MedCabineShapes`: Material 3 shape mapping.

New reusable UI should use these tokens rather than introducing another local scale.
The minimum touch target token is 48 dp; interactive controls must retain a usable
touch area even when their visible icon or label is smaller.

## Typography

`MedCabineTypography` is the single Material 3 typography definition. It uses the
platform default font family to retain Android's locale-aware font fallback and
sets explicit size, line-height, and weight roles. Screens should prefer
`MaterialTheme.typography` instead of constructing local text styles.

## RTL and localization

Use logical layout direction and start/end-aware APIs. Avoid hard-coded left/right
alignment for content. Compose's layout direction should be allowed to mirror
navigation and directional arrangements for Arabic. User-facing strings should
eventually be moved to Android string resources before localization is declared complete.

## Verification

`MedCabineThemeTest` verifies light and dark semantic colors, typography, and
the shared spacing/shape/control token contract. The dashboard chart baseline uses
`outlineVariant`, so it remains legible and theme-aware in both schemes.

This foundation does not by itself certify every screen's accessibility contrast,
touch-target sizing, Arabic translation, or RTL acceptance. Those require a
separate screen-by-screen UI acceptance pass on API 26 and a current Android API.
