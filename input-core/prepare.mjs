import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import english from './english.json' with { type: 'json' };
import project from '../package.json' with { type: 'json' };
import dependencies from './dependencies.json' with { type: 'json' };

const SORTED_ENGLISH_TABLES = new Set(['englishWords', 'contextWords', 'adaptiveWords']);
const COMMON_ENGLISH_CUTOFF = 5000;
const WORD_POOL_CHUNK_BYTES = 2048;

function lexCompare(a, b) {
  return a < b ? -1 : a > b ? 1 : 0;
}

function formatRows(items, perRow) {
  const rows = [];
  for (let i = 0; i < items.length; i += perRow) {
    rows.push('  ' + items.slice(i, i + perRow).join(', '));
  }
  return rows.join(',\n');
}

function renderPoolLiteral(pool) {
  const chunks = pool.match(new RegExp(`.{1,${WORD_POOL_CHUNK_BYTES}}`, 'g')) ?? [''];
  return chunks.map(chunk => '  ' + JSON.stringify(chunk)).join('\n');
}

function buildLengthIndex(buckets, minLen, lengthCount) {
  const flat = [];
  const slices = buckets.map(bucket => {
    const byLength = Array.from({ length: lengthCount }, () => []);
    for (const item of bucket) byLength[item.word.length - minLen].push(item.id);
    return byLength.map(ids => {
      const slice = { offset: flat.length, count: ids.length };
      for (const id of ids) flat.push(id);
      return slice;
    });
  });
  return { flat, slices };
}

function renderIndexedDailyTables(daily, common) {
  if (daily.length > 0xffff) throw new Error(`daily word count exceeds uint16_t: ${daily.length}`);
  const minLen = 3;
  let maxLen = minLen;
  const poolParts = [];
  const entries = [];
  let poolOffset = 0;

  const firstBuckets = Array.from({ length: 26 }, () => []);
  const lastBuckets = Array.from({ length: 26 }, () => []);

  for (let id = 0; id < daily.length; ++id) {
    const word = daily[id];
    if (word.length < minLen || word.length > 0xff) {
      throw new Error(`unexpected word length for "${word}": ${word.length}`);
    }
    if (poolOffset > 0xffffff) throw new Error(`word pool offset exceeds 24 bits: ${poolOffset}`);
    if (word.length > maxLen) maxLen = word.length;
    entries.push(`{${poolOffset}, ${word.length}}`);
    poolParts.push(word);
    poolOffset += word.length;
    const item = { word, id };
    firstBuckets[word.charCodeAt(0) - 97].push(item);
    lastBuckets[word.at(-1).charCodeAt(0) - 97].push(item);
  }

  const commonPrefixIndex = [];
  const commonPrefixSlices = [];
  const tailPrefixIndex = [];
  const tailPrefixSlices = [];
  const tailTop90Cutoff = new Array(26).fill(0);

  for (let i = 0; i < 26; ++i) {
    const bucket = firstBuckets[i];
    const firstByteLen = bucket.length === 0
      ? 0
      : bucket.reduce((sum, item) => sum + item.word.length, 0) + (bucket.length - 1);
    const commonItems = [];
    const tailItems = [];
    let bytePos = 0;
    for (const item of bucket) {
      if (common.has(item.word)) {
        commonItems.push(item);
      } else {
        tailItems.push(item);
        // Preserve exact equivalence with Composer's legacy byte-offset top-90% rule.
        if (bytePos * 10 < firstByteLen * 9) tailTop90Cutoff[i] = item.id + 1;
      }
      bytePos += item.word.length + 1;
    }

    commonItems.sort((a, b) => lexCompare(a.word, b.word));
    commonPrefixSlices.push({ offset: commonPrefixIndex.length, count: commonItems.length });
    for (const item of commonItems) commonPrefixIndex.push(item.id);

    tailItems.sort((a, b) => lexCompare(a.word, b.word));
    tailPrefixSlices.push({ offset: tailPrefixIndex.length, count: tailItems.length });
    for (const item of tailItems) tailPrefixIndex.push(item.id);
  }

  const lengthCount = maxLen - minLen + 1;
  const firstByLength = buildLengthIndex(firstBuckets, minLen, lengthCount);
  const lastByLength = buildLengthIndex(lastBuckets, minLen, lengthCount);

  const renderSliceMatrix = (name, matrix) => {
    const rows = matrix.map(row => '  {' + row.map(s => `{${s.offset}, ${s.count}}`).join(', ') + '}');
    return `inline constexpr EnglishIndexSlice ${name}[26][englishLengthBucketCount] = {\n${rows.join(',\n')}\n};`;
  };

  return [
    'struct EnglishWordEntry {',
    '  std::uint32_t offset : 24;',
    '  std::uint32_t length : 8;',
    '};',
    'struct EnglishIndexSlice {',
    '  std::uint32_t offset;',
    '  std::uint16_t count;',
    '};',
    `inline constexpr std::size_t englishMinWordLength = ${minLen};`,
    `inline constexpr std::size_t englishMaxWordLength = ${maxLen};`,
    `inline constexpr std::size_t englishLengthBucketCount = ${lengthCount};`,
    'inline constexpr std::string_view englishWordPool =\n' + renderPoolLiteral(poolParts.join('')) + ';',
    'inline constexpr EnglishWordEntry englishWordEntries[] = {\n' + formatRows(entries.length ? entries : ['{0, 0}'], 12) + '\n};',
    'inline constexpr std::string_view englishWord(std::uint16_t id) {',
    '  const auto& entry = englishWordEntries[id];',
    '  return englishWordPool.substr(entry.offset, entry.length);',
    '}',
    'inline constexpr std::uint16_t englishCommonPrefixIndex[] = {\n' + formatRows(commonPrefixIndex.length ? commonPrefixIndex : [0], 24) + '\n};',
    'inline constexpr EnglishIndexSlice englishCommonPrefixSlices[26] = {\n' + formatRows(commonPrefixSlices.map(s => `{${s.offset}, ${s.count}}`), 8) + '\n};',
    'inline constexpr std::uint16_t englishTailPrefixIndex[] = {\n' + formatRows(tailPrefixIndex.length ? tailPrefixIndex : [0], 24) + '\n};',
    'inline constexpr EnglishIndexSlice englishTailPrefixSlices[26] = {\n' + formatRows(tailPrefixSlices.map(s => `{${s.offset}, ${s.count}}`), 8) + '\n};',
    'inline constexpr std::uint16_t englishTailTop90Cutoff[26] = {' + tailTop90Cutoff.join(', ') + '};',
    'inline constexpr std::uint16_t englishFirstByLengthIndex[] = {\n' + formatRows(firstByLength.flat.length ? firstByLength.flat : [0], 24) + '\n};',
    renderSliceMatrix('englishFirstByLengthSlices', firstByLength.slices),
    'inline constexpr std::uint16_t englishLastByLengthIndex[] = {\n' + formatRows(lastByLength.flat.length ? lastByLength.flat : [0], 24) + '\n};',
    renderSliceMatrix('englishLastByLengthSlices', lastByLength.slices),
  ].join('\n');
}

export function renderEnglishHeader(data = english) {
  const lines = ['#pragma once', '#include <cstddef>', '#include <cstdint>', '#include <string_view>', 'namespace jizhu {'];
  // Preserve suggestion priority without adding ambiguous words to mixed pinyin.
  const { standaloneWords = [], ...tables } = data;
  tables.englishCompletions = [...new Set([...data.englishWords, ...data.contextWords, ...standaloneWords])];
  for (const [name, words] of Object.entries(tables)) {
    const items = SORTED_ENGLISH_TABLES.has(name)
      ? [...words].sort(lexCompare)
      : words;
    const entries = items.map(word => JSON.stringify(word)).join(', ');
    lines.push('inline constexpr std::string_view ' + name + '[] = {' + entries + '};');
  }
  const embedded = data.englishWords
    .filter(word => word.length >= 4)
    .sort((a, b) => b.length - a.length)
    .map(word => JSON.stringify(word))
    .join(', ');
  lines.push('inline constexpr std::string_view embeddedEnglishWords[] = {' + embedded + '};');
  const priority = new Set(tables.englishCompletions);
  const wordfreq = readFileSync(new URL('./wordfreq-en.txt', import.meta.url), 'utf8')
    .trim().split(/\r?\n/);
  const common = new Set(wordfreq.slice(0, COMMON_ENGLISH_CUTOFF));
  const daily = wordfreq.filter(word => !priority.has(word));
  lines.push(renderIndexedDailyTables(daily, common));
  lines.push('}', '');
  return lines.join('\n');
}

const isMain = process.argv[1] && (
  process.platform === 'win32'
    ? path.resolve(process.argv[1]).toLowerCase() === fileURLToPath(import.meta.url).toLowerCase()
    : path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)
);

if (isMain) {
const target = process.argv[2];
if (!['android', 'windows', 'windows-voice'].includes(target)) throw new Error('Expected android, windows, or windows-voice');
const core = fileURLToPath(new URL('./', import.meta.url));
const cache = path.resolve(core, '../.deps');
const { voice, sources, sha256 } = dependencies;
const model = voice.model + '-' + voice.version;
const modelArchive = 'shared/' + model + '.zip';
const sdkArchive = 'windows-voice/vosk-win64-' + voice.windowsSdk + '.zip';

function sourceFor(file) {
  if (sources[file]) return sources[file];
  if (file === modelArchive) return sources.models + path.basename(file);
  if (file === sdkArchive) return sources.windowsSdk + 'v' + voice.windowsSdk + '/' + path.basename(file);
  if (file === 'android/rime_api.h') return sources.android + 'librime/arm64-v8a/include/rime_api.h';
  const [, abi, library] = file.match(/^android\/(arm64-v8a|x86_64)-lib(.+)\.a$/);
  const component = library === 'rime' ? 'librime' : library;
  return sources.android + component + '/' + abi + '/lib/lib' + library + '.a';
}

function digest(filename) {
  return createHash('sha256').update(readFileSync(filename)).digest('hex');
}

function fetchVerified(file, sha256) {
  const filename = path.join(cache, file);
  if (existsSync(filename) && digest(filename) === sha256) return;
  mkdirSync(path.dirname(filename), { recursive: true });
  const temp = filename + '.' + process.pid + '.part';
  try {
    console.log('Downloading ' + file);
    const curl = process.platform === 'win32' ? 'curl.exe' : 'curl';
    execFileSync(curl, ['-fsSL', '--max-time', '120', '--retry', '2', '-o', temp, sourceFor(file)], { stdio: 'inherit' });
    if (digest(temp) !== sha256) throw new Error('SHA-256 mismatch for ' + file);
    renameSync(temp, filename);
  } finally {
    rmSync(temp, { force: true });
  }
}

if (!sha256[modelArchive] || !sha256[sdkArchive]) throw new Error('Missing SHA-256 for the configured Vosk model or SDK');

for (const [file, checksum] of Object.entries(sha256)) {
  const usePinyin = target !== 'windows-voice' && file === 'shared/pinyin_simp.dict.yaml';
  const useVoice = target !== 'windows' && file === modelArchive;
  if ((target === 'windows' && file === 'windows-voice/json.hpp') || file.startsWith(target + '/') || usePinyin || useVoice) fetchVerified(file, checksum);
}
if (target === 'windows') {
  const output = process.argv[3] ?? path.resolve(core, '../windows-tsf/build');
  mkdirSync(output, { recursive: true });
  execFileSync('tar.exe', ['-xf', path.join(cache, 'windows/win.7z'), '-C', path.join(cache, 'windows'),
    'dist/lib/rime.dll', 'dist/include/rime_api.h']);
  copyFileSync(path.join(cache, 'windows/dist/lib/rime.dll'), path.join(output, 'rime.dll'));
  copyFileSync(path.join(core, 'THIRD_PARTY_NOTICES.txt'), path.join(output, 'THIRD_PARTY_NOTICES.txt'));
  mkdirSync(path.join(output, 'rime'), { recursive: true });
  for (const file of ['default.yaml', 'jizhu.schema.yaml', 'jizhu_private.schema.yaml', 'jizhu.dict.yaml', 'pinyin_simp.dict.yaml']) {
    const dir = file === 'pinyin_simp.dict.yaml' ? path.join(cache, 'shared') : path.join(core, 'rime');
    copyFileSync(path.join(dir, file), path.join(output, 'rime', file));
  }
}
if (target !== 'windows-voice') {
  const include = target === 'android' ? 'android' : 'windows/dist/include';
  writeFileSync(path.join(cache, include, 'jizhu_english.h'), renderEnglishHeader(english));
}
if (target === 'windows-voice') {
  const output = process.argv[3] ?? path.resolve(core, '../windows-voice/build');
  const sdk = path.join(cache, 'windows-voice/sdk');
  const header = [
    '#pragma once',
    'inline constexpr auto voiceAgent = L' + JSON.stringify('JizhuWindowsVoice/' + project.version) + ';',
    'inline constexpr auto bundledModel = ' + JSON.stringify(model) + ';',
    'inline constexpr auto bundledModelId = ' + JSON.stringify(voice.model) + ';',
    'inline constexpr auto bundledModelVersion = ' + JSON.stringify('vosk-' + voice.windowsSdk + '+' + model) + ';',
    ''
  ];
  writeFileSync(path.join(cache, 'windows-voice/build_config.h'), header.join('\n'));
  mkdirSync(sdk, { recursive: true });
  mkdirSync(path.join(output, 'model'), { recursive: true });
  copyFileSync(path.join(core, 'THIRD_PARTY_NOTICES.txt'), path.join(output, 'THIRD_PARTY_NOTICES.txt'));
  copyFileSync(path.join(cache, 'windows-voice/json.LICENSE'), path.join(output, 'json.LICENSE'));
  execFileSync('tar.exe', ['-xf', path.join(cache, sdkArchive), '-C', sdk, '--strip-components=1']);
  for (const file of ['libvosk.dll', 'libwinpthread-1.dll', 'libgcc_s_seh-1.dll', 'libstdc++-6.dll']) {
    copyFileSync(path.join(sdk, file), path.join(output, file));
  }
  execFileSync('tar.exe', ['-xf', path.join(cache, modelArchive), '-C', path.join(output, 'model')]);
}
}
