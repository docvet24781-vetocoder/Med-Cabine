# Android UI accessibility and RTL audit

## Scope of this pass

This pass establishes an RTL-safe navigation baseline and records the remaining
screen-level acceptance work. It does not claim full Arabic localization or
certified accessibility compliance.

## Verified foundations

- The application manifest declares `android:supportsRtl="true"`.
- The shared theme exposes semantic Material 3 colors for light and dark modes.
- Shared spacing and control tokens include a 48 dp minimum touch-target baseline.
- The home screen uses logical `start` padding for its leading content.

## Changes in this pass

Fixed left-pointing Unicode arrows were removed from the back-navigation labels
in Catalogue, Operation Entry, Operation History, Purchase, and Product Detail.
A literal left arrow communicates the wrong direction in an RTL layout. The
navigation actions remain unchanged; the labels now rely on text and platform
layout direction.

## Required acceptance before declaring RTL/accessibility complete

1. Run the app with an Arabic system locale on API 26 and API 35.
2. Verify screen order, back navigation, date-picker dialogs, search fields,
   numeric inputs, and barcode scanning panels in RTL.
3. Verify long Arabic and French labels at the largest supported font scale.
4. Verify every icon-only action has an accessible label and every interactive
   target is at least 48 dp in both orientations.
5. Verify contrast for semantic text, error, disabled, selected, and chart states
   in light and dark themes.
6. Move remaining user-facing hard-coded French/Arabic strings into Android
   string resources before claiming complete localization.

## Known limitation

The current app still mixes hard-coded French and Arabic strings in several
screens. This pass intentionally does not perform a broad translation or
business-logic rewrite. Localization should be a separately reviewed change so
that text replacement cannot accidentally alter financial or persistence flows.
