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

// Keep frequency order within each bucket. Split long C++ literals at build time.
function renderBuckets(name, words, position) {
  const buckets = Array.from({ length: 26 }, () => []);
  for (const word of words) buckets[word.at(position).charCodeAt(0) - 97].push(word);
  const entries = buckets.map(bucket => {
    const packed = bucket.join(' ');
    const chunks = packed.match(/.{1,2048}/g) ?? [''];
    return chunks.map(chunk => JSON.stringify(chunk)).join('\n');
  });
  return 'inline constexpr std::string_view ' + name + '[] = {\n' + entries.join(',\n') + '\n};';
}

function renderCommonBounds(name, words, common) {
  const buckets = Array.from({ length: 26 }, () => []);
  for (const word of words) {
    if (common.has(word)) buckets[word.charCodeAt(0) - 97].push(word);
  }
  const lengths = buckets.map(bucket => bucket.join(' ').length);
  return 'inline constexpr std::size_t ' + name + '[26] = {' + lengths.join(', ') + '};';
}

export function renderEnglishHeader(data = english) {
  const lines = ['#pragma once', '#include <cstddef>', '#include <string_view>', 'namespace jizhu {'];
  // Preserve suggestion priority without adding ambiguous words to mixed pinyin.
  const { standaloneWords = [], ...tables } = data;
  tables.englishCompletions = [...new Set([...data.englishWords, ...data.contextWords, ...standaloneWords])];
  for (const [name, words] of Object.entries(tables)) {
    const items = SORTED_ENGLISH_TABLES.has(name)
      ? [...words].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0))
      : words;
    const entries = items.map(word => JSON.stringify(word)).join(', ');
    lines.push('inline constexpr std::string_view ' + name + '[] = {' + entries + '};');
  }
  const embedded = data.englishWords
    .filter(word => word.length >= 4)
    .map(word => JSON.stringify(word))
    .join(', ');
  lines.push('inline constexpr std::string_view embeddedEnglishWords[] = {' + embedded + '};');
  const priority = new Set(tables.englishCompletions);
  const wordfreq = readFileSync(new URL('./wordfreq-en.txt', import.meta.url), 'utf8')
    .trim().split(/\r?\n/);
  const common = new Set(wordfreq.slice(0, COMMON_ENGLISH_CUTOFF));
  const daily = wordfreq.filter(word => !priority.has(word));
  lines.push(renderBuckets('englishByFirst', daily, 0));
  lines.push(renderCommonBounds('englishCommonByFirst', daily, common));
  lines.push(renderBuckets('englishByLast', daily, -1));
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
