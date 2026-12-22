import test from 'node:test';
import assert from 'node:assert/strict';
import english from '../input-core/english.json' with { type: 'json' };
import { renderEnglishHeader } from '../input-core/prepare.mjs';

function parseArray(header, name) {
  const match = header.match(new RegExp(`inline constexpr std::string_view ${name}\\[\\] = \\{([^}]*)\\};`));
  assert.ok(match, `expected ${name} array in generated header`);
  return JSON.parse(`[${match[1]}]`);
}

test('renderEnglishHeader sorts lookup tables and preserves embeddedEnglishWords order', () => {
  const header = renderEnglishHeader(english);
  const lexSort = (a, b) => (a < b ? -1 : a > b ? 1 : 0);

  for (const name of ['englishWords', 'contextWords', 'adaptiveWords']) {
    const emitted = parseArray(header, name);
    assert.deepEqual(emitted, [...english[name]].sort(lexSort), `${name} should be lexicographically sorted`);
  }

  assert.deepEqual(
    parseArray(header, 'embeddedEnglishWords'),
    english.englishWords.filter(word => word.length >= 4),
    'embeddedEnglishWords should keep length >= 4 words in original english.json order'
  );

  assert.deepEqual(parseArray(header, 'englishPatterns'), english.englishPatterns);
  assert.deepEqual(parseArray(header, 'compoundSuffixes'), english.compoundSuffixes);
});
