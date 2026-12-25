import { execFileSync } from 'node:child_process';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import path from 'node:path';

const EXCLUDED_DIRS = new Set([
  '.git',
  '.deps',
  '.gradle',
  '.cxx',
  'build',
  'node_modules',
  'data',
  'coverage',
]);

const BINARY_EXTENSIONS = new Set([
  '.7z',
  '.a',
  '.aab',
  '.apk',
  '.class',
  '.db',
  '.dex',
  '.dll',
  '.dylib',
  '.exe',
  '.gif',
  '.gz',
  '.ico',
  '.jar',
  '.jpeg',
  '.jpg',
  '.lib',
  '.mp3',
  '.o',
  '.obj',
  '.ogg',
  '.otf',
  '.pcm',
  '.pdf',
  '.png',
  '.so',
  '.sqlite',
  '.tar',
  '.ttf',
  '.wav',
  '.webp',
  '.woff',
  '.woff2',
  '.zip',
]);

const FULLWIDTH_DOUBLE_QUOTES = /[\u201c\u201d\uff02]/;
const utf8Decoder = new TextDecoder('utf-8', { fatal: true });

function parseArgs(argv) {
  let staged = false;
  let root = null;
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--staged') {
      staged = true;
    } else if (arg === '--root') {
      const next = argv[i + 1];
      if (!next) {
        throw new Error('--root requires a directory path');
      }
      root = path.resolve(next);
      i += 1;
    } else {
      throw new Error(`Unknown argument: ${arg}`);
    }
  }
  return { staged, root };
}

function isExcludedPath(relPath) {
  const parts = relPath.replace(/\\/g, '/').split('/');
  return parts.some((part) => EXCLUDED_DIRS.has(part));
}

function isBinaryFile(relPath) {
  return BINARY_EXTENSIONS.has(path.extname(relPath).toLowerCase());
}

function isBatchFile(relPath) {
  return path.extname(relPath).toLowerCase() === '.bat';
}

function isMarkdownFile(relPath) {
  return path.extname(relPath).toLowerCase() === '.md';
}

function walkDirectory(rootDir) {
  const results = [];

  function walk(currentDir, relPrefix) {
    const entries = readdirSync(currentDir, { withFileTypes: true });
    entries.sort((a, b) => a.name.localeCompare(b.name));

    for (const entry of entries) {
      if (entry.isSymbolicLink()) {
        continue;
      }
      const relPath = relPrefix ? `${relPrefix}/${entry.name}` : entry.name;
      if (entry.isDirectory()) {
        if (!EXCLUDED_DIRS.has(entry.name)) {
          walk(path.join(currentDir, entry.name), relPath);
        }
      } else if (entry.isFile()) {
        results.push(relPath);
      }
    }
  }

  walk(rootDir, '');
  return results;
}

function collectFiles(rootDir, useGit) {
  if (useGit) {
    try {
      const output = execFileSync(
        'git',
        ['ls-files', '--cached', '--others', '--exclude-standard', '-z'],
        { cwd: rootDir }
      );
      return output
        .toString('utf8')
        .split('\0')
        .filter((relPath) => relPath.length > 0 && !isExcludedPath(relPath))
        .filter((relPath) => existsSync(path.join(rootDir, relPath)))
        .sort((a, b) => a.localeCompare(b));
    } catch {
      // Fall back to directory walk when git metadata is unavailable.
    }
  }
  return walkDirectory(rootDir);
}

function collectStagedFiles(rootDir) {
  const output = execFileSync(
    'git',
    ['diff', '--cached', '--name-only', '-z', '--diff-filter=ACMR'],
    { cwd: rootDir }
  );
  return output
    .toString('utf8')
    .split('\0')
    .filter((relPath) => relPath.length > 0 && !isExcludedPath(relPath))
    .sort((a, b) => a.localeCompare(b));
}

function checkContent(relPath, bytes) {
  const issues = [];
  let text;
  try {
    text = utf8Decoder.decode(bytes);
  } catch {
    issues.push(`${relPath}: invalid UTF-8 encoding`);
    return issues;
  }

  if (!isBatchFile(relPath) && text.includes('\r')) {
    const crlfLine = text.split('\n').findIndex((line) => line.includes('\r')) + 1;
    issues.push(`${relPath}:${crlfLine}: non-LF line ending (CR/CRLF) is not allowed outside *.bat files`);
  }

  if (isMarkdownFile(relPath)) {
    const lines = text.split('\n');
    for (let i = 0; i < lines.length; i += 1) {
      if (FULLWIDTH_DOUBLE_QUOTES.test(lines[i])) {
        issues.push(`${relPath}:${i + 1}: use half-width double quotes (") in Markdown documentation`);
      }
    }
  }

  return issues;
}

function main() {
  const { staged, root } = parseArgs(process.argv.slice(2));
  const rootDir = root ?? process.cwd();
  const files = staged
    ? collectStagedFiles(rootDir)
    : collectFiles(rootDir, root === null);

  let checked = 0;
  const allIssues = [];

  for (const relPath of files) {
    if (isBinaryFile(relPath)) {
      continue;
    }
    const bytes = staged
      ? execFileSync('git', ['show', `:${relPath}`], { cwd: rootDir })
      : readFileSync(path.join(rootDir, relPath));
    checked += 1;
    allIssues.push(...checkContent(relPath, bytes));
  }

  if (allIssues.length > 0) {
    for (const issue of allIssues) {
      console.error(`hygiene: ${issue}`);
    }
    console.error(`check-hygiene: found ${allIssues.length} issue(s) across ${checked} file(s)`);
    process.exit(1);
  }

  console.log(`check-hygiene: checked ${checked} file(s) OK`);
}

main();
