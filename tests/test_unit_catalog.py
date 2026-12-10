"""Guards the bundled unit catalog against untranslated or dangling unit names.

The unit names in assets/tools/units.json are @string/ references so the converter can show a
localized label. A typo in a reference would silently fall back to the raw "@string/..." text (or
to English), so the whole catalog is checked against the string resources on every build.
"""
import json
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
UNITS = ROOT / 'assets' / 'tools' / 'units.json'
STRINGS = {
    'default': ROOT / 'res' / 'values' / 'strings.xml',
    'zh-rCN': ROOT / 'res' / 'values-zh-rCN' / 'strings.xml',
    'zh-rHK': ROOT / 'res' / 'values-zh-rHK' / 'strings.xml',
    'zh-rTW': ROOT / 'res' / 'values-zh-rTW' / 'strings.xml',
}
CJK = re.compile(r'[一-鿿]')


def string_keys(path):
    return {node.get('name') for node in ET.parse(path).getroot().iter('string')}


def catalog():
    return json.loads(UNITS.read_text(encoding='utf-8'))['categories']


def unit_rows():
    for category in catalog():
        for unit in category['units']:
            yield category['id'], unit


class UnitCatalogTest(unittest.TestCase):
    def test_every_unit_name_is_a_string_reference(self):
        for category_id, unit in unit_rows():
            with self.subTest(unit=category_id + '/' + unit['id']):
                self.assertTrue(unit['name'].startswith('@string/'),
                                '%s is a hardcoded name; reference a string resource instead'
                                % unit['name'])

    def test_every_reference_resolves_in_every_locale(self):
        keys = {name: string_keys(path) for name, path in STRINGS.items()}
        for category_id, unit in unit_rows():
            key = unit['name'][len('@string/'):]
            for locale, available in keys.items():
                with self.subTest(unit=category_id + '/' + unit['id'], locale=locale):
                    self.assertIn(key, available,
                                  '%s is missing from res/values%s/strings.xml'
                                  % (key, '' if locale == 'default' else '-' + locale))

    def test_chinese_locales_are_actually_chinese(self):
        for locale in ('zh-rCN', 'zh-rHK', 'zh-rTW'):
            root = ET.parse(STRINGS[locale]).getroot()
            values = {node.get('name'): (node.text or '')
                      for node in root.iter('string') if node.get('name', '').startswith('unit_')}
            self.assertTrue(values, locale + ' has no unit names')
            for key, text in values.items():
                with self.subTest(locale=locale, unit=key):
                    self.assertRegex(text, CJK, '%s in %s is not translated' % (key, locale))

    def test_default_names_keep_the_symbol_alone_fallback(self):
        """The untranslated fallback is the bare symbol/abbreviation, never a sentence."""
        root = ET.parse(STRINGS['default']).getroot()
        values = {node.get('name'): (node.text or '')
                  for node in root.iter('string') if node.get('name', '').startswith('unit_')}
        for key, text in values.items():
            with self.subTest(unit=key):
                self.assertTrue(text)
                self.assertNotRegex(text, r'[一-鿿]')


if __name__ == '__main__':
    unittest.main()
