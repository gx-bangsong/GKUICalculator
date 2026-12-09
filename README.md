<!--
SPDX-FileCopyrightText: 2026 The GKUICalculator Project
SPDX-License-Identifier: Apache-2.0
-->

# GKUICalculator

> [!CAUTION]
> **Switching from a `dev`/`debug` version to a `release` version requires an uninstallation and
> fresh installation, which will result in data loss.** The packages have different application
> IDs and Android cannot treat them as an in-place upgrade.

GKUICalculator is based on LineageOS ExactCalculator and adds localized conversion and everyday
calculation tools. The AOSP/LineageOS build continues to use `Android.bp`; a standalone Gradle
build is also available.

## Features

- **Calculator core** — instant evaluation, scientific pad, optional exact-fraction auxiliary
  result, persistent history, leading-zero preference.
- **Everyday tools, one mode strip** — Units, Currency, Mortgage, Income tax, BMI, Date interval and
  Relatives (亲戚称呼) are icon segments in the same pill as `123` / `fx`, so every tool is one tap
  away and there is no overflow tool menu.
- **Icon-first mode strip** — the four core segments are Material glyphs (`123`, `function`,
  vertical `swap_vert`, `currency_exchange`); the unit and currency converters are visually
  distinct and the swap affordance matches the stacked rows it exchanges.
- **Readable keypad** — key labels scale with the key width and are clamped by the key height and a
  hard maximum, so they are legible in a normal window and never overflow in a split-screen or
  landscape window.
- **Room for input-heavy tools** — date, unit and currency open with the scientific pad hidden and
  the larger display area; returning to the calculator restores the previous `fx` state.

## Screenshots

Rendered from this repository's own layout resources (see
[`docs/ui-comparison/README.md`](docs/ui-comparison/README.md) for the measured comparison against
Google Calculator v10):

| Calculator | Scientific pad | Unit conversion | Currency |
|---|---|---|---|
| [![calculator](docs/ui-comparison/ours/o1-calculator.png)](docs/ui-comparison/ours/o1-calculator.png) | [![scientific](docs/ui-comparison/ours/o2-scientific.png)](docs/ui-comparison/ours/o2-scientific.png) | [![units](docs/ui-comparison/ours/o3-unit-conversion.png)](docs/ui-comparison/ours/o3-unit-conversion.png) | [![currency](docs/ui-comparison/ours/o7-currency.png)](docs/ui-comparison/ours/o7-currency.png) |

Real frames captured by the `Android UI on emulator` CI job (Pixel 2 profile, API 34). On API 34
the app uses the system Monet roles, so these frames differ in palette from the renders above:

| Emulator frame | State |
|---|---|
| [![emulator calculator](docs/ui-comparison/emulator/pixel2-api34-calculator.png)](docs/ui-comparison/emulator/pixel2-api34-calculator.png) | standard keypad, four icon core segments |
| [![compact keypad, before](docs/ui-comparison/emulator/pixel2-api34-unit-upper-keypad-before.jpg)](docs/ui-comparison/emulator/pixel2-api34-unit-upper-keypad-before.jpg) | 25 % split, legacy keypad allocation |
| [![compact keypad, after](docs/ui-comparison/emulator/pixel2-api34-unit-upper-keypad-after.jpg)](docs/ui-comparison/emulator/pixel2-api34-unit-upper-keypad-after.jpg) | same window, compact keypad with fixed labels |

The before/after pair is one APK in one window; only the keypad allocation changes, so the label
floor can be compared directly.

## Install identities

One source tree produces three installable package names. They can coexist on the same device and
keep separate data and preferences.

| Flavor | `applicationId` | How to build |
|---|---|---|
| Production / ROM | `com.android.calculator2` | `./gradlew assembleRelease` (legacy, default) |
| Development / debug | `com.android.calculator2.dev` | `./gradlew assembleDebug` |
| Standalone | `io.github.gxbangsong.gkuicalculator` | `./gradlew -Pdistribution=standalone assembleRelease` |

`-Pdistribution` is a closed set: `legacy` (default) or `standalone`. Any other value fails the
Gradle configuration instead of silently producing an unexpected package. Non-legacy APKs are
renamed after packaging (`ExactCalculator-standalone-<type>.apk`) so a second build can never
overwrite the legacy artifact. The source namespace, class names and resources are unchanged; only
the install identity differs. `scripts/ci-build.sh` builds and identity-checks both distributions
in one run, and the AOSP `Android.bp` keeps the legacy identity.

## Build and Release

### Package and signature behavior

The production Gradle variant has application ID `com.android.calculator2`. The development build
keeps the existing `com.android.calculator2.dev` ID and Android debug signing, so
`./gradlew assembleDebug` remains convenient and can coexist with a production installation. The
standalone distribution uses `io.github.gxbangsong.gkuicalculator` so it can be installed next to a
ROM copy of the calculator.

Every production release must use the same long-lived certificate. Releases signed by that fixed
certificate can upgrade one another without losing app data. Matching the LineageOS built-in
package name does **not** guarantee an upgrade over a ROM copy: Android also requires the ROM APK
and downloaded APK to have the same signing certificate.

### 1. Generate and protect the production keystore

Run this once on a trusted offline/admin machine. Choose strong, unique passwords and retain
multiple encrypted backups; losing this key prevents future in-place upgrades.

```bash
keytool -genkeypair -v \
  -keystore gkuicalculator-release.jks \
  -storetype PKCS12 \
  -alias gkuicalculator \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000
```

Never commit the keystore. `*.jks` and `*.keystore` are ignored by Git.

### 2. Configure GitHub Actions secrets

In **Repository settings → Secrets and variables → Actions**, add exactly these four repository
secrets:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | The complete keystore encoded as one base64 line |
| `KEYSTORE_PASS` | Keystore password |
| `KEY_ALIAS` | Key alias (for example, `gkuicalculator`) |
| `KEY_PASS` | Private-key password |

Create the base64 value on GNU/Linux with:

```bash
base64 -w 0 gkuicalculator-release.jks
```

On macOS or other systems without `-w`, use:

```bash
base64 < gkuicalculator-release.jks | tr -d '\n'
```

Follow [`docs/WORKFLOW.md`](docs/WORKFLOW.md) and manually copy its workflow into
`.github/workflows/release.yml`. The repository owner selected `lineage-23.2`, the current default
branch, as the release trigger because this repository does not currently have a `main` branch.

### 3. Pin the expected signing certificate

`release-signer.sha256` is a public certificate fingerprint—not a private key. It prevents a
changed/replaced Actions keystore from silently publishing an APK under an unexpected identity.
The file is intentionally not generated automatically.

On the first workflow run, `scripts/ci-build.sh` builds and verifies the APK, prints:

```text
Detected signer SHA-256: <64 lowercase hexadecimal characters>
```

and then fails because `release-signer.sha256` is absent. Independently verify the fingerprint
against the protected keystore, then add the exact 64-character value:

```bash
keytool -list -v \
  -keystore gkuicalculator-release.jks \
  -alias gkuicalculator

printf '%s\n' '<verified-sha256-without-colons>' > release-signer.sha256
git add release-signer.sha256
git commit -m 'build: pin production signing certificate'
```

The next run succeeds only when `apksigner verify --print-certs` reports the same fingerprint.
Changing production keys therefore requires an explicit reviewed change to this file and will
break in-place upgrades from releases signed by the old key.

### 4. Versioning

The Gradle build derives `versionCode` from:

```bash
git rev-list --count HEAD
```

The release workflow checks out full history (`fetch-depth: 0`). On the non-rebased release branch,
the commit count increases monotonically without writing version files or commits back to the
repository. If Git is unavailable in a local checkout, the fallback is `1`; CI fails instead of
using that fallback.

By default, `versionName` is `<UTC date yyyyMMdd>.<versionCode>`, for example
`20261028.1234`. Set the `VERSION_NAME` environment variable to override it for a deliberate
manual build. The build never edits tracked source files, preventing release-trigger loops.

### 5. Local builds

Development is unchanged:

```bash
./gradlew assembleDebug
```

A local release build with no signing variables emits a warning and creates an **unsigned** APK;
it never falls back to the debug certificate:

```bash
./gradlew assembleRelease
```

To produce a locally signed release, export all four Gradle signing inputs:

```bash
export KEYSTORE_FILE="$PWD/gkuicalculator-release.jks"
export KEYSTORE_PASS='...'
export KEY_ALIAS='gkuicalculator'
export KEY_PASS='...'
./gradlew assembleRelease
```

Add `-Pdistribution=standalone` to any of the commands above for the second install identity.

`scripts/ci-build.sh` is stricter than direct local Gradle use: it requires the four GitHub-style
secret values, validates package/debuggable/signature/version metadata for **both** distributions,
compares the prior release's `build-info.json`, and writes only ignored deliverables under `dist/`.

### Published files

A successful automated release contains:

- `ExactCalculator-<versionName>.apk`
- `ExactCalculator-<versionName>.apk.sha256`
- `ExactCalculator-standalone-<versionName>.apk`
- `ExactCalculator-standalone-<versionName>.apk.sha256`
- `build-info.json` and `build-info-standalone.json`

Each `build-info*.json` records `applicationId`, `versionCode`, `versionName`, signer and APK
SHA-256 hashes, the exact commit, and its source-code URL for GKUI-Pack and independent
verification.

## Documentation

- [`docs/spec-keyboard-icons-and-identity.md`](docs/spec-keyboard-icons-and-identity.md) — the
  spec behind the keypad symbols, converter segments and dual install identity.
- [`docs/ui-comparison/README.md`](docs/ui-comparison/README.md) — measured comparison against
  Google Calculator v10, with the reproducible render scripts.
- [`docs/tools_design.md`](docs/tools_design.md) — the tool framework (modes, host, bar).
- [`docs/WORKFLOW.md`](docs/WORKFLOW.md) — release workflow walkthrough.
- [`GLOSSARY.md`](GLOSSARY.md) and [`docs/adr/0001-dual-install-identities.md`](docs/adr/0001-dual-install-identities.md)
  — shared vocabulary and the decision record for the two install identities.
