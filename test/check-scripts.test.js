import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const SYNTAX_SCRIPT = path.join(REPO_ROOT, 'scripts', 'check-syntax.mjs');
const HYGIENE_SCRIPT = path.join(REPO_ROOT, 'scripts', 'check-hygiene.mjs');

function runScript(scriptPath, args, cwd = REPO_ROOT) {
  return spawnSync(process.execPath, [scriptPath, ...args], {
    cwd,
    encoding: 'utf8',
  });
}

function withTempDir(fn) {
  const dir = mkdtempSync(path.join(os.tmpdir(), 'jizhu-check-test-'));
  try {
    return fn(dir);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

test('check-syntax.mjs discovers nested .js/.mjs files, skips excluded dirs, and fails on syntax errors', () => {
  withTempDir((dir) => {
    mkdirSync(path.join(dir, 'src'), { recursive: true });
    mkdirSync(path.join(dir, 'build'), { recursive: true });
    mkdirSync(path.join(dir, 'node_modules', 'pkg'), { recursive: true });
    mkdirSync(path.join(dir, '.deps'), { recursive: true });
    mkdirSync(path.join(dir, 'data'), { recursive: true });
    mkdirSync(path.join(dir, 'coverage'), { recursive: true });

    writeFileSync(path.join(dir, 'package.json'), '{"type":"module"}\n', 'utf8');
    writeFileSync(path.join(dir, 'src', 'ok.js'), 'export const value = 1;\n', 'utf8');
    writeFileSync(path.join(dir, 'src', 'ok.mjs'), 'export default 2;\n', 'utf8');
    // Broken JS inside excluded directories must be ignored.
    writeFileSync(path.join(dir, 'build', 'broken.js'), 'const x = (;\n', 'utf8');
    writeFileSync(path.join(dir, 'node_modules', 'pkg', 'broken.mjs'), 'const y = (;\n', 'utf8');
    writeFileSync(path.join(dir, '.deps', 'broken.js'), 'const z = (;\n', 'utf8');
    writeFileSync(path.join(dir, 'data', 'broken.js'), 'const d = (;\n', 'utf8');
    writeFileSync(path.join(dir, 'coverage', 'broken.mjs'), 'const c = (;\n', 'utf8');

    const okResult = runScript(SYNTAX_SCRIPT, ['--root', dir]);
    assert.equal(okResult.status, 0, okResult.stderr);
    assert.match(okResult.stdout, /checked 2 file\(s\) OK/);

    writeFileSync(path.join(dir, 'src', 'bad.mjs'), 'export const broken = (;\n', 'utf8');
    const badResult = runScript(SYNTAX_SCRIPT, ['--root', dir]);
    assert.notEqual(badResult.status, 0);
    assert.match(badResult.stderr, /bad\.mjs/);
  });
});

test('check-hygiene.mjs allows UTF-8 LF text and CRLF .bat files, and rejects CRLF, invalid UTF-8, and fullwidth Markdown quotes', () => {
  withTempDir((dir) => {
    writeFileSync(path.join(dir, 'README.md'), '# Title\n\n使用"半角双引号"。\n', 'utf8');
    writeFileSync(path.join(dir, 'script.bat'), '@echo off\r\necho hello\r\n', 'utf8');
    writeFileSync(path.join(dir, 'asset.jar'), Buffer.from([0x50, 0x4b, 0xff, 0xfe, 0x0d, 0x0a]));

    const okResult = runScript(HYGIENE_SCRIPT, ['--root', dir]);
    assert.equal(okResult.status, 0, okResult.stderr);

    // Non-.bat CRLF fails.
    writeFileSync(path.join(dir, 'note.txt'), 'line1\r\nline2\r\n', 'utf8');
    const crlfResult = runScript(HYGIENE_SCRIPT, ['--root', dir]);
    assert.notEqual(crlfResult.status, 0);
    assert.match(crlfResult.stderr, /note\.txt:1: non-LF line ending/);
    rmSync(path.join(dir, 'note.txt'));

    // Invalid UTF-8 fails.
    writeFileSync(path.join(dir, 'bad-utf8.txt'), Buffer.from([0x68, 0x69, 0xff, 0xfe, 0x0a]));
    const utf8Result = runScript(HYGIENE_SCRIPT, ['--root', dir]);
    assert.notEqual(utf8Result.status, 0);
    assert.match(utf8Result.stderr, /bad-utf8\.txt: invalid UTF-8/);
    rmSync(path.join(dir, 'bad-utf8.txt'));

    // Full-width double quotes in Markdown fail.
    writeFileSync(path.join(dir, 'doc.md'), '这里有\u201c中文全角双引号\u201d。\n', 'utf8');
    const quoteResult = runScript(HYGIENE_SCRIPT, ['--root', dir]);
    assert.notEqual(quoteResult.status, 0);
    assert.match(quoteResult.stderr, /doc\.md:1: use half-width double quotes/);
  });
});

test('check-syntax.mjs --staged and check-hygiene.mjs --staged inspect staged blobs', () => {
  withTempDir((dir) => {
    execFileSync('git', ['init'], { cwd: dir });
    // Explicitly disable core.autocrlf so Windows default system/global core.autocrlf=true
    // does not silently normalize staged CRLF fixtures to LF during git add.
    execFileSync('git', ['config', 'core.autocrlf', 'false'], { cwd: dir });
    writeFileSync(path.join(dir, 'package.json'), '{"type":"module"}\n', 'utf8');
    writeFileSync(path.join(dir, 'app.js'), 'export const a = 1;\n', 'utf8');
    writeFileSync(path.join(dir, 'win.bat'), '@echo off\r\n', 'utf8');
    execFileSync('git', ['add', 'package.json', 'app.js', 'win.bat'], { cwd: dir });

    assert.equal(runScript(SYNTAX_SCRIPT, ['--staged'], dir).status, 0);
    assert.equal(runScript(HYGIENE_SCRIPT, ['--staged'], dir).status, 0);

    // Stage a syntax error in app.js, then fix working tree without re-staging: --staged must still fail.
    writeFileSync(path.join(dir, 'app.js'), 'export const a = (;\n', 'utf8');
    execFileSync('git', ['add', 'app.js'], { cwd: dir });
    writeFileSync(path.join(dir, 'app.js'), 'export const a = 2;\n', 'utf8');
    const stagedSyntaxFail = runScript(SYNTAX_SCRIPT, ['--staged'], dir);
    assert.notEqual(stagedSyntaxFail.status, 0);

    // Re-stage valid JS and verify a CommonJS subdirectory .js file whose working tree differs
    // from its staged blob is checked with --input-type=commonjs per nearest package.json.
    execFileSync('git', ['add', 'app.js'], { cwd: dir });
    mkdirSync(path.join(dir, 'cjs-sub'), { recursive: true });
    writeFileSync(path.join(dir, 'cjs-sub', 'package.json'), '{"type":"commonjs"}\n', 'utf8');
    writeFileSync(
      path.join(dir, 'cjs-sub', 'helper.js'),
      'if (!module.parent) return;\nmodule.exports = { ok: true };\n',
      'utf8'
    );
    execFileSync('git', ['add', 'cjs-sub/package.json', 'cjs-sub/helper.js'], { cwd: dir });
    // Diverge working tree from staged blob to exercise the stdin --input-type path.
    writeFileSync(path.join(dir, 'cjs-sub', 'helper.js'), 'module.exports = { updated: true };\n', 'utf8');
    const stagedCjsOk = runScript(SYNTAX_SCRIPT, ['--staged'], dir);
    assert.equal(stagedCjsOk.status, 0, stagedCjsOk.stderr);

    // Broken JS staged under excluded data/ and coverage/ directories must be skipped.
    mkdirSync(path.join(dir, 'data'), { recursive: true });
    mkdirSync(path.join(dir, 'coverage'), { recursive: true });
    writeFileSync(path.join(dir, 'data', 'broken.js'), 'const d = (;\n', 'utf8');
    writeFileSync(path.join(dir, 'coverage', 'broken.mjs'), 'const c = (;\n', 'utf8');
    execFileSync('git', ['add', 'data/broken.js', 'coverage/broken.mjs'], { cwd: dir });
    const stagedExcludedOk = runScript(SYNTAX_SCRIPT, ['--staged'], dir);
    assert.equal(stagedExcludedOk.status, 0, stagedExcludedOk.stderr);

    // Stage CRLF text file: hygiene --staged must fail even when global core.autocrlf=true.
    writeFileSync(path.join(dir, 'bad.txt'), 'a\r\nb\r\n', 'utf8');
    execFileSync('git', ['add', 'bad.txt'], { cwd: dir });
    const stagedHygieneFail = runScript(HYGIENE_SCRIPT, ['--staged'], dir);
    assert.notEqual(stagedHygieneFail.status, 0);
  });
});

test('check-syntax.mjs --staged resolves package.json from index and re-checks tracked JS on package.json changes', () => {
  withTempDir((dir) => {
    execFileSync('git', ['init'], { cwd: dir });
    execFileSync('git', ['config', 'core.autocrlf', 'false'], { cwd: dir });
    execFileSync('git', ['config', 'user.name', 'Test User'], { cwd: dir });
    execFileSync('git', ['config', 'user.email', 'test@example.com'], { cwd: dir });

    // Case 1: Partially staged package.json (index=module, working tree=commonjs) with staged top-level return.
    // Both when working tree app.js matches index and when it diverges, --staged must use index package.json and fail.
    writeFileSync(path.join(dir, 'package.json'), '{"type":"module"}\n', 'utf8');
    writeFileSync(path.join(dir, 'app.js'), 'return;\n', 'utf8');
    execFileSync('git', ['add', 'package.json', 'app.js'], { cwd: dir });
    writeFileSync(path.join(dir, 'package.json'), '{"type":"commonjs"}\n', 'utf8');

    const sameJsFail = runScript(SYNTAX_SCRIPT, ['--staged'], dir);
    assert.notEqual(sameJsFail.status, 0, 'matching working-tree app.js must still be checked with index package.json');
    assert.match(sameJsFail.stderr, /app\.js/);

    writeFileSync(path.join(dir, 'app.js'), 'export const valid = 1;\n', 'utf8');
    const divergedJsFail = runScript(SYNTAX_SCRIPT, ['--staged'], dir);
    assert.notEqual(divergedJsFail.status, 0, 'diverged working-tree app.js must still be checked with index package.json');
    assert.match(divergedJsFail.stderr, /app\.js/);

    // Case 2: Commit valid CommonJS baseline, then stage ONLY package.json changing to module.
    // Unmodified tracked legacy.js (containing top-level return) must be re-checked and fail.
    writeFileSync(path.join(dir, 'package.json'), '{"type":"commonjs"}\n', 'utf8');
    writeFileSync(path.join(dir, 'app.js'), 'return;\n', 'utf8');
    mkdirSync(path.join(dir, 'cjs-sub'), { recursive: true });
    writeFileSync(path.join(dir, 'cjs-sub', 'package.json'), '{"type":"commonjs"}\n', 'utf8');
    writeFileSync(path.join(dir, 'cjs-sub', 'helper.js'), 'return;\n', 'utf8');
    execFileSync('git', ['add', 'package.json', 'app.js', 'cjs-sub/package.json', 'cjs-sub/helper.js'], { cwd: dir });
    execFileSync('git', ['commit', '-m', 'Initial CommonJS baseline'], { cwd: dir });

    writeFileSync(path.join(dir, 'package.json'), '{"type":"module"}\n', 'utf8');
    execFileSync('git', ['add', 'package.json'], { cwd: dir });
    const pkgChangeFail = runScript(SYNTAX_SCRIPT, ['--staged'], dir);
    assert.notEqual(pkgChangeFail.status, 0, 'staged package.json change must re-check unmodified tracked .js files');
    assert.match(pkgChangeFail.stderr, /app\.js/);
    assert.doesNotMatch(pkgChangeFail.stderr, /cjs-sub\/helper\.js/);

    // Case 3: Fix root app.js to valid ESM and commit; then stage deleting cjs-sub/package.json.
    // Unmodified cjs-sub/helper.js now inherits root type=module and must fail.
    writeFileSync(path.join(dir, 'app.js'), 'export const ok = 1;\n', 'utf8');
    execFileSync('git', ['add', 'app.js'], { cwd: dir });
    assert.equal(runScript(SYNTAX_SCRIPT, ['--staged'], dir).status, 0);
    execFileSync('git', ['commit', '-m', 'Migrate root to ESM'], { cwd: dir });

    execFileSync('git', ['rm', 'cjs-sub/package.json'], { cwd: dir });
    const pkgDeleteFail = runScript(SYNTAX_SCRIPT, ['--staged'], dir);
    assert.notEqual(pkgDeleteFail.status, 0, 'staged deletion of nested package.json must re-check unmodified .js under it');
    assert.match(pkgDeleteFail.stderr, /cjs-sub\/helper\.js/);

    // Case 4: Restore cjs-sub/package.json, then rename it to cjs-sub/renamed.json (git mv).
    // Even with rename detection (R100), --staged must treat the old package.json path as changed
    // and re-check unmodified cjs-sub/helper.js, which now inherits root type=module and fails.
    execFileSync('git', ['reset', '--hard', 'HEAD'], { cwd: dir });
    execFileSync('git', ['mv', 'cjs-sub/package.json', 'cjs-sub/renamed.json'], { cwd: dir });
    const pkgRenameFail = runScript(SYNTAX_SCRIPT, ['--staged'], dir);
    assert.notEqual(pkgRenameFail.status, 0, 'staged rename of nested package.json must re-check unmodified .js under old dir');
    assert.match(pkgRenameFail.stderr, /cjs-sub\/helper\.js/);

    // Case 5: Move cjs-sub/package.json into esm-sub/package.json (git mv across directories).
    // Both cjs-sub/helper.js (lost commonjs) and esm-sub/mod.js (gained commonjs) must be re-checked and fail.
    execFileSync('git', ['reset', '--hard', 'HEAD'], { cwd: dir });
    mkdirSync(path.join(dir, 'esm-sub'), { recursive: true });
    writeFileSync(path.join(dir, 'esm-sub', 'mod.js'), 'export const value = 1;\n', 'utf8');
    execFileSync('git', ['add', 'esm-sub/mod.js'], { cwd: dir });
    execFileSync('git', ['commit', '-m', 'Add ESM subdirectory'], { cwd: dir });

    execFileSync('git', ['mv', 'cjs-sub/package.json', 'esm-sub/package.json'], { cwd: dir });
    const pkgMoveFail = runScript(SYNTAX_SCRIPT, ['--staged'], dir);
    assert.notEqual(pkgMoveFail.status, 0, 'staged move of package.json must re-check unmodified .js under both old and new dirs');
    assert.match(pkgMoveFail.stderr, /cjs-sub\/helper\.js/);
    assert.match(pkgMoveFail.stderr, /esm-sub\/mod\.js/);
  });
});

function loadCiPathFilterEvaluator() {
  const workflowPath = path.join(REPO_ROOT, '.github', 'workflows', 'ci.yml');
  const workflow = readFileSync(workflowPath, 'utf8');
  const stepMatch = workflow.match(
    /- name: Determine triggered native jobs[\s\S]*?run: \|\n([\s\S]*?)\n  node-ci:/
  );
  assert.ok(stepMatch, 'Determine triggered native jobs step must exist in .github/workflows/ci.yml');
  const script = stepMatch[1];

  // Ensure push / non-PR bypass still enables all native jobs.
  assert.match(
    script,
    /if \[ "\$EVENT_NAME" != "pull_request" \]; then[\s\S]*?android=true[\s\S]*?cpp=true[\s\S]*?windows=true/
  );

  const ruleRegex =
    /if printf '%s\\n' "\$CHANGED" \| grep -qE '([^']+)'; then\n([\s\S]*?)\n\s*fi/g;
  const rules = [];
  for (const match of script.matchAll(ruleRegex)) {
    const pattern = match[1];
    const body = match[2];
    const assignments = [];
    for (const line of body.split('\n')) {
      const assignMatch = line.trim().match(/^(android|cpp|windows)=(true|false)$/);
      if (assignMatch) {
        assignments.push([assignMatch[1], assignMatch[2] === 'true']);
      }
    }
    assert.ok(assignments.length > 0, `filter rule ${pattern} must assign at least one output`);
    rules.push({ regex: new RegExp(pattern), assignments });
  }
  assert.ok(rules.length >= 4, 'expected at least 4 path filter rules in ci.yml');

  return function evaluate(changedPaths) {
    const outputs = { android: false, cpp: false, windows: false };
    for (const { regex, assignments } of rules) {
      if (changedPaths.some((filePath) => regex.test(filePath))) {
        for (const [key, value] of assignments) {
          outputs[key] = value;
        }
      }
    }
    return outputs;
  };
}

test('CI workflow path filters trigger native jobs for package.json, src/, and native directories', () => {
  const evaluate = loadCiPathFilterEvaluator();

  assert.deepEqual(evaluate(['package.json']), {
    android: true,
    cpp: true,
    windows: true,
  });
  assert.deepEqual(evaluate(['foo/package.json']), {
    android: false,
    cpp: false,
    windows: false,
  });
  assert.deepEqual(evaluate(['package.json.bak']), {
    android: false,
    cpp: false,
    windows: false,
  });

  assert.deepEqual(evaluate(['src/db.js']), {
    android: false,
    cpp: false,
    windows: true,
  });
  assert.deepEqual(evaluate(['src/server.js']), {
    android: false,
    cpp: false,
    windows: true,
  });
  assert.deepEqual(evaluate(['src/web/manage.js']), {
    android: false,
    cpp: false,
    windows: true,
  });
  assert.deepEqual(evaluate(['foo/src/db.js']), {
    android: false,
    cpp: false,
    windows: false,
  });
  assert.deepEqual(evaluate(['src-other/db.js']), {
    android: false,
    cpp: false,
    windows: false,
  });

  assert.deepEqual(evaluate(['README.md']), {
    android: false,
    cpp: false,
    windows: false,
  });
  assert.deepEqual(evaluate(['.github/workflows/ci.yml']), {
    android: true,
    cpp: true,
    windows: true,
  });
  assert.deepEqual(evaluate(['android-ime/app/build.gradle']), {
    android: true,
    cpp: false,
    windows: false,
  });
  assert.deepEqual(evaluate(['input-core/composer.h']), {
    android: true,
    cpp: true,
    windows: true,
  });
  assert.deepEqual(evaluate(['windows-tsf/src/engine.cpp']), {
    android: false,
    cpp: true,
    windows: true,
  });
  assert.deepEqual(evaluate(['windows-voice/verify.mjs']), {
    android: false,
    cpp: true,
    windows: true,
  });
  assert.deepEqual(evaluate(['README.md', 'src/db.js']), {
    android: false,
    cpp: false,
    windows: true,
  });
});
