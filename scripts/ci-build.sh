#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The GKUICalculator Project
# SPDX-License-Identifier: Apache-2.0

# Builds the legacy and standalone release APKs, checks their install identities, and writes the
# release files to dist/. The two package names must match distributionIds in build.gradle.kts.

set -Eeuo pipefail

readonly APP_NAME="ExactCalculator"
# Install identities. Must match distributionIds in build.gradle.kts.
readonly LEGACY_APPLICATION_ID="com.android.calculator2"
readonly STANDALONE_APPLICATION_ID="io.github.gxbangsong.gkuicalculator"
readonly SIGNER_FILE="release-signer.sha256"
# The standalone build reuses the shared output path and renames it, so the legacy APK is copied
# aside before the second build.
readonly LEGACY_APK_IN="build/outputs/apk/release/ExactCalculator-release.apk"
readonly LEGACY_APK_KEEP="build/exactcalculator-legacy-release.apk"
readonly STANDALONE_APK_IN="build/outputs/apk/release/ExactCalculator-standalone-release.apk"

fail() {
    printf 'ERROR: %s\n' "$*" >&2
    exit 1
}

require_command() {
    command -v "$1" >/dev/null 2>&1 || fail "Required command not found: $1"
}

normalize_fingerprint() {
    tr -d '[:space:]:' | tr '[:upper:]' '[:lower:]'
}

for variable in KEYSTORE_BASE64 KEYSTORE_PASS KEY_ALIAS KEY_PASS; do
    [[ -n "${!variable:-}" ]] || fail "Required secret is empty: $variable"
done

for command in aapt apksigner base64 find gh git jq sha256sum; do
    require_command "$command"
done

[[ -x ./gradlew ]] || fail "Run this script from the repository root"

repository_slug="${GITHUB_REPOSITORY:-}"
if [[ -z "$repository_slug" ]]; then
    remote_url="$(git config --get remote.origin.url || true)"
    remote_url="${remote_url%.git}"
    repository_slug="$(
        printf '%s' "$remote_url" |
            sed -E 's#^https://github\.com/##; s#^ssh://git@github\.com/##; s#^git@github\.com:##'
    )"
fi
[[ "$repository_slug" =~ ^[^/]+/[^/]+$ ]] ||
    fail "Cannot determine GitHub owner/repository for the source link"

commit_hash="$(git rev-parse HEAD)" || fail "Cannot determine the source commit"
server_url="${GITHUB_SERVER_URL:-https://github.com}"
source_url="${server_url}/${repository_slug}/tree/${commit_hash}"

temporary_dir="$(mktemp -d)"
cleanup() {
    rm -rf "$temporary_dir"
}
trap cleanup EXIT

keystore_path="${temporary_dir}/release.keystore"
if ! printf '%s' "$KEYSTORE_BASE64" | base64 --decode >"$keystore_path"; then
    fail "KEYSTORE_BASE64 is not valid base64"
fi
[[ -s "$keystore_path" ]] || fail "Decoded keystore is empty"
chmod 600 "$keystore_path"
export KEYSTORE_FILE="$keystore_path"
export CI=true

# --- Build both install identities -------------------------------------------------------
./gradlew --no-daemon assembleRelease
[[ -f "$LEGACY_APK_IN" ]] ||
    fail "Legacy release APK not found at $LEGACY_APK_IN after its build"
mkdir -p "$(dirname "$LEGACY_APK_KEEP")"
cp -f "$LEGACY_APK_IN" "$LEGACY_APK_KEEP"

./gradlew --no-daemon -Pdistribution=standalone assembleRelease
[[ -f "$STANDALONE_APK_IN" ]] ||
    fail "Standalone release APK not found at $STANDALONE_APK_IN after its build"

# --- Verify one APK: identity, debuggable flag, version, signer ---------------------------
# Prints four lines: applicationId, versionCode, versionName, signer SHA-256.
inspect_apk() {
    local apk="$1" expected_id="$2"
    local badging package_line application_id version_code version_name signer_output signer_sha256
    badging="$(aapt dump badging "$apk")" || fail "aapt could not inspect $apk"
    package_line="$(printf '%s\n' "$badging" | grep -m1 '^package:')"
    application_id="$(printf '%s\n' "$package_line" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")"
    version_code="$(printf '%s\n' "$package_line" | sed -n "s/.* versionCode='\([^']*\)'.*/\1/p")"
    version_name="$(printf '%s\n' "$package_line" | sed -n "s/.* versionName='\([^']*\)'.*/\1/p")"

    [[ "$application_id" == "$expected_id" ]] ||
        fail "Unexpected applicationId in $apk: $application_id (expected $expected_id)"
    [[ ! "$application_id" =~ (^|\.)(dev|debug)($|\.) ]] ||
        fail "Development applicationId found in release APK: $application_id"
    if printf '%s\n' "$badging" | grep -q '^application-debuggable'; then
        fail "Release APK is debuggable: $apk"
    fi
    [[ "$version_code" =~ ^[1-9][0-9]*$ ]] || fail "Invalid versionCode in APK: $version_code"
    [[ -n "$version_name" ]] || fail "APK has no versionName"
    [[ "$version_name" =~ ^[0-9A-Za-z][0-9A-Za-z._-]*$ ]] ||
        fail "versionName is unsafe for an artifact filename: $version_name"

    if ! signer_output="$(apksigner verify --verbose --print-certs "$apk" 2>&1)"; then
        printf '%s\n' "$signer_output" >&2
        fail "APK signature verification failed: $apk"
    fi
    signer_sha256="$(
        printf '%s\n' "$signer_output" |
            sed -n 's/^Signer #1 certificate SHA-256 digest: //p' |
            head -n 1 |
            normalize_fingerprint
    )"
    [[ "$signer_sha256" =~ ^[0-9a-f]{64}$ ]] ||
        fail "Could not read the signing certificate SHA-256 fingerprint for $apk"

    if [[ ! -f "$SIGNER_FILE" ]]; then
        printf 'Detected signer SHA-256: %s\n' "$signer_sha256" >&2
        fail "$SIGNER_FILE is missing; verify the fingerprint, add it, and rerun"
    fi
    expected_signer="$(
        grep -Ev '^[[:space:]]*(#|$)' "$SIGNER_FILE" |
            head -n 1 |
            normalize_fingerprint || true
    )"
    [[ "$expected_signer" =~ ^[0-9a-f]{64}$ ]] ||
        fail "$SIGNER_FILE must contain one SHA-256 fingerprint"
    [[ "$signer_sha256" == "$expected_signer" ]] ||
        fail "Signing certificate mismatch (actual $signer_sha256, expected $expected_signer)"

    printf '%s\n%s\n%s\n%s\n' "$application_id" "$version_code" "$version_name" "$signer_sha256"
}

mapfile -t legacy_info < <(inspect_apk "$LEGACY_APK_KEEP" "$LEGACY_APPLICATION_ID")
[[ ${#legacy_info[@]} -eq 4 ]] || fail "Could not inspect the legacy APK"
legacy_application_id="${legacy_info[0]}"
legacy_version_code="${legacy_info[1]}"
legacy_version_name="${legacy_info[2]}"
legacy_signer="${legacy_info[3]}"

mapfile -t standalone_info < <(inspect_apk "$STANDALONE_APK_IN" "$STANDALONE_APPLICATION_ID")
[[ ${#standalone_info[@]} -eq 4 ]] || fail "Could not inspect the standalone APK"
standalone_application_id="${standalone_info[0]}"
standalone_version_code="${standalone_info[1]}"
standalone_version_name="${standalone_info[2]}"
standalone_signer="${standalone_info[3]}"
[[ "$legacy_signer" == "$standalone_signer" ]] ||
    fail "Legacy and standalone signers differ ($legacy_signer vs $standalone_signer)"

application_id="$legacy_application_id"
version_code="$legacy_version_code"
version_name="$legacy_version_name"
signer_sha256="$legacy_signer"
[[ "$standalone_version_code" == "$version_code" && "$standalone_version_name" == "$version_name" ]] ||
    fail "Legacy and standalone versions differ ($version_code/$version_name vs $standalone_version_code/$standalone_version_name)"

# --- Previous release version check ------------------------------------------------------
previous_release_json=""
previous_release_error="${temporary_dir}/previous-release-error.txt"
if ! previous_release_json="$(
    gh release view --repo "$repository_slug" --json tagName,assets 2>"$previous_release_error"
)"; then
    if grep -Eqi 'no releases found|release not found|HTTP 404|Not Found' \
        "$previous_release_error"; then
        printf 'No previous GitHub Release; skipping the versionCode comparison.\n'
    else
        cat "$previous_release_error" >&2
        fail "Could not query the previous GitHub Release"
    fi
fi

previous_info_name=""
if [[ -n "$previous_release_json" ]]; then
    for candidate in build-info.json build-info-legacy.json; do
        if [[ "$(printf '%s' "$previous_release_json" | jq -r \
            "[.assets[].name] | index(\"$candidate\") != null")" == "true" ]]; then
            previous_info_name="$candidate"
            break
        fi
    done
fi

if [[ -n "$previous_info_name" ]]; then
    previous_tag="$(printf '%s' "$previous_release_json" | jq -r '.tagName')"
    previous_dir="${temporary_dir}/previous"
    mkdir -p "$previous_dir"
    gh release download "$previous_tag" --repo "$repository_slug" \
        --pattern "$previous_info_name" --dir "$previous_dir" --clobber
    previous_version_code="$(jq -er '.versionCode | numbers' \
        "${previous_dir}/${previous_info_name}")" ||
        fail "Previous build info has no numeric versionCode"
    [[ "$previous_version_code" =~ ^[0-9]+$ ]] ||
        fail "Previous versionCode is invalid: $previous_version_code"
    (( version_code > previous_version_code )) ||
        fail "versionCode $version_code must exceed previous release $previous_version_code"
elif [[ -n "$previous_release_json" ]]; then
    printf 'Previous release has no build info; skipping first-run version comparison.\n'
fi

# --- Release artifacts -------------------------------------------------------------------
rm -rf dist
mkdir -p dist

write_build_info() {
    local output="$1" apk_name="$2" apk_sha="$3" app_id="$4"
    jq -n \
        --arg applicationId "$app_id" \
        --argjson versionCode "$version_code" \
        --arg versionName "$version_name" \
        --arg signer_sha256 "$signer_sha256" \
        --arg apk_sha256 "$apk_sha" \
        --arg apk "$apk_name" \
        --arg commit "$commit_hash" \
        --arg source "$source_url" \
        '{
            applicationId: $applicationId,
            application_id: $applicationId,
            versionCode: $versionCode,
            version_code: $versionCode,
            versionName: $versionName,
            version_name: $versionName,
            signer_sha256: $signer_sha256,
            apk_sha256: $apk_sha256,
            apk: $apk,
            commit: $commit,
            source_url: $source
        }' >"$output"
}

legacy_artifact_name="${APP_NAME}-${version_name}.apk"
cp "$LEGACY_APK_KEEP" "dist/${legacy_artifact_name}"
legacy_apk_sha256="$(sha256sum "dist/${legacy_artifact_name}" | awk '{print $1}')"
printf '%s  %s\n' "$legacy_apk_sha256" "$legacy_artifact_name" >"dist/${legacy_artifact_name}.sha256"
write_build_info dist/build-info.json "$legacy_artifact_name" "$legacy_apk_sha256" "$legacy_application_id"

standalone_artifact_name="${APP_NAME}-standalone-${version_name}.apk"
cp "$STANDALONE_APK_IN" "dist/${standalone_artifact_name}"
standalone_apk_sha256="$(sha256sum "dist/${standalone_artifact_name}" | awk '{print $1}')"
printf '%s  %s\n' "$standalone_apk_sha256" "$standalone_artifact_name" \
    >"dist/${standalone_artifact_name}.sha256"
write_build_info dist/build-info-standalone.json "$standalone_artifact_name" \
    "$standalone_apk_sha256" "$standalone_application_id"

tag="v${version_name}"
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
    {
        printf 'tag=%s\n' "$tag"
        printf 'application_id=%s\n' "$application_id"
        printf 'application_id_standalone=%s\n' "$standalone_application_id"
        printf 'version_code=%s\n' "$version_code"
        printf 'version_name=%s\n' "$version_name"
        printf 'signer_sha256=%s\n' "$signer_sha256"
        printf 'apk_sha256=%s\n' "$legacy_apk_sha256"
        printf 'apk_sha256_standalone=%s\n' "$standalone_apk_sha256"
        printf 'commit=%s\n' "$commit_hash"
        printf 'source_url=%s\n' "$source_url"
    } >>"${GITHUB_OUTPUT}"
fi

printf 'Release artifact: dist/%s\n' "$legacy_artifact_name"
printf 'Standalone artifact: dist/%s\n' "$standalone_artifact_name"
printf 'Release tag: %s\n' "$tag"
printf 'Signer SHA-256: %s\n' "$signer_sha256"
