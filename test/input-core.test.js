import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import english from '../input-core/english.json' with { type: 'json' };
import { renderEnglishHeader } from '../input-core/prepare.mjs';

function parseArray(header, name) {
  const match = header.match(new RegExp(`inline constexpr std::string_view ${name}\\[\\] = \\{([^}]*)\\};`));
  assert.ok(match, `expected ${name} array in generated header`);
  return JSON.parse(`[${match[1].replaceAll('"\n"', '')}]`);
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

test('standalone English suggestions keep priority and stay out of mixed pinyin', () => {
  const header = renderEnglishHeader();
  const words = parseArray(header, 'englishCompletions');
  assert.deepEqual(words, [...new Set([...english.englishWords, ...english.contextWords, ...english.standaloneWords])]);
  assert.ok(words.every(word => /^[a-z]+('[a-z]+)*$/.test(word)));
  assert.deepEqual(words.filter(word => word.startsWith('hel')).slice(0, 2), ['hello', 'help']);
  assert.ok(words.includes('meeting'));
  assert.ok(!parseArray(header, 'englishWords').includes('meeting'));
  assert.ok(!parseArray(header, 'embeddedEnglishWords').includes('meeting'));
});

test('packed wordfreq buckets preserve frequency order and exclude priority duplicates', () => {
  const header = renderEnglishHeader();
  const words = readFileSync(new URL('../input-core/wordfreq-en.txt', import.meta.url), 'utf8').trim().split(/\r?\n/);
  assert.equal(new Set(words).size, 23832);
  assert.ok(words.every(word => /^[a-z]{3,}$/.test(word)));
  const priority = new Set(parseArray(header, 'englishCompletions'));
  const daily = words.filter(word => !priority.has(word));
  assert.ok(daily.includes('breakfast'));
  assert.ok(!parseArray(header, 'englishWords').includes('breakfast'));
  for (const [name, index] of [['englishByFirst', 0], ['englishByLast', -1]]) {
    const buckets = parseArray(header, name);
    assert.equal(buckets.length, 26);
    for (const [i, bucket] of buckets.entries()) {
      const letter = String.fromCharCode(97 + i);
      assert.equal(bucket, daily.filter(word => word.at(index) === letter).join(' '));
    }
  }

  const boundsMatch = header.match(/inline constexpr std::size_t englishCommonByFirst\[26\] = \{([^}]*)\};/);
  assert.ok(boundsMatch, 'expected englishCommonByFirst[26] boundary array in generated header');
  const bounds = JSON.parse(`[${boundsMatch[1]}]`);
  assert.equal(bounds.length, 26);
  const firstBuckets = parseArray(header, 'englishByFirst');
  const common = new Set(words.slice(0, 5000));
  for (const [i, bound] of bounds.entries()) {
    const letter = String.fromCharCode(97 + i);
    const bucket = firstBuckets[i];
    const expectedCommon = daily.filter(word => word[0] === letter && common.has(word)).join(' ');
    const expectedTail = daily.filter(word => word[0] === letter && !common.has(word)).join(' ');
    assert.equal(bound, expectedCommon.length);
    assert.equal(bucket.slice(0, bound), expectedCommon);
    const actualTail = bound === 0 ? bucket : (bound < bucket.length ? bucket.slice(bound + 1) : '');
    assert.equal(actualTail, expectedTail);
    if (bound > 0 && bound < bucket.length) assert.equal(bucket[bound], ' ');
  }
  assert.ok(firstBuckets['s'.charCodeAt(0) - 97].slice(0, bounds['s'.charCodeAt(0) - 97]).split(' ').includes('state'));
  assert.ok(!firstBuckets['t'.charCodeAt(0) - 97].slice(0, bounds['t'.charCodeAt(0) - 97]).split(' ').includes('tehran'));
});
