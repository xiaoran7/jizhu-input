import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import path from 'node:path';

const EXCLUDED_DIRS = new Set([
  '.git',
  '.deps',
  '.gradle',
  '.cxx',
  'build',
  'node_modules',
]);

const JS_EXTENSIONS = new Set(['.js', '.mjs']);

function parseArgs(argv) {
  let staged = false;
  let root = process.cwd();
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

function isJsFile(relPath) {
  return JS_EXTENSIONS.has(path.extname(relPath).toLowerCase());
}

function collectJsFiles(rootDir) {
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
      } else if (entry.isFile() && isJsFile(entry.name)) {
        results.push(relPath);
      }
    }
  }

  walk(rootDir, '');
  return results;
}

function collectStagedJsFiles(rootDir) {
  const output = execFileSync(
    'git',
    ['diff', '--cached', '--name-only', '-z', '--diff-filter=ACMR'],
    { cwd: rootDir }
  );
  return output
    .toString('utf8')
    .split('\0')
    .filter((relPath) => relPath.length > 0 && !isExcludedPath(relPath) && isJsFile(relPath))
    .sort((a, b) => a.localeCompare(b));
}

function checkWorkingTreeFile(rootDir, relPath) {
  const fullPath = path.join(rootDir, relPath);
  const result = spawnSync(process.execPath, ['--check', fullPath], {
    cwd: rootDir,
    encoding: 'utf8',
  });
  if (result.status !== 0) {
    const detail = (result.stderr || result.stdout || '').trim();
    return detail || `Syntax check failed with exit code ${result.status}`;
  }
  return null;
}

function detectInputType(rootDir, relPath) {
  const ext = path.extname(relPath).toLowerCase();
  if (ext === '.mjs') {
    return 'module';
  }
  if (ext === '.cjs') {
    return 'commonjs';
  }

  const resolvedRoot = path.resolve(rootDir);
  let currentDir = path.dirname(path.resolve(resolvedRoot, relPath));
  while (true) {
    const pkgPath = path.join(currentDir, 'package.json');
    if (existsSync(pkgPath)) {
      try {
        const pkg = JSON.parse(readFileSync(pkgPath, 'utf8'));
        return pkg && pkg.type === 'module' ? 'module' : 'commonjs';
      } catch {
        return 'commonjs';
      }
    }
    if (currentDir === resolvedRoot) {
      break;
    }
    const parentDir = path.dirname(currentDir);
    if (parentDir === currentDir) {
      break;
    }
    currentDir = parentDir;
  }
  return 'commonjs';
}

function checkStagedFile(rootDir, relPath) {
  const stagedBytes = execFileSync('git', ['show', `:${relPath}`], {
    cwd: rootDir,
  });
  const fullPath = path.join(rootDir, relPath);

  if (existsSync(fullPath)) {
    const diskBytes = readFileSync(fullPath);
    if (diskBytes.equals(stagedBytes)) {
      return checkWorkingTreeFile(rootDir, relPath);
    }
  }

  const inputType = detectInputType(rootDir, relPath);
  const result = spawnSync(
    process.execPath,
    ['--check', `--input-type=${inputType}`],
    {
      cwd: rootDir,
      input: stagedBytes,
      encoding: 'utf8',
    }
  );
  if (result.status !== 0) {
    const detail = (result.stderr || result.stdout || '').trim();
    return detail || `Syntax check failed with exit code ${result.status}`;
  }
  return null;
}

function main() {
  const { staged, root } = parseArgs(process.argv.slice(2));
  const files = staged ? collectStagedJsFiles(root) : collectJsFiles(root);

  if (files.length === 0) {
    if (!staged) {
      console.error('check-syntax: no .js or .mjs files found');
      process.exit(1);
    }
    return;
  }

  let failed = 0;
  for (const relPath of files) {
    const error = staged
      ? checkStagedFile(root, relPath)
      : checkWorkingTreeFile(root, relPath);
    if (error) {
      failed += 1;
      console.error(`Syntax error in ${relPath}:\n${error}`);
    }
  }

  if (failed > 0) {
    console.error(`check-syntax: ${failed} of ${files.length} file(s) failed`);
    process.exit(1);
  }

  console.log(`check-syntax: checked ${files.length} file(s) OK`);
}

main();
