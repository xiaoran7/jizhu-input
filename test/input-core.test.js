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

test('renderEnglishHeader sorts lookup tables and sorts embeddedEnglishWords by descending length', () => {
  const header = renderEnglishHeader(english);
  const lexSort = (a, b) => (a < b ? -1 : a > b ? 1 : 0);

  for (const name of ['englishWords', 'contextWords', 'adaptiveWords']) {
    const emitted = parseArray(header, name);
    assert.deepEqual(emitted, [...english[name]].sort(lexSort), `${name} should be lexicographically sorted`);
  }

  const expectedEmbedded = english.englishWords
    .filter(word => word.length >= 4)
    .sort((a, b) => b.length - a.length);
  const emittedEmbedded = parseArray(header, 'embeddedEnglishWords');
  assert.deepEqual(
    emittedEmbedded,
    expectedEmbedded,
    'embeddedEnglishWords should sort length >= 4 words by descending length while preserving english.json order for ties'
  );
  for (const [longer, shorter] of [
    ['openai', 'open'],
    ['chatgpt', 'chat'],
    ['javascript', 'java'],
    ['testing', 'test'],
    ['coding', 'code'],
  ]) {
    assert.ok(
      emittedEmbedded.indexOf(longer) < emittedEmbedded.indexOf(shorter),
      `${longer} should precede ${shorter} in embeddedEnglishWords`
    );
  }
  assert.ok(
    emittedEmbedded.indexOf('hello') < emittedEmbedded.indexOf('world'),
    'equal-length words should preserve english.json order'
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

function parseIntegerArray(header, name, type) {
  const match = header.match(new RegExp(`inline constexpr ${type} ${name}\\[(?:\\d+)?\\] = \\{([^}]*)\\};`));
  assert.ok(match, `expected ${name} array in generated header`);
  return JSON.parse(`[${match[1]}]`);
}

function parsePairArray(header, name, type) {
  const match = header.match(new RegExp(`inline constexpr ${type} ${name}\\[(?:\\d+)?\\] = \\{([\\s\\S]*?)\\n\\};`));
  assert.ok(match, `expected ${name} struct array in generated header`);
  return [...match[1].matchAll(/\{(\d+),\s*(\d+)\}/g)].map(([, a, b]) => [Number(a), Number(b)]);
}

function parseSliceMatrix(header, name, lengthCount) {
  const match = header.match(new RegExp(`inline constexpr EnglishIndexSlice ${name}\\[26\\]\\[englishLengthBucketCount\\] = \\{([\\s\\S]*?)\\n\\};`));
  assert.ok(match, `expected ${name} slice matrix in generated header`);
  const pairs = [...match[1].matchAll(/\{(\d+),\s*(\d+)\}/g)].map(([, a, b]) => [Number(a), Number(b)]);
  assert.equal(pairs.length, 26 * lengthCount);
  return Array.from({ length: 26 }, (_, i) => pairs.slice(i * lengthCount, (i + 1) * lengthCount));
}

test('pre-indexed wordfreq tables validate pool, prefix sort order, cutoffs, and length buckets', () => {
  const header = renderEnglishHeader();
  const words = readFileSync(new URL('../input-core/wordfreq-en.txt', import.meta.url), 'utf8').trim().split(/\r?\n/);
  assert.equal(new Set(words).size, 23832);
  assert.ok(words.every(word => /^[a-z]{3,}$/.test(word)));
  const priority = new Set(parseArray(header, 'englishCompletions'));
  const daily = words.filter(word => !priority.has(word));
  assert.ok(daily.includes('breakfast'));
  assert.ok(!parseArray(header, 'englishWords').includes('breakfast'));

  // 1. Chunked word pool (<= 2,048 bytes per C++ string literal chunk) and offset/length entries.
  const poolMatch = header.match(/inline constexpr std::string_view englishWordPool =\n([\s\S]*?);/);
  assert.ok(poolMatch, 'expected englishWordPool in generated header');
  const poolChunks = [...poolMatch[1].matchAll(/"([^"]*)"/g)].map(m => JSON.parse(`"${m[1]}"`));
  assert.ok(poolChunks.length > 0);
  assert.ok(poolChunks.every(chunk => Buffer.byteLength(chunk, 'utf8') <= 2048));
  const pool = poolChunks.join('');
  const entries = parsePairArray(header, 'englishWordEntries', 'EnglishWordEntry');
  assert.equal(entries.length, daily.length);
  const decoded = entries.map(([offset, length]) => pool.slice(offset, offset + length));
  assert.deepEqual(decoded, daily);

  // 2. Sorted common and tail prefix indexes with original frequency rank IDs.
  const commonIndex = parseIntegerArray(header, 'englishCommonPrefixIndex', 'std::uint16_t');
  const commonSlices = parsePairArray(header, 'englishCommonPrefixSlices', 'EnglishIndexSlice');
  const tailIndex = parseIntegerArray(header, 'englishTailPrefixIndex', 'std::uint16_t');
  const tailSlices = parsePairArray(header, 'englishTailPrefixSlices', 'EnglishIndexSlice');
  const cutoffs = parseIntegerArray(header, 'englishTailTop90Cutoff', 'std::uint16_t');
  assert.equal(commonSlices.length, 26);
  assert.equal(tailSlices.length, 26);
  assert.equal(cutoffs.length, 26);

  const common = new Set(words.slice(0, 5000));
  const lexCompare = (a, b) => (a < b ? -1 : a > b ? 1 : 0);
  let totalCommon = 0;
  let totalTail = 0;
  for (let i = 0; i < 26; ++i) {
    const letter = String.fromCharCode(97 + i);
    const bucket = daily
      .map((word, id) => ({ word, id }))
      .filter(item => item.word[0] === letter);
    const expectedCommon = bucket.filter(item => common.has(item.word));
    const expectedTail = bucket.filter(item => !common.has(item.word));

    const [cOff, cCount] = commonSlices[i];
    assert.equal(cCount, expectedCommon.length);
    const actualCommonIds = commonIndex.slice(cOff, cOff + cCount);
    const actualCommonWords = actualCommonIds.map(id => daily[id]);
    assert.deepEqual(actualCommonWords, [...actualCommonWords].sort(lexCompare));
    assert.deepEqual([...actualCommonIds].sort((a, b) => a - b), expectedCommon.map(item => item.id));
    totalCommon += cCount;

    const [tOff, tCount] = tailSlices[i];
    assert.equal(tCount, expectedTail.length);
    const actualTailIds = tailIndex.slice(tOff, tOff + tCount);
    const actualTailWords = actualTailIds.map(id => daily[id]);
    assert.deepEqual(actualTailWords, [...actualTailWords].sort(lexCompare));
    assert.deepEqual([...actualTailIds].sort((a, b) => a - b), expectedTail.map(item => item.id));
    totalTail += tCount;

    // 3. Top-90% tail cutoff matches legacy space-delimited byte-offset rule for every word.
    const packed = bucket.map(item => item.word).join(' ');
    let bytePos = 0;
    for (const item of bucket) {
      if (!common.has(item.word)) {
        const expectedTop90 = bytePos * 10 < packed.length * 9;
        assert.equal(item.id < cutoffs[i], expectedTop90, `top-90% mismatch for ${item.word}`);
      }
      bytePos += item.word.length + 1;
    }
  }
  assert.equal(totalCommon, commonIndex.length);
  assert.equal(totalTail, tailIndex.length);
  assert.equal(totalCommon + totalTail, daily.length);

  // Spot-check tier membership ('state' in common 's', 'tehran' in tail 't').
  const sCommon = commonSlices['s'.charCodeAt(0) - 97];
  assert.ok(commonIndex.slice(sCommon[0], sCommon[0] + sCommon[1]).map(id => daily[id]).includes('state'));
  const tCommon = commonSlices['t'.charCodeAt(0) - 97];
  assert.ok(!commonIndex.slice(tCommon[0], tCommon[0] + tCommon[1]).map(id => daily[id]).includes('tehran'));

  // 4. Frequency-ordered length-bucket coverage for first-letter and last-letter tables.
  const minLen = Number(header.match(/inline constexpr std::size_t englishMinWordLength = (\d+);/)?.[1]);
  const maxLen = Number(header.match(/inline constexpr std::size_t englishMaxWordLength = (\d+);/)?.[1]);
  const lengthCount = Number(header.match(/inline constexpr std::size_t englishLengthBucketCount = (\d+);/)?.[1]);
  assert.equal(minLen, 3);
  assert.equal(maxLen, Math.max(...daily.map(word => word.length)));
  assert.equal(lengthCount, maxLen - minLen + 1);

  for (const [indexName, sliceName, pos] of [
    ['englishFirstByLengthIndex', 'englishFirstByLengthSlices', 0],
    ['englishLastByLengthIndex', 'englishLastByLengthSlices', -1],
  ]) {
    const flat = parseIntegerArray(header, indexName, 'std::uint16_t');
    const matrix = parseSliceMatrix(header, sliceName, lengthCount);
    assert.equal(flat.length, daily.length);
    const seen = new Set();
    for (let i = 0; i < 26; ++i) {
      const letter = String.fromCharCode(97 + i);
      for (let li = 0; li < lengthCount; ++li) {
        const len = minLen + li;
        const [off, count] = matrix[i][li];
        const ids = flat.slice(off, off + count);
        const expectedIds = [];
        for (let id = 0; id < daily.length; ++id) {
          if (daily[id].at(pos) === letter && daily[id].length === len) expectedIds.push(id);
        }
        assert.deepEqual(ids, expectedIds, `${indexName}[${letter}][${len}] mismatch`);
        for (const id of ids) seen.add(id);
      }
    }
    assert.equal(seen.size, daily.length);
  }
});
