import { execFileSync, spawnSync } from 'node:child_process';
import path from 'node:path';
import {
  isExcludedPath,
  parseArgs,
  readStagedBlob,
  walkDirectory,
} from './check-shared.mjs';

const JS_EXTENSIONS = new Set(['.js', '.mjs']);

function isJsFile(relPath) {
  return JS_EXTENSIONS.has(path.extname(relPath).toLowerCase());
}

function isUnderDir(relPath, dir) {
  if (dir === '.') {
    return true;
  }
  return relPath.startsWith(`${dir}/`);
}

function createStagedIndexContext(rootDir) {
  const output = execFileSync('git', ['ls-files', '-z'], { cwd: rootDir });
  const indexedFiles = Array.from(
    new Set(
      output
        .toString('utf8')
        .split('\0')
        .filter((relPath) => relPath.length > 0)
        .map((relPath) => relPath.replace(/\\/g, '/'))
    )
  );
  const indexedFileSet = new Set(indexedFiles);
  const indexedPackages = new Set(
    indexedFiles.filter((relPath) => path.posix.basename(relPath) === 'package.json')
  );
  return {
    indexedFiles,
    indexedFileSet,
    indexedPackages,
    packageTypeCache: new Map(),
  };
}

function collectStagedJsFiles(rootDir, indexContext) {
  const output = execFileSync(
    'git',
    ['diff', '--cached', '--no-renames', '--name-only', '-z', '--diff-filter=ACMRD'],
    { cwd: rootDir }
  );
  const stagedPaths = output
    .toString('utf8')
    .split('\0')
    .filter((relPath) => relPath.length > 0)
    .map((relPath) => relPath.replace(/\\/g, '/'));

  const filesToCheck = new Set();
  const changedPkgDirs = new Set();

  for (const relPath of stagedPaths) {
    if (isExcludedPath(relPath)) {
      continue;
    }
    if (isJsFile(relPath) && indexContext.indexedFileSet.has(relPath)) {
      filesToCheck.add(relPath);
    } else if (path.posix.basename(relPath) === 'package.json') {
      changedPkgDirs.add(path.posix.dirname(relPath));
    }
  }

  if (changedPkgDirs.size > 0) {
    for (const relPath of indexContext.indexedFiles) {
      if (
        isExcludedPath(relPath) ||
        path.posix.extname(relPath).toLowerCase() !== '.js'
      ) {
        continue;
      }
      for (const pkgDir of changedPkgDirs) {
        if (isUnderDir(relPath, pkgDir)) {
          filesToCheck.add(relPath);
          break;
        }
      }
    }
  }

  return Array.from(filesToCheck).sort((a, b) => a.localeCompare(b));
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

function getStagedPackageType(rootDir, pkgRelPath, indexContext) {
  if (indexContext.packageTypeCache.has(pkgRelPath)) {
    return indexContext.packageTypeCache.get(pkgRelPath);
  }
  let inputType = 'commonjs';
  try {
    const raw = readStagedBlob(rootDir, pkgRelPath, 'utf8');
    const pkg = JSON.parse(raw);
    if (pkg && pkg.type === 'module') {
      inputType = 'module';
    }
  } catch {
    inputType = 'commonjs';
  }
  indexContext.packageTypeCache.set(pkgRelPath, inputType);
  return inputType;
}

function detectStagedInputType(rootDir, relPath, indexContext) {
  const normalizedPath = relPath.replace(/\\/g, '/');
  const ext = path.posix.extname(normalizedPath).toLowerCase();
  if (ext === '.mjs') {
    return 'module';
  }
  if (ext === '.cjs') {
    return 'commonjs';
  }

  let currentDir = path.posix.dirname(normalizedPath);
  while (true) {
    const pkgRelPath = currentDir === '.' ? 'package.json' : `${currentDir}/package.json`;
    if (indexContext.indexedPackages.has(pkgRelPath)) {
      return getStagedPackageType(rootDir, pkgRelPath, indexContext);
    }
    if (currentDir === '.') {
      break;
    }
    const parentDir = path.posix.dirname(currentDir);
    if (parentDir === currentDir) {
      break;
    }
    currentDir = parentDir;
  }
  return 'commonjs';
}

function checkStagedFile(rootDir, relPath, indexContext) {
  const stagedBytes = readStagedBlob(rootDir, relPath);
  const inputType = detectStagedInputType(rootDir, relPath, indexContext);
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
  const rootDir = root ?? process.cwd();
  const indexContext = staged ? createStagedIndexContext(rootDir) : null;
  const files = staged
    ? collectStagedJsFiles(rootDir, indexContext)
    : walkDirectory(rootDir, isJsFile);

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
      ? checkStagedFile(rootDir, relPath, indexContext)
      : checkWorkingTreeFile(rootDir, relPath);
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
