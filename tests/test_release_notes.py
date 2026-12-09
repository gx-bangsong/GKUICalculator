import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('notes', 'scripts/render-release-notes.py')
notes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(notes)
SHA = 'a' * 40
BASE = 'b' * 40


class NotesTest(unittest.TestCase):
    def setUp(self):
        self.config = {'previous_tag': 'v-test', 'release_branch': 'lineage-23.2',
                       'summary': 'releases/next.md'}

    @patch.object(notes.subprocess, 'run')
    @patch.object(notes, 'git', side_effect=[SHA, BASE])
    def test_summary_first_metadata_and_pr_folded(self, git, run):
        text = notes.render(self.config, SHA, appendix='PR-EXAMPLE')
        self.assertTrue(text.startswith(Path(self.config['summary']).read_text().strip() + '\n\n<details>'))
        self.assertLess(text.index('<details>'), text.index('PR-EXAMPLE'))
        self.assertLess(text.index('<details>'), text.index('实际构建/核对 SHA'))
        self.assertIn('v-test...' + SHA, text)
        self.assertIn('尚未提供该 SHA 的测试记录', text)
        self.assertTrue(text.endswith('</details>\n'))
        run.assert_called_once_with(['git', 'merge-base', '--is-ancestor', BASE, SHA], check=True)

    @patch.object(notes.subprocess, 'run')
    @patch.object(notes, 'git', side_effect=[SHA, BASE])
    def test_standalone_metadata_is_included(self, git, run):
        build = {'commit': SHA, 'applicationId': 'com.android.calculator2',
                 'versionCode': 7, 'versionName': 'v-test', 'signer_sha256': 'c' * 64,
                 'apk_sha256': 'd' * 64, 'source_url': 'https://example.test/src'}
        standalone = dict(build, applicationId='io.github.gxbangsong.gkuicalculator')
        text = notes.render(self.config, SHA, build=build, build_standalone=standalone)
        self.assertIn('- standalone applicationId：`io.github.gxbangsong.gkuicalculator`', text)
        self.assertIn('- standalone apk_sha256：`' + 'd' * 64 + '`', text)

    @patch.object(notes.subprocess, 'run')
    @patch.object(notes, 'git', side_effect=[SHA, BASE])
    def test_reject_standalone_build_sha_mismatch(self, git, run):
        with self.assertRaisesRegex(ValueError, 'build-info-standalone.json commit differs'):
            notes.render(self.config, SHA,
                         build={'commit': SHA}, build_standalone={'commit': BASE})

    def test_reject_short_sha(self):
        with self.assertRaises(ValueError):
            notes.render(self.config, 'abc123')

    @patch.object(notes.subprocess, 'run')
    @patch.object(notes, 'git', side_effect=[SHA, BASE])
    def test_reject_other_build_sha(self, git, run):
        with self.assertRaisesRegex(ValueError, 'differs'):
            notes.render(self.config, SHA, build={'commit': BASE})

    @patch.object(notes.subprocess, 'run')
    @patch.object(notes, 'git', side_effect=[BASE, BASE])
    def test_reject_no_changes(self, git, run):
        with self.assertRaisesRegex(ValueError, 'No changes'):
            notes.render(self.config, BASE)

    def test_workflow_is_public_and_sha_bound(self):
        text = Path('.github/workflows/release.yml').read_text()
        self.assertIn('--target "$BUILD_SHA"', text)
        self.assertNotIn('--draft', text)
        self.assertNotIn('draft: true', text)
        self.assertNotIn('environment:', text)
        self.assertIn('previous_tag_name="$PREVIOUS_TAG"', text)
        self.assertNotIn('--generate-notes', text)
        self.assertIn('refs/tags/$RELEASE_TAG', text)
        self.assertNotIn('please uninstall', text)
        # The release publishes every artifact the build script produced, including the
        # standalone identity, not only the legacy APK.
        self.assertIn('gh release create "$RELEASE_TAG" dist/*', text)

    def test_workflow_passes_both_build_infos(self):
        text = Path('.github/workflows/release.yml').read_text()
        self.assertIn('--build-info dist/build-info.json', text)
        self.assertIn('--build-info-standalone dist/build-info-standalone.json', text)


class DistributionIdentityTest(unittest.TestCase):
    """Static checks for the two install identities (see docs/adr/0001-dual-install-identities.md)."""

    LEGACY = 'com.android.calculator2'
    STANDALONE = 'io.github.gxbangsong.gkuicalculator'

    def setUp(self):
        self.gradle = Path('build.gradle.kts').read_text()
        self.ci = Path('scripts/ci-build.sh').read_text()

    def test_distribution_ids_are_closed_distinct_and_source_neutral(self):
        self.assertIn('"legacy" to "%s"' % self.LEGACY, self.gradle)
        self.assertIn('"standalone" to "%s"' % self.STANDALONE, self.gradle)
        self.assertIn('require(distributionName in distributionIds)', self.gradle)
        self.assertIn('namespace = "com.android.calculator2"', self.gradle)
        self.assertIn('applicationId = releaseApplicationId', self.gradle)
        # The source namespace and resources stay unchanged; only the install identity moves.
        self.assertIn('applicationIdSuffix = null', self.gradle)
        self.assertIn('applicationIdSuffix = ".dev"', self.gradle)

    def test_ci_builds_and_checks_both_identities(self):
        self.assertIn('readonly LEGACY_APPLICATION_ID="%s"' % self.LEGACY, self.ci)
        self.assertIn('readonly STANDALONE_APPLICATION_ID="%s"' % self.STANDALONE, self.ci)
        # The standalone build would overwrite the legacy APK, so it is copied aside first.
        self.assertLess(self.ci.index('cp -f "$LEGACY_APK_IN"'), self.ci.index('-Pdistribution=standalone'))
        self.assertIn('-Pdistribution=standalone assembleRelease', self.ci)
        # Release identities must never carry a development suffix.
        self.assertIn('fail "Development applicationId found in release APK', self.ci)
        # Both APKs are published with their own build info.
        self.assertIn('dist/build-info.json', self.ci)
        self.assertIn('dist/build-info-standalone.json', self.ci)

    def test_standalone_apk_is_renamed_so_it_cannot_replace_the_legacy_apk(self):
        self.assertIn('if (distributionName != "legacy") afterEvaluate', self.gradle)
        self.assertIn('"ExactCalculator-" + distributionName + "-" + type + ".apk"', self.gradle)

    def test_ci_build_script_is_valid_bash(self):
        import subprocess
        subprocess.run(['bash', '-n', 'scripts/ci-build.sh'], check=True)

    def test_adr_documents_the_two_identities(self):
        text = Path('docs/adr/0001-dual-install-identities.md').read_text()
        self.assertIn(self.LEGACY, text)
        self.assertIn(self.STANDALONE, text)
        self.assertIn('-Pdistribution=legacy|standalone', text)
