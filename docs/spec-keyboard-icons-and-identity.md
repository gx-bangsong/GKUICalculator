<!--
SPDX-FileCopyrightText: 2026 The GKUICalculator Project
SPDX-License-Identifier: Apache-2.0
-->

# Keypad symbol size, converter segments, and dual package identity

## Problem Statement

From the user's perspective:

- The symbols on the keypad (digits, operators and the scientific functions) are too small at a
  normal window size, while in split-screen or landscape compact layouts they can become too large
  for the space available.
- Opening the date, unit, or currency tool leaves the scientific keypad expanded, stealing display
  room from the tool that was just opened.
- The mode strip still writes `123`, `fx` and a Unicode `⇄` as text. The `⇄` is an ASCII/Unicode
  arrow rather than a real icon, it is smaller than the tool icons next to it, and one segment
  toggles between two different converters, so currency is not distinguishable from units at a
  glance.
- The swap affordance inside the converters points left-right, although the source and target rows
  are stacked vertically.
- There is only one install identity, so a user cannot keep the ROM package and also install a
  standalone build.

## Solution

From the user's perspective:

- Keypad symbols are larger in normal use, but a compact layout keeps them within the space
  available: the label is still clamped by the key's height and by a hard maximum, and compact
  layouts use their own smaller fixed sizes.
- Opening date, unit, or currency hides the scientific keypad and gives the tool the larger display
  area. Returning to the calculator restores the user's previous `fx` state.
- The mode strip leads with four icon segments: `123` and `fx` as Material icons, then a dedicated
  Units segment and a dedicated Currency segment. Each converter is one tap away, and the two are
  visually distinct. The swap glyph used by the Units segment and by both converters is vertical.
- The project builds two install identities from one source tree, selected with
  `-Pdistribution=legacy|standalone`.

## User Stories

1. As a user, I want keypad symbols to be large enough to read at a glance, so that I do not
   misread `ln` and `log` or the operator keys.
2. As a user, I want the same keypad to stay usable in a split-screen or landscape window, so that
   labels never overflow their keys.
3. As a user, I want the date tool to open with the whole display available, so that I can read the
   interval result without the scientific keys squeezing it.
4. As a user, I want the unit converter to open with the whole display available, so that the
   category pills and both rows fit.
5. As a user, I want the currency converter to open with the whole display available, so that the
   rates status and both rows fit.
6. As a user, I want my scientific keypad preference restored when I return to the calculator, so
   that opening a tool does not silently reset it.
7. As a user, I want the `123` and `fx` segments to be icons like the tool segments, so that the
   mode strip reads as one consistent control.
8. As a user, I want a segment that is clearly the unit converter, so that I do not have to remember
   that one segment toggles between two tools.
9. As a user, I want a segment that is clearly the currency converter, so that I can reach it in one
   tap.
10. As a user, I want the swap affordance to point up-down, so that it matches the stacked rows it
    exchanges.
11. As a user, I want to install a standalone build next to the ROM build, so that I can try a
    release without losing the system calculator or its data.
12. As a user, I want the standalone build to keep its own data, so that the two installs do not
    interfere.
13. As a ROM integrator, I want the AOSP build to keep the `com.android.calculator2` identity, so
    that the build and its overrides keep working.
14. As a maintainer, I want the install identity chosen explicitly at build time, so that a typo
    fails the build instead of silently producing an unexpected package.
15. As a maintainer, I want every published APK's identity checked, so that a release is never
    published under an unexpected package name.

## Implementation Decisions

- The keypad label scale is raised for normal windows (digits/operators and scientific functions
  each get a larger width scale). The existing clamp by key height and the hard maximum stay in
  force, so a label can never exceed the key.
- Compact keypad layouts use their own, smaller fixed label sizes instead of the normal scales;
  the compact converter keypad reads the same sizes rather than hard-coding a number.
- The date and unit tools report that they want the expanded display; currency already does. The
  scientific pad is hidden while any of them is active, and the persisted `fx` preference is
  untouched, so returning to the calculator restores it.
- The mode strip's core segments become four icon segments. `123` and `fx` use Material Symbols
  glyphs; Units uses the vertical swap glyph; Currency uses a Material currency-exchange glyph.
  The converter segments replace the single toggle segment.
- The vertical swap glyph replaces the horizontal one everywhere the swap affordance appears: the
  unit and currency controls, the relationship tool's reverse key, and the Units segment.
- The install identity is a closed Gradle property (`legacy` default, `standalone` optional). The
  source namespace stays `com.android.calculator2`; the debug build type keeps its `.dev` suffix.
  Non-legacy builds are renamed after packaging so they cannot overwrite the legacy APK.
- The AOSP `Android.bp` and the `generateBp` output are unchanged (legacy identity only).
- CI builds and identity-checks both distributions in one run: the legacy APK is kept aside
  before the standalone build overwrites the shared output path, and each APK is checked against
  its own expected applicationId, version and signer.

## Testing Decisions

- A good test checks external behaviour: which segment is selected, which tool is active, whether
  the scientific pad is shown, and whether a key label fits its key. It does not assert a private
  scale constant.
- Keypad label tests assert the readable-label floor in compact layouts and that a label never
  exceeds its key bounds; the floor follows the new compact sizes.
- Mode-strip tests address the four core segments and the tool segments by id, and assert that the
  converter segments open the matching tool.
- Window/split-screen tests assert that opening date, unit or currency hides the scientific pad and
  that returning to the calculator restores the persisted preference.
- Build tests (shell/Python) assert that `-Pdistribution` rejects unknown values, that the legacy
  build keeps `com.android.calculator2(.dev)`, and that the standalone build produces
  `io.github.gxbangsong.gkuicalculator(.dev)` and a differently named APK.
- Prior art: the instrumented `CalculatorToolUiTest` and `WindowConfigurationTest` for UI behaviour;
  `tests/test_release_notes.py` for script-level build checks.

## Out of Scope

- Renaming the source namespace, packages, or class names.
- Changing the calculator engine (`Evaluator`, `CalculatorExpr`, `BoundedRational`, `UnifiedReal`).
- Adding new tools or new converter categories.
- Changing the keypad's row/column geometry, key shape, or palette.
- Migrating data between the two install identities.
- Adding a user-facing setting that switches the install identity at runtime.

## Further Notes

- The two install identities are separate apps: settings, history and custom units are not shared
  between them.
- The standalone identity is a Gradle-only build; AOSP/Soong keeps the legacy identity.
- The mode strip now has four core segments plus one icon per non-converter tool, so on very narrow
  windows the strip still scrolls to keep the active segment visible.
