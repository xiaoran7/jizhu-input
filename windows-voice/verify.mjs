import assert from 'node:assert/strict';
import dependencies from '../input-core/dependencies.json' with { type: 'json' };
import { execFile, spawn } from 'node:child_process';
import { once } from 'node:events';
import { appendFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { promisify } from 'node:util';
import { closeDatabase, getStatistics, getVoiceSession, listVoiceEvents, openDatabase } from '../src/db.js';
import { createInputServer } from '../src/server.js';

const { voice: config } = dependencies;
const modelName = config.model + '-' + config.version;
const [program, wav, tsfHost] = process.argv.slice(2);
const sandbox = mkdtempSync(path.join(tmpdir(), 'jizhu-voice-'));
const ledger = path.join(sandbox, 'Jizhu', 'Input', 'voice-events.ndjson');
const offsetsFile = path.join(path.dirname(ledger), 'voice-sync-offsets.json');
const readOffsets = (file = offsetsFile) => JSON.parse(readFileSync(file, 'utf8'));
const bundles = () => readFileSync(ledger, 'utf8').trimEnd().split('\n').map(line => JSON.parse(line));
const database = openDatabase(path.join(sandbox, 'server'));
const token = 'voice-test-' + crypto.randomUUID();
const service = createInputServer({ database, token });
const inputToken = 'typing-test-' + crypto.randomUUID();
const inputService = createInputServer({ database, token: inputToken });
const run = promisify(execFile);
let calls = 0;
let disconnectAt = 0;
let badReceipt = false;
let onFirstUpload;
let onInputEventUpload;
let habitDevice;
let inputPosts = 0;
let force404Batch = false;

// Exercise real WinHTTP and the production handlers. Lose the connection
// after accepting the transcript, before acknowledging the correction.
const endpoint = createServer((request, response) => {
  const url = new URL(request.url, 'http://localhost');
  if (force404Batch && (url.pathname === '/v1/input/events/batch' || url.pathname === '/v1/input/voice-sessions/batch')) {
    request.resume();
    response.writeHead(404, { 'content-type': 'application/json; charset=utf-8' });
    response.end('{"error":"route_not_found"}');
    return;
  }
  if (url.pathname === '/v1/input/habits' || url.pathname === '/v1/input/events' || url.pathname === '/v1/input/events/batch') {
    if (request.method === 'GET') habitDevice = url.searchParams.get('device_id');
    else {
      inputPosts++;
      if (onInputEventUpload) {
        const hook = onInputEventUpload;
        onInputEventUpload = undefined;
        hook(() => inputService.emit('request', request, response));
        return;
      }
    }
    inputService.emit('request', request, response);
    return;
  }
  if (++calls === disconnectAt) {
    request.socket.destroy();
  } else if (badReceipt) {
    request.resume();
    response.writeHead(200, { 'content-type': 'application/json' });
    response.end('{"session_id":"not-the-sent-session"}');
  } else if (onFirstUpload) {
    onFirstUpload();
    onFirstUpload = undefined;
    setTimeout(() => service.emit('request', request, response), 500);
  } else {
    service.emit('request', request, response);
  }
});
endpoint.listen(0, '127.0.0.1');
await once(endpoint, 'listening');
const server = 'http://127.0.0.1:' + endpoint.address().port;

function voiceIn(localAppData, args, url = server, credential = token, modelEnv = {}) {
  return run(program, args, {
    windowsHide: true, timeout: 45000, encoding: 'utf8',
    env: { ...process.env, LOCALAPPDATA: localAppData, JIZHU_VOICE_SERVER: url,
      JIZHU_API_TOKEN: credential, JIZHU_VOICE_MODEL: '', JIZHU_VOICE_WAV: '',
      JIZHU_VOICE_MODEL_ID: '', JIZHU_VOICE_MODEL_VERSION: '', ...modelEnv }
  });
}

function voice(args, url = server, credential = token, modelEnv = {}) {
  return voiceIn(sandbox, args, url, credential, modelEnv);
}

function makeGuid() {
  return '{' + crypto.randomUUID().toUpperCase() + '}';
}

function makeBundle(syncServer, text, deviceId) {
  const sessionId = makeGuid();
  const now = new Date().toISOString();
  return {
    session: {
      session_id: sessionId,
      device_id: deviceId,
      app_id: 'jizhu-windows-voice',
      language: 'zh-CN',
      started_at: now,
      model_id: config.model,
      model_version: 'vosk-' + config.windowsSdk + '+' + modelName
    },
    events: [
      { event_id: makeGuid(), event_type: 'final_transcript', occurred_at: now, final_text: text },
      { event_id: makeGuid(), event_type: 'session_completed', occurred_at: now }
    ],
    sync_server: syncServer
  };
}

function assertDelivered(bundle) {
  const { session, events } = bundle;
  const stored = getVoiceSession(database, session.session_id);
  assert.equal(stored.status, 'completed');
  assert.equal(stored.started_at_ms, Date.parse(session.started_at));
  assert.equal(stored.model_id, config.model);
  assert.equal(stored.model_version, 'vosk-' + config.windowsSdk + '+' + modelName);
  const actual = listVoiceEvents(database, session.session_id, { toMs: Date.now() + 1000 });
  assert.deepEqual(actual.map(e => e.event_id), events.map(e => e.event_id));
  assert.deepEqual(actual.map(e => e.occurred_at_ms), events.map(e => Date.parse(e.occurred_at)));
  assert.equal(actual[0].final_text, events[0].final_text);
  assert.equal(actual[1].corrected_text, events[1].corrected_text ?? null);
}

function writeSilentWav(filePath, durationMs = 200) {
  const sampleRate = 16000;
  const dataBytes = Math.floor((sampleRate * durationMs) / 1000) * 2;
  const buffer = Buffer.alloc(44 + dataBytes);
  buffer.write('RIFF', 0);
  buffer.writeUInt32LE(36 + dataBytes, 4);
  buffer.write('WAVE', 8);
  buffer.write('fmt ', 12);
  buffer.writeUInt32LE(16, 16);
  buffer.writeUInt16LE(1, 20);
  buffer.writeUInt16LE(1, 22);
  buffer.writeUInt32LE(sampleRate, 24);
  buffer.writeUInt32LE(sampleRate * 2, 28);
  buffer.writeUInt16LE(2, 32);
  buffer.writeUInt16LE(16, 34);
  buffer.write('data', 36);
  buffer.writeUInt32LE(dataBytes, 40);
  writeFileSync(filePath, buffer);
}

function startWorker(envOverrides = {}) {
  const child = spawn(program, ['--tsf-worker', 'verify-worker'], {
    windowsHide: true,
    stdio: ['pipe', 'pipe', 'pipe'],
    env: {
      ...process.env,
      LOCALAPPDATA: sandbox,
      JIZHU_VOICE_SERVER: '',
      JIZHU_API_TOKEN: '',
      JIZHU_VOICE_MODEL: '',
      JIZHU_VOICE_WAV: wav,
      JIZHU_VOICE_MODEL_ID: '',
      JIZHU_VOICE_MODEL_VERSION: '',
      JIZHU_VOICE_IDLE_MS: '',
      ...envOverrides
    }
  });
  let buffered = '';
  const queue = [];
  const waiters = [];
  child.stdout.setEncoding('utf8');
  child.stdout.on('data', chunk => {
    buffered += chunk;
    let end;
    while ((end = buffered.indexOf('\n')) !== -1) {
      const line = buffered.slice(0, end).replace(/\r$/, '');
      buffered = buffered.slice(end + 1);
      if (waiters.length) waiters.shift().resolve(line);
      else queue.push(line);
    }
  });
  const exitPromise = once(child, 'exit');
  const nextLine = (timeoutMs = 30000) => {
    if (queue.length) return Promise.resolve(queue.shift());
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        const index = waiters.findIndex(w => w.resolve === onResolve);
        if (index !== -1) waiters.splice(index, 1);
        reject(new Error(`Timed out waiting for worker output after ${timeoutMs}ms`));
      }, timeoutMs);
      const onResolve = line => {
        clearTimeout(timer);
        resolve(line);
      };
      waiters.push({ resolve: onResolve });
    });
  };
  const waitFor = async (predicate, timeoutMs = 30000) => {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const remaining = deadline - Date.now();
      if (remaining <= 0) throw new Error('Timed out waiting for expected worker reply');
      const line = await nextLine(remaining);
      if (predicate(line)) return line;
    }
  };
  const send = command => child.stdin.write(command + '\n');
  return { child, send, nextLine, waitFor, exitPromise };
}

try {
  const audio = ['--wav', wav];
  const edit = [...audio, '--edit', '机杼，今天下午开会。 "资料" \\'];
  const local = await voice(audio, '', '', {
    JIZHU_INPUT_SERVER: server, JIZHU_INPUT_TOKEN: token, JIZHU_INPUT_SYNC: '1', JIZHU_DREAM: '1'
  });
  assert.match(local.stdout, /^\[partial\] .+/m);
  assert.equal(calls, 0);
  const [onlyHere] = bundles();
  assert.equal(onlyHere.sync_server, undefined);
  assert.deepEqual(onlyHere.events.map(e => e.event_type), ['final_transcript', 'session_completed']);

  disconnectAt = 1;
  await voice(edit, server + '/');
  const interrupted = bundles()[1];
  assert.match(onlyHere.session.device_id, /^\{[0-9a-f-]{36}\}$/i);
  assert.equal(interrupted.session.device_id, onlyHere.session.device_id);
  assert.equal(interrupted.sync_server, server);
  assert.equal(interrupted.events[1].corrected_text, edit.at(-1));
  assert.equal(calls, 2);
  assertDelivered(interrupted);
  assert.equal(getVoiceSession(database, onlyHere.session.session_id), null);
  const afterInterruptedSize = statSync(ledger).size;
  assert.equal(readOffsets()[server], afterInterruptedSize);

  await assert.rejects(voice(edit, server, 'invalid'), /denied access/);
  const failed = bundles()[2];
  assert.equal(getVoiceSession(database, failed.session.session_id), null);
  assert.equal(calls, 3);
  assert.equal(readOffsets()[server], afterInterruptedSize);
  await voice(['--sync'], server + '/different-installation');
  assert.equal(calls, 3);
  assert.equal(readOffsets()[server + '/different-installation'], statSync(ledger).size);
  assert.equal(readOffsets()[server], afterInterruptedSize);
  await assert.rejects(voice(['--sync', '--server', server], server + '/different-installation'), /denied access/);
  await assert.rejects(voice(['--sync', '--server', server], ''), /denied access/);
  badReceipt = true;
  await assert.rejects(voice(['--sync']), /upload pending/);
  badReceipt = false;

  // A later ordinary invocation replays the original IDs without a manual retry.
  await voice(audio);
  assertDelivered(failed);
  assertDelivered(bundles()[3]);
  assert.equal(bundles().length, 4);
  assert.equal(getStatistics(database, { toMs: Date.now() + 1000 }).voice.event_count, 8);
  const requests = calls;
  await voice(['--sync']);
  assert.equal(calls, requests);
  assert.equal(readOffsets()[server], statSync(ledger).size);
  assert.ok(!readFileSync(ledger, 'utf8').includes(token));

  // Start a second process while the first session POST is awaiting its receipt.
  await assert.rejects(voice(audio, server, 'invalid'), /denied access/);
  const pending = bundles().at(-1);
  const before = calls;
  const started = Promise.withResolvers();
  onFirstUpload = started.resolve;
  const first = voice(['--sync']);
  await Promise.race([started.promise, first]);
  assert.equal(onFirstUpload, undefined);
  await Promise.all([first, voice(['--sync'])]);
  assert.equal(calls - before, 1);
  assertDelivered(pending);
  const receipts = readFileSync(path.join(path.dirname(ledger), 'voice-uploaded.ids'), 'utf8');
  assert.equal(receipts.split(/\r?\n/).filter(id => id === pending.session.session_id).length, 1);
  assert.equal(readOffsets()[server], statSync(ledger).size);
  const modelPath = path.join(path.dirname(program), 'model', modelName);
  await voice([...audio, '--model', modelPath], '');
  const custom = bundles().at(-1).session;
  assert.equal(custom.model_id, 'vosk-custom');
  assert.equal(custom.model_version, undefined);
  assert.ok(!JSON.stringify(custom).includes(path.basename(modelPath)));
  await voice(audio, '', token, {
    JIZHU_VOICE_MODEL: modelPath, JIZHU_VOICE_MODEL_ID: 'test-model', JIZHU_VOICE_MODEL_VERSION: 'test-version'
  });
  const labeled = bundles().at(-1).session;
  assert.equal(labeled.model_id, 'test-model');
  assert.equal(labeled.model_version, 'test-version');
  console.log('Vosk, recovery, isolation, 401, receipt validation and concurrent sync passed');

  // Verify checkpoint truncation/corruption fallback without duplicate uploads.
  const deviceId = onlyHere.session.device_id;
  const truncDir = path.join(sandbox, 'trunc');
  const truncInput = path.join(truncDir, 'Jizhu', 'Input');
  const truncLedger = path.join(truncInput, 'voice-events.ndjson');
  const truncReceipts = path.join(truncInput, 'voice-uploaded.ids');
  const truncOffsets = path.join(truncInput, 'voice-sync-offsets.json');
  mkdirSync(truncInput, { recursive: true });
  const b1 = makeBundle(server, '已上传记录一', deviceId);
  const b2 = makeBundle(server, '待补传记录二', deviceId);
  writeFileSync(truncLedger, JSON.stringify(b1) + '\n' + JSON.stringify(b2) + '\n', 'utf8');
  writeFileSync(truncReceipts, b1.session.session_id + '\n', 'utf8');
  writeFileSync(truncOffsets, JSON.stringify({ [server]: 999999 }) + '\n', 'utf8');
  let beforeCalls = calls;
  await voiceIn(truncDir, ['--sync']);
  assert.equal(calls - beforeCalls, 1);
  assertDelivered(b2);
  assert.equal(readOffsets(truncOffsets)[server], statSync(truncLedger).size);

  // Mid-line offset (preceding byte != '\n') resets to byte 0 and deduplicates via receipts.
  const b3 = makeBundle(server, '中段偏移恢复', deviceId);
  appendFileSync(truncLedger, JSON.stringify(b3) + '\n', 'utf8');
  writeFileSync(truncOffsets, JSON.stringify({ [server]: 5 }) + '\n', 'utf8');
  beforeCalls = calls;
  await voiceIn(truncDir, ['--sync']);
  assert.equal(calls - beforeCalls, 1);
  assertDelivered(b3);
  assert.equal(readOffsets(truncOffsets)[server], statSync(truncLedger).size);

  // Corrupt voice-sync-offsets.json falls back to byte 0 without failing.
  const b4 = makeBundle(server, '损坏偏移文件恢复', deviceId);
  appendFileSync(truncLedger, JSON.stringify(b4) + '\n', 'utf8');
  writeFileSync(truncOffsets, '{corrupt', 'utf8');
  beforeCalls = calls;
  await voiceIn(truncDir, ['--sync']);
  assert.equal(calls - beforeCalls, 1);
  assertDelivered(b4);
  assert.equal(readOffsets(truncOffsets)[server], statSync(truncLedger).size);

  // Actual ledger truncation resets offset to the new shorter file size.
  const b5 = makeBundle(server, '账本截断恢复', deviceId);
  writeFileSync(truncLedger, JSON.stringify(b5) + '\n', 'utf8');
  beforeCalls = calls;
  await voiceIn(truncDir, ['--sync']);
  assert.equal(calls - beforeCalls, 1);
  assertDelivered(b5);
  assert.equal(readOffsets(truncOffsets)[server], statSync(truncLedger).size);

  // Rejected-line pinning: malformed line pins checkpoint before the bad line while later
  // valid records still deliver and are skipped on subsequent syncs without re-uploading.
  const pinDir = path.join(sandbox, 'pin');
  const pinInput = path.join(pinDir, 'Jizhu', 'Input');
  const pinLedger = path.join(pinInput, 'voice-events.ndjson');
  const pinOffsets = path.join(pinInput, 'voice-sync-offsets.json');
  mkdirSync(pinInput, { recursive: true });
  const p1 = makeBundle(server, '坏行之前记录', deviceId);
  const p2 = makeBundle(server, '坏行之后记录', deviceId);
  const p1Line = JSON.stringify(p1) + '\n';
  const pinOffset = Buffer.byteLength(p1Line, 'utf8');
  writeFileSync(pinLedger, p1Line + '{broken-json-line\n' + JSON.stringify(p2) + '\n', 'utf8');
  beforeCalls = calls;
  await assert.rejects(voiceIn(pinDir, ['--sync']), /upload pending/);
  assert.equal(calls - beforeCalls, 2);
  assertDelivered(p1);
  assertDelivered(p2);
  assert.equal(readOffsets(pinOffsets)[server], pinOffset);

  const p3 = makeBundle(server, '坏行之后新增记录', deviceId);
  appendFileSync(pinLedger, JSON.stringify(p3) + '\n', 'utf8');
  beforeCalls = calls;
  await assert.rejects(voiceIn(pinDir, ['--sync']), /upload pending/);
  assert.equal(calls - beforeCalls, 1);
  assertDelivered(p3);
  assert.equal(readOffsets(pinOffsets)[server], pinOffset);

  // Seeded multi-thousand-line ledger benchmark: cold scan vs steady-state checkpointed --sync.
  const benchDir = path.join(sandbox, 'bench');
  const benchInput = path.join(benchDir, 'Jizhu', 'Input');
  const benchLedger = path.join(benchInput, 'voice-events.ndjson');
  const benchReceipts = path.join(benchInput, 'voice-uploaded.ids');
  const benchOffsets = path.join(benchInput, 'voice-sync-offsets.json');
  mkdirSync(benchInput, { recursive: true });
  const seedCount = 5000;
  const seedLines = [];
  const seedIds = [];
  for (let i = 0; i < seedCount; ++i) {
    const item = makeBundle(server, '历史听写记录编号' + i, deviceId);
    seedLines.push(JSON.stringify(item));
    seedIds.push(item.session.session_id);
  }
  const coldPending = makeBundle(server, '冷扫描新增记录', deviceId);
  seedLines.push(JSON.stringify(coldPending));
  writeFileSync(benchLedger, seedLines.join('\n') + '\n', 'utf8');
  writeFileSync(benchReceipts, seedIds.join('\n') + '\n', 'utf8');

  beforeCalls = calls;
  const coldStart = performance.now();
  await voiceIn(benchDir, ['--sync']);
  const coldMs = performance.now() - coldStart;
  assert.equal(calls - beforeCalls, 1);
  assertDelivered(coldPending);
  assert.equal(readOffsets(benchOffsets)[server], statSync(benchLedger).size);

  const warmPending = makeBundle(server, '检查点增量新增记录', deviceId);
  appendFileSync(benchLedger, JSON.stringify(warmPending) + '\n', 'utf8');
  beforeCalls = calls;
  const warmStart = performance.now();
  await voiceIn(benchDir, ['--sync']);
  const warmMs = performance.now() - warmStart;
  assert.equal(calls - beforeCalls, 1);
  assertDelivered(warmPending);
  assert.equal(readOffsets(benchOffsets)[server], statSync(benchLedger).size);
  console.log(
    `Checkpoint, truncation fallback, rejected-line pinning and ${seedCount}-line sync benchmark passed ` +
    `(cold=${coldMs.toFixed(1)}ms, checkpointed=${warmMs.toFixed(1)}ms)`
  );

  // Verify warm --tsf-worker reuse, latency speedup, cancel/restart, empty recovery, and idle release.
  {
    const beforeCount = bundles().length;
    const worker = startWorker();
    try {
      const t0 = performance.now();
      worker.send('start 1');
      await worker.waitFor(line => line === 'ready 1');
      const coldMs = performance.now() - t0;
      await worker.waitFor(line => line.startsWith('partial 1 '));
      worker.send('stop 1');
      const final1 = await worker.waitFor(line => line.startsWith('final 1 '));
      const text1 = final1.slice('final 1 '.length);
      assert.ok(text1.length > 0);
      worker.send('commit 1 ' + text1);
      await worker.waitFor(line => line === 'saved 1');
      assert.equal(worker.child.exitCode, null);

      const t1 = performance.now();
      worker.send('start 2');
      await worker.waitFor(line => line === 'ready 2');
      const warmMs = performance.now() - t1;
      assert.ok(warmMs < coldMs, `Expected warm start (${warmMs.toFixed(1)}ms) to beat cold load (${coldMs.toFixed(1)}ms)`);
      await worker.waitFor(line => line.startsWith('partial 2 '));
      worker.send('stop 2');
      const final2 = await worker.waitFor(line => line.startsWith('final 2 '));
      const text2 = final2.slice('final 2 '.length);
      assert.ok(text2.length > 0);
      worker.send('commit 2 ' + text2);
      await worker.waitFor(line => line === 'saved 2');
      assert.equal(bundles().length, beforeCount + 2);
      assert.equal(bundles().at(-1).session.app_id, 'verify-worker');

      // Cancel mid-recording and immediately start a fresh session ID.
      worker.send('start 3');
      await worker.waitFor(line => line === 'ready 3');
      worker.send('cancel 3');
      worker.send('start 4');
      await worker.waitFor(line => line === 'ready 4');
      await worker.waitFor(line => line.startsWith('partial 4 '));
      worker.send('stop 4');
      await worker.waitFor(line => line.startsWith('final 4 '));
      worker.send('cancel 4');
      assert.equal(worker.child.exitCode, null);

      worker.send('shutdown');
      const [code, signal] = await worker.exitPromise;
      assert.equal(code, 0);
      assert.equal(signal, null);
      console.log(`Warm worker reuse passed (cold=${coldMs.toFixed(1)}ms warm=${warmMs.toFixed(1)}ms)`);
    } finally {
      if (worker.child.exitCode === null) worker.child.kill();
    }

    // Empty recognition result must keep the worker warm for the next utterance.
    const silentWav = path.join(sandbox, 'silent.wav');
    writeSilentWav(silentWav);
    const silentWorker = startWorker({ JIZHU_VOICE_WAV: silentWav });
    try {
      silentWorker.send('start 1');
      await silentWorker.waitFor(line => line === 'ready 1');
      await silentWorker.waitFor(line => line === 'error 1 empty_speech empty recognition result');
      assert.equal(silentWorker.child.exitCode, null);
      silentWorker.send('start 2');
      await silentWorker.waitFor(line => line === 'ready 2');
      silentWorker.send('cancel 2');
      silentWorker.send('shutdown');
      const [code, signal] = await silentWorker.exitPromise;
      assert.equal(code, 0);
      assert.equal(signal, null);
    } finally {
      if (silentWorker.child.exitCode === null) silentWorker.child.kill();
    }

    // Missing voice model and invalid sync config must emit structured fatal error codes.
    const badModelWorker = startWorker({ JIZHU_VOICE_MODEL: path.join(sandbox, 'missing-model') });
    try {
      const line = await badModelWorker.waitFor(reply => reply.startsWith('fatal '));
      assert.ok(line.startsWith('fatal model_load_failed '), `Unexpected fatal reply: ${line}`);
      const [code] = await badModelWorker.exitPromise;
      assert.equal(code, 1);
    } finally {
      if (badModelWorker.child.exitCode === null) badModelWorker.child.kill();
    }

    const badConfigWorker = startWorker({ JIZHU_VOICE_SERVER: 'http://example.com' });
    try {
      const line = await badConfigWorker.waitFor(reply => reply.startsWith('fatal '));
      assert.ok(line.startsWith('fatal config_invalid '), `Unexpected fatal reply: ${line}`);
      const [code] = await badConfigWorker.exitPromise;
      assert.equal(code, 1);
    } finally {
      if (badConfigWorker.child.exitCode === null) badConfigWorker.child.kill();
    }

    // Idle release timeout must free the model and terminate cleanly.
    const idleWorker = startWorker({ JIZHU_VOICE_IDLE_MS: '300' });
    try {
      idleWorker.send('start 1');
      await idleWorker.waitFor(line => line === 'ready 1');
      idleWorker.send('cancel 1');
      const [code, signal] = await Promise.race([
        idleWorker.exitPromise,
        new Promise((_, reject) => setTimeout(() => reject(new Error('Idle worker did not exit')), 10000))
      ]);
      assert.equal(code, 0);
      assert.equal(signal, null);
    } finally {
      if (idleWorker.child.exitCode === null) idleWorker.child.kill();
    }
  }

  if (tsfHost) {
    database.prepare('UPDATE dream SET version = 0, habits = ?').run(JSON.stringify([
      { kind: 'english', spelling: 'jizhutest', text: 'jizhutest' },
      { kind: 'pinyin', spelling: 'jizhu', text: '机杼云' }
    ]));
    // The editor must be usable and the DLL unloadable during a retry.
    const start = calls;
    disconnectAt = start + 1;
    const result = await run(path.resolve(tsfHost), [path.resolve(wav), server], {
      cwd: path.dirname(path.resolve(tsfHost)), windowsHide: true, timeout: 60000,
      env: { ...process.env, JIZHU_API_TOKEN: token, JIZHU_INPUT_TOKEN: inputToken }
    });
    assert.equal(calls, start + 2);
    assert.match(habitDevice, /^windows-[a-f0-9-]{36}$/i);
    const postsAfterTsf = inputPosts;
    assert.ok(postsAfterTsf >= 1 && postsAfterTsf <= 2);
    const choices = database.prepare('SELECT * FROM input_events ORDER BY occurred_at_ms').all();
    assert.deepEqual(choices.map(row => [row.device_id, row.language, JSON.parse(row.payload_json).candidate]),
      [[habitDevice, 'zh-CN', '机杼云'], [habitDevice, 'en-US', 'hello']]);
    const completion = JSON.parse(choices[1].payload_json);
    assert.equal(completion.kind, 'english');
    assert.equal(completion.spelling, 'hello');
    assert.equal(completion.input, 'hell');
    database.prepare('UPDATE habit_devices SET enabled = 0 WHERE device_id = ?').run(habitDevice);
    const event = {
      event_type: 'candidate_accepted', language: 'en-US', device_id: habitDevice, payload: completion,
      occurred_at_ms: Date.now(), sync_server: server
    };
    const excluded = [
      { ...event, event_id: 'no-english-permission' },
      { ...event, event_id: 'other-site', language: 'zh-CN', payload: { kind: 'pinyin' }, sync_server: server + '/other' }
    ];
    writeFileSync(path.join(path.dirname(ledger), 'input-events.ndjson'),
      excluded.map(item => JSON.stringify(item) + '\n').join(''));
    const disabled = run(program, ['--input-worker', habitDevice], {
      windowsHide: true, timeout: 10000, encoding: 'utf8',
      env: { ...process.env, LOCALAPPDATA: sandbox, JIZHU_INPUT_SERVER: server, JIZHU_INPUT_TOKEN: inputToken,
        JIZHU_DREAM: '1', JIZHU_INPUT_SYNC: '1', JIZHU_ENGLISH_SYNC: '0', JIZHU_API_TOKEN: token }
    });
    disabled.child.stdout.once('data', () => disabled.child.stdin.end());
    assert.deepEqual(JSON.parse((await disabled).stdout), []);
    assert.equal(inputPosts, postsAfterTsf);
    console.log('English sync, independent credentials, site isolation, device ID, version-zero and disabled habits passed');
    const rows = database.prepare('SELECT * FROM voice_sessions WHERE app_id = ?').all('composer_test.exe');
    assert.equal(rows.length, 1);
    assert.equal(rows[0].status, 'completed');
    const events = listVoiceEvents(database, rows[0].session_id, { toMs: Date.now() + 1000 });
    assert.deepEqual(events.map(event => event.event_type), ['final_transcript', 'user_correction', 'session_completed']);
    assert.equal(events[1].corrected_text, '机杼，' + events[0].final_text);
    process.stdout.write(result.stdout);
  }

  // Verify typing sync byte-offset checkpointing, setting changes, offset fallback, and bad-line pinning.
  {
    const typingDevice = 'windows-' + crypto.randomUUID();
    const typingDir = path.join(sandbox, 'typing-checkpoint');
    const typingInput = path.join(typingDir, 'Jizhu', 'Input');
    const typingLedger = path.join(typingInput, 'input-events.ndjson');
    const typingReceipts = path.join(typingInput, 'input-uploaded.ids');
    const typingOffsets = path.join(typingInput, 'input-sync-offsets.json');
    mkdirSync(typingInput, { recursive: true });

    let eventTime = Date.now();
    const makeTypingEvent = ({ kind = 'pinyin', input = 'jizhu', candidate = '机杼', spelling = 'jizhu',
      language = kind === 'english' ? 'en-US' : 'zh-CN', syncServer = server, eventType = 'candidate_accepted' } = {}) => ({
      event_type: eventType,
      event_id: makeGuid(),
      device_id: typingDevice,
      app_id: 'verify-typing.exe',
      language,
      occurred_at_ms: ++eventTime,
      model_id: 'librime',
      model_version: 'verify-1',
      payload: { input, candidate, kind, spelling, ranker_version: 4 },
      ...(syncServer ? { sync_server: syncServer } : {})
    });

    const runTypingWorker = async (localAppData, { pinyin = true, english = false, url = server } = {}) => {
      const worker = run(program, ['--input-worker', typingDevice], {
        windowsHide: true, timeout: 15000, encoding: 'utf8',
        env: {
          ...process.env,
          LOCALAPPDATA: localAppData,
          JIZHU_INPUT_SERVER: url,
          JIZHU_INPUT_TOKEN: inputToken,
          JIZHU_INPUT_SYNC: pinyin ? '1' : '0',
          JIZHU_ENGLISH_SYNC: english ? '1' : '0',
          JIZHU_DREAM: '0'
        }
      });
      worker.child.stdin.end();
      await worker;
    };

    const keyPinyinOnly = `${server}|pinyin=1&english=0`;
    const keyBoth = `${server}|pinyin=1&english=1`;

    const py1 = makeTypingEvent({ candidate: '机杼一' });
    const en1 = makeTypingEvent({ kind: 'english', input: 'hell', candidate: 'hello', spelling: 'hello' });
    const enSame = makeTypingEvent({ kind: 'english', input: 'same', candidate: 'same', spelling: 'same' });
    const otherServer = makeTypingEvent({ candidate: '别处', syncServer: server + '/other' });
    writeFileSync(
      typingLedger,
      [py1, en1, enSame, otherServer].map(item => JSON.stringify(item) + '\n').join(''),
      'utf8'
    );

    const assertTypingCheckpoint = (file, key, expectedOffset) => {
      const cp = readOffsets(file)[key];
      assert.equal(typeof cp, 'object');
      assert.equal(cp.offset, expectedOffset);
      assert.equal(typeof cp.volume_serial, 'number');
      assert.equal(typeof cp.file_index, 'number');
      assert.equal(typeof cp.creation_time, 'number');
      if (expectedOffset > 0) {
        assert.match(cp.head_hash, /^[0-9a-f]{64}$/);
        assert.match(cp.tail_hash, /^[0-9a-f]{64}$/);
      }
      return cp;
    };

    let beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: false });
    assert.equal(inputPosts - beforePosts, 1);
    assertTypingCheckpoint(typingOffsets, keyPinyinOnly, statSync(typingLedger).size);

    // Steady-state append seeks directly to saved offset and uploads only the newly appended event.
    const py2 = makeTypingEvent({ candidate: '机杼二' });
    appendFileSync(typingLedger, JSON.stringify(py2) + '\n', 'utf8');
    beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: false });
    assert.equal(inputPosts - beforePosts, 1);
    assertTypingCheckpoint(typingOffsets, keyPinyinOnly, statSync(typingLedger).size);

    // Toggling english=0 -> english=1 switches checkpoint key, rescans from byte 0,
    // skips already-uploaded pinyin events, and uploads prior eligible English events.
    beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: true });
    assert.equal(inputPosts - beforePosts, 1);
    assertTypingCheckpoint(typingOffsets, keyBoth, statSync(typingLedger).size);
    const uploadedRows = database.prepare('SELECT event_id FROM input_events WHERE device_id = ? ORDER BY occurred_at_ms')
      .all(typingDevice);
    assert.deepEqual(uploadedRows.map(row => row.event_id), [py1.event_id, en1.event_id, py2.event_id]);

    // Oversized offset, mid-line offset, corrupt offset JSON, and ledger truncation all fall back safely.
    const py3 = makeTypingEvent({ candidate: '越界恢复' });
    appendFileSync(typingLedger, JSON.stringify(py3) + '\n', 'utf8');
    writeFileSync(typingOffsets, JSON.stringify({ [keyBoth]: 999999 }) + '\n', 'utf8');
    beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: true });
    assert.equal(inputPosts - beforePosts, 1);
    assertTypingCheckpoint(typingOffsets, keyBoth, statSync(typingLedger).size);

    const py4 = makeTypingEvent({ candidate: '中段恢复' });
    appendFileSync(typingLedger, JSON.stringify(py4) + '\n', 'utf8');
    const cpBeforeMid = readOffsets(typingOffsets)[keyBoth];
    writeFileSync(typingOffsets, JSON.stringify({ [keyBoth]: { ...cpBeforeMid, offset: 7 } }) + '\n', 'utf8');
    beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: true });
    assert.equal(inputPosts - beforePosts, 1);
    assertTypingCheckpoint(typingOffsets, keyBoth, statSync(typingLedger).size);

    const py5 = makeTypingEvent({ candidate: '损坏恢复' });
    appendFileSync(typingLedger, JSON.stringify(py5) + '\n', 'utf8');
    writeFileSync(typingOffsets, '{corrupt-typing-offsets', 'utf8');
    beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: true });
    assert.equal(inputPosts - beforePosts, 1);
    assertTypingCheckpoint(typingOffsets, keyBoth, statSync(typingLedger).size);

    const py6 = makeTypingEvent({ candidate: '截断恢复' });
    writeFileSync(typingLedger, JSON.stringify(py6) + '\n', 'utf8');
    beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: true });
    assert.equal(inputPosts - beforePosts, 1);
    const cpAfterPy6 = assertTypingCheckpoint(typingOffsets, keyBoth, statSync(typingLedger).size);

    // Same-length in-place rewrite (same byte size, '\n' at offset-1, different event_id) must rescan from byte 0.
    const py7 = makeTypingEvent({ candidate: '同长重写' });
    const py7Line = JSON.stringify(py7) + '\n';
    assert.equal(Buffer.byteLength(py7Line, 'utf8'), cpAfterPy6.offset);
    writeFileSync(typingLedger, py7Line, 'utf8');
    beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: true });
    assert.equal(inputPosts - beforePosts, 1);
    const cpAfterPy7 = assertTypingCheckpoint(typingOffsets, keyBoth, statSync(typingLedger).size);
    assert.notEqual(cpAfterPy7.tail_hash, cpAfterPy6.tail_hash);

    // Truncate-then-grow past old offset with '\n' still at old offset-1 must deliver both new records.
    const py8 = makeTypingEvent({ candidate: '截断增长' });
    const py9 = makeTypingEvent({ candidate: '增长次行' });
    const py8Line = JSON.stringify(py8) + '\n';
    const py9Line = JSON.stringify(py9) + '\n';
    assert.equal(Buffer.byteLength(py8Line, 'utf8'), cpAfterPy7.offset);
    writeFileSync(typingLedger, py8Line + py9Line, 'utf8');
    assert.ok(statSync(typingLedger).size > cpAfterPy7.offset);
    beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: true });
    assert.equal(inputPosts - beforePosts, 1);
    const cpAfterGrow = assertTypingCheckpoint(typingOffsets, keyBoth, statSync(typingLedger).size);

    // File identity mismatch (e.g. backup restore with different file_index) falls back to byte 0 and deduplicates.
    const py10 = makeTypingEvent({ candidate: '身份校验' });
    appendFileSync(typingLedger, JSON.stringify(py10) + '\n', 'utf8');
    writeFileSync(
      typingOffsets,
      JSON.stringify({ [keyBoth]: { ...cpAfterGrow, file_index: cpAfterGrow.file_index + 1 } }) + '\n',
      'utf8'
    );
    beforePosts = inputPosts;
    await runTypingWorker(typingDir, { pinyin: true, english: true });
    assert.equal(inputPosts - beforePosts, 1);
    const cpAfterIdentity = assertTypingCheckpoint(typingOffsets, keyBoth, statSync(typingLedger).size);
    assert.equal(cpAfterIdentity.file_index, cpAfterGrow.file_index);

    const typingReceiptLines = readFileSync(typingReceipts, 'utf8').trimEnd().split(/\r?\n/);
    assert.equal(typingReceiptLines.filter(id => id === py1.event_id).length, 1);
    assert.equal(typingReceiptLines.filter(id => id === py7.event_id).length, 1);
    assert.equal(typingReceiptLines.filter(id => id === py8.event_id).length, 1);
    assert.equal(typingReceiptLines.filter(id => id === py9.event_id).length, 1);
    assert.equal(typingReceiptLines.filter(id => id === py10.event_id).length, 1);

    // Malformed line pins input-sync-offsets.json before the bad line while later valid events deliver once.
    const pinTypingDir = path.join(sandbox, 'typing-pin');
    const pinTypingInput = path.join(pinTypingDir, 'Jizhu', 'Input');
    const pinTypingLedger = path.join(pinTypingInput, 'input-events.ndjson');
    const pinTypingOffsets = path.join(pinTypingInput, 'input-sync-offsets.json');
    mkdirSync(pinTypingInput, { recursive: true });
    const tp1 = makeTypingEvent({ candidate: '坏行前' });
    const tp2 = makeTypingEvent({ candidate: '坏行后' });
    const tp1Line = JSON.stringify(tp1) + '\n';
    const tpPinOffset = Buffer.byteLength(tp1Line, 'utf8');
    writeFileSync(pinTypingLedger, tp1Line + '{broken-typing-json\n' + JSON.stringify(tp2) + '\n', 'utf8');
    beforePosts = inputPosts;
    await runTypingWorker(pinTypingDir, { pinyin: true, english: false });
    assert.equal(inputPosts - beforePosts, 2);
    assertTypingCheckpoint(pinTypingOffsets, keyPinyinOnly, tpPinOffset);

    const tp3 = makeTypingEvent({ candidate: '坏行后新增' });
    appendFileSync(pinTypingLedger, JSON.stringify(tp3) + '\n', 'utf8');
    beforePosts = inputPosts;
    await runTypingWorker(pinTypingDir, { pinyin: true, english: false });
    assert.equal(inputPosts - beforePosts, 1);
    assertTypingCheckpoint(pinTypingOffsets, keyPinyinOnly, tpPinOffset);

    // Suspended upload + same-length in-place overwrite must not advance checkpoint with B's hash + A's offset;
    // after resuming, the next pass must rescan via receipts and still deliver B (both from offset 0 and offset > 0).
    const inFlightDir = path.join(sandbox, 'typing-inflight');
    const inFlightInput = path.join(inFlightDir, 'Jizhu', 'Input');
    const inFlightLedger = path.join(inFlightInput, 'input-events.ndjson');
    const inFlightReceipts = path.join(inFlightInput, 'input-uploaded.ids');
    const inFlightOffsets = path.join(inFlightInput, 'input-sync-offsets.json');
    mkdirSync(inFlightInput, { recursive: true });
    const evA = makeTypingEvent({ candidate: '在途旧词' });
    const evB = makeTypingEvent({ candidate: '在途新词' });
    const evALine = JSON.stringify(evA) + '\n';
    const evBLine = JSON.stringify(evB) + '\n';
    assert.equal(Buffer.byteLength(evBLine, 'utf8'), Buffer.byteLength(evALine, 'utf8'));
    writeFileSync(inFlightLedger, evALine, 'utf8');
    let rewriteDone = false;
    onInputEventUpload = resume => {
      writeFileSync(inFlightLedger, evBLine, 'utf8');
      rewriteDone = true;
      resume();
    };
    beforePosts = inputPosts;
    await runTypingWorker(inFlightDir, { pinyin: true, english: false });
    assert.equal(rewriteDone, true);
    assert.equal(inputPosts - beforePosts, 1);
    assert.equal(existsSync(inFlightOffsets) ? readOffsets(inFlightOffsets)[keyPinyinOnly] : undefined, undefined);

    beforePosts = inputPosts;
    await runTypingWorker(inFlightDir, { pinyin: true, english: false });
    assert.equal(inputPosts - beforePosts, 1);
    assertTypingCheckpoint(inFlightOffsets, keyPinyinOnly, statSync(inFlightLedger).size);

    // Also test in-flight overwrite when starting from a non-zero valid checkpoint.
    const evC = makeTypingEvent({ candidate: '在途续旧' });
    const evD = makeTypingEvent({ candidate: '在途续新' });
    const evCLine = JSON.stringify(evC) + '\n';
    const evDLine = JSON.stringify(evD) + '\n';
    assert.equal(Buffer.byteLength(evDLine, 'utf8'), Buffer.byteLength(evCLine, 'utf8'));
    appendFileSync(inFlightLedger, evCLine, 'utf8');
    rewriteDone = false;
    onInputEventUpload = resume => {
      writeFileSync(inFlightLedger, evBLine + evDLine, 'utf8');
      rewriteDone = true;
      resume();
    };
    beforePosts = inputPosts;
    await runTypingWorker(inFlightDir, { pinyin: true, english: false });
    assert.equal(rewriteDone, true);
    assert.equal(inputPosts - beforePosts, 1);
    assert.equal(readOffsets(inFlightOffsets)[keyPinyinOnly], undefined);

    beforePosts = inputPosts;
    await runTypingWorker(inFlightDir, { pinyin: true, english: false });
    assert.equal(inputPosts - beforePosts, 1);
    assertTypingCheckpoint(inFlightOffsets, keyPinyinOnly, statSync(inFlightLedger).size);
    const inFlightReceiptLines = readFileSync(inFlightReceipts, 'utf8').trimEnd().split(/\r?\n/);
    for (const ev of [evA, evB, evC, evD]) {
      assert.equal(inFlightReceiptLines.filter(id => id === ev.event_id).length, 1);
      const row = database.prepare('SELECT event_id FROM input_events WHERE event_id = ?').get(ev.event_id);
      assert.equal(row?.event_id, ev.event_id);
    }
    console.log('Typing checkpoint persistence, setting toggle rescan, identity/boundary fallback, in-flight overwrite and bad-line pinning passed');

    // Verify 200-event 4x50 batch drain and HTTP 404 fallback to single-event routes.
    const batch200Dir = path.join(sandbox, 'typing-batch-200');
    const batch200Input = path.join(batch200Dir, 'Jizhu', 'Input');
    const batch200Ledger = path.join(batch200Input, 'input-events.ndjson');
    const batch200Receipts = path.join(batch200Input, 'input-uploaded.ids');
    mkdirSync(batch200Input, { recursive: true });
    const batch200Events = Array.from({ length: 200 }, (_, i) => makeTypingEvent({ candidate: '批量词' + i }));
    writeFileSync(batch200Ledger, batch200Events.map(ev => JSON.stringify(ev) + '\n').join(''), 'utf8');
    beforePosts = inputPosts;
    await runTypingWorker(batch200Dir, { pinyin: true, english: false });
    assert.equal(inputPosts - beforePosts, 4);
    const batch200ReceiptLines = readFileSync(batch200Receipts, 'utf8').trimEnd().split(/\r?\n/);
    assert.equal(batch200ReceiptLines.length, 200);
    for (const ev of [batch200Events[0], batch200Events[199]]) {
      const row = database.prepare('SELECT event_id FROM input_events WHERE event_id = ?').get(ev.event_id);
      assert.equal(row?.event_id, ev.event_id);
    }

    // Verify HTTP 404 from batch routes falls back cleanly to single-event endpoints.
    force404Batch = true;
    try {
      const fbDir = path.join(sandbox, 'batch-404-fallback');
      const fbInput = path.join(fbDir, 'Jizhu', 'Input');
      const fbTypingLedger = path.join(fbInput, 'input-events.ndjson');
      const fbVoiceLedger = path.join(fbInput, 'voice-events.ndjson');
      mkdirSync(fbInput, { recursive: true });
      const fbTyping = [makeTypingEvent({ candidate: '回退一' }), makeTypingEvent({ candidate: '回退二' })];
      writeFileSync(fbTypingLedger, fbTyping.map(ev => JSON.stringify(ev) + '\n').join(''), 'utf8');
      beforePosts = inputPosts;
      await runTypingWorker(fbDir, { pinyin: true, english: false });
      assert.equal(inputPosts - beforePosts, 2);
      for (const ev of fbTyping) {
        assert.equal(database.prepare('SELECT event_id FROM input_events WHERE event_id = ?').get(ev.event_id)?.event_id, ev.event_id);
      }

      const fbVoice = makeBundle(server, '语音回退记录', deviceId);
      writeFileSync(fbVoiceLedger, JSON.stringify(fbVoice) + '\n', 'utf8');
      await voiceIn(fbDir, ['--sync']);
      assertDelivered(fbVoice);
    } finally {
      force404Batch = false;
    }
    console.log('Windows 200-event 4x50 batch drain and HTTP 404 single-event fallback passed');
  }
} finally {
  await new Promise(resolve => endpoint.close(resolve));
  closeDatabase(database);
  rmSync(sandbox, { recursive: true, force: true });
}
