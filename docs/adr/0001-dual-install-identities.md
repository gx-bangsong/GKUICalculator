<!--
SPDX-FileCopyrightText: 2026 The GKUICalculator Project
SPDX-License-Identifier: Apache-2.0
-->

# Ship two install identities from one source tree

The app needs a second install identity alongside the LineageOS package name, so a user can install
a standalone build next to the ROM package without uninstalling either. We select the identity at
build time with `-Pdistribution=legacy|standalone` (`legacy` is the default): `legacy` keeps
`com.android.calculator2` (debug `.dev`) and `standalone` uses
`io.github.gxbangsong.gkuicalculator` (debug `.dev`). The source namespace, class names, resources
and signing key stay the same; only the installed applicationId and the non-legacy APK file name
change. AOSP/Soong builds keep the legacy identity, and CI verifies the identity of every APK it
publishes.

## Considered Options

- Rename the package outright. Rejected: it breaks the in-place upgrade path from existing releases
  and the AOSP build's `overrides: ["Calculator"]` contract.
- Product flavors. Rejected: flavors multiply variant tasks and would force the debug `.dev` suffix
  to be re-expressed per flavor; a single closed Gradle property keeps the choice explicit and
  fails fast on a typo.
