<!--
SPDX-FileCopyrightText: 2026 The GKUICalculator Project
SPDX-License-Identifier: Apache-2.0
-->

# GKUICalculator

The calculator, its keypad, and the life-calculation tools that reuse the calculator display and
numeric pad. This glossary names the UI/domain concepts used by the specs and ADRs; it describes
what a concept **is**, not how the code implements it.

## Language

**Mode Strip**:
The persistent pill between the display and the keypad that holds the core segments followed by one
icon segment per **Tool**. It is the only tool switcher.
_Avoid_: toolbar, chip row, mode bar

**Core Segment**:
One of the leading segments of the **Mode Strip** that switches between the calculator's own
surfaces or opens a **Converter**: `123`, `fx`, Units, Currency.
_Avoid_: tab, button

**Converter Segment**:
A **Core Segment** that opens a **Converter** (Units or Currency). Each converter has its own
segment, so a converter is one tap away and never hidden behind a toggle.
_Avoid_: ⇄ segment, convert toggle

**Tool Segment**:
An icon-only segment of the **Mode Strip** that opens a non-conculator **Tool** (programmer, BMI,
income tax, mortgage, date, relatives).
_Avoid_: chip, tool button

**Tool**:
A pluggable life-calculation mode (unit conversion, currency conversion, mortgage, income tax, BMI,
date interval, programmer, relatives) that mounts its controls in the display and reuses the
numeric pad.
_Avoid_: feature, mode (when a Core Segment is meant)

**Converter**:
A **Tool** that exchanges one quantity for another: unit conversion or currency conversion.
_Avoid_: exchange, translation

**Swap Icon**:
The vertical two-arrow glyph that exchanges a converter's source and target. The same glyph is the
Units **Converter Segment**; it never points left-right.
_Avoid_: ⇄, ⇅, swap_horiz, exchange icon

**Expanded Display**:
The state in which the scientific pad is hidden so an input-heavy **Tool** owns more of the display.
Leaving the tool restores the user's scientific-pad preference.
_Avoid_: fullscreen, zoom

**Compact Keypad**:
The small-window rearrangement of the keypad that caps key label size and, if needed, moves the
display beside the keys.
_Avoid_: mini mode, shrunk layout

**Keypad Symbol**:
The label drawn on a key: a digit, an operator, or a scientific function.
_Avoid_: character, glyph (when a key label is meant)

**Distribution**:
The selected install identity of the app, chosen at build time with `-Pdistribution`. The source
namespace and class names never change; only the installed package name does.
_Avoid_: flavor, build variant, channel

**Legacy Distribution**:
The default **Distribution**, package `com.android.calculator2` (debug `com.android.calculator2.dev`).
It is the identity the AOSP/LineageOS build uses and the identity existing releases upgrade from.

**Standalone Distribution**:
The second **Distribution**, package `io.github.gxbangsong.gkuicalculator` (debug `.dev`). It is a
separate install that can coexist with the **Legacy Distribution**; its data is not shared.
_Avoid_: fork, mod, repack
