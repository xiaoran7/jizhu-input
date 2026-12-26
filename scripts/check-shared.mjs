import { execFileSync } from 'node:child_process';
import { readdirSync } from 'node:fs';
import path from 'node:path';

export const EXCLUDED_DIRS = new Set([
  '.git',
  '.deps',
  '.gradle',
  '.cxx',
  'build',
  'node_modules',
  'data',
  'coverage',
]);

export function parseArgs(argv) {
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

export function isExcludedPath(relPath) {
  const parts = relPath.replace(/\\/g, '/').split('/');
  return parts.some((part) => EXCLUDED_DIRS.has(part));
}

export function walkDirectory(rootDir, fileFilter = null) {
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
      } else if (entry.isFile() && (!fileFilter || fileFilter(relPath))) {
        results.push(relPath);
      }
    }
  }

  walk(rootDir, '');
  return results;
}

export function readStagedBlob(rootDir, relPath, encoding) {
  const options = encoding ? { cwd: rootDir, encoding } : { cwd: rootDir };
  return execFileSync('git', ['show', `:${relPath}`], options);
}
