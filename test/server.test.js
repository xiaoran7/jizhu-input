import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { closeDatabase, insertInputEvent, openDatabase } from '../src/db.js';
import { configuredModel, createDream } from '../src/dream.js';
import { createInputServer } from '../src/server.js';

async function createTestServer(token, summarize) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-http-'));
  const database = openDatabase(directory);
  const server = createInputServer({ database, token, summarize });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address();
  return {
    port: address.port,
    baseUrl: `http://127.0.0.1:${address.port}`,
    database,
    close: () => new Promise((resolve) => server.close(() => {
      closeDatabase(database);
      resolve();
    }))
  };
}

function rawRequest(port, { method = 'GET', pathname, headers = {}, body } = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port, method, path: pathname, headers }, (res) => {
      const chunks = [];
      res.on('data', (chunk) => chunks.push(chunk));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString('utf8');
        resolve({ status: res.statusCode, body: text ? JSON.parse(text) : null });
      });
    });
    req.on('error', reject);
    if (body !== undefined) req.write(body);
    req.end();
  });
}

test('non-loopback startup and all data routes require the configured credential', async t => {
  assert.throws(() => createInputServer({ listenHost: '0.0.0.0', token: '  ' }), /JIZHU_API_TOKEN/);
  const token = crypto.randomUUID();
  const server = await createTestServer(token);
  t.after(server.close);
  assert.equal((await requestJson(server.baseUrl, '/health')).status, 200);
  for (const path of ['/v1/input/events', '/v1/input/statistics', '/v1/input/training/samples', '/v1/input/training/selections',
    '/v1/input/dream', '/v1/input/habits?device_id=a']) {
    assert.equal((await requestJson(server.baseUrl, path)).status, 401);
  }
  const url = '/v1/input/events';
  assert.equal((await requestJson(server.baseUrl, url, {
    method: 'POST', headers: { authorization: 'Bearer ' + crypto.randomUUID() }, body: '{'
  })).status, 401);
  const result = await requestJson(server.baseUrl, url, { headers: { authorization: 'Bearer ' + token } });
  assert.equal(result.status, 200);
  assert.deepEqual(result.body.events, []);
});

test('Osmat manifest and overview are authenticated and machine-readable', async () => {
  const token = crypto.randomUUID();
  const server = await createTestServer(token);
  try {
    const unauthorized = await requestJson(server.baseUrl, '/v1/osmat/manifest');
    assert.equal(unauthorized.status, 401);

    const manifest = await requestJson(server.baseUrl, '/v1/osmat/manifest', {
      headers: { authorization: 'Bearer ' + token }
    });
    assert.equal(manifest.status, 200);
    assert.equal(manifest.body.protocol, 'jizhu-input.osmat.v1');
    assert.deepEqual(manifest.body.capabilities.selection_samples, ['read']);
    assert.deepEqual(manifest.body.capabilities.statistics, ['read']);

    const overview = await requestJson(server.baseUrl, '/v1/osmat/overview?from=2026-12-20T00:00:00.000Z&to=2026-12-21T00:00:00.000Z', {
      headers: { authorization: 'Bearer ' + token }
    });
    assert.equal(overview.status, 200);
    assert.equal(overview.body.protocol, 'jizhu-input.osmat.v1');
    assert.equal(overview.body.from_ms, Date.parse('2026-12-20T00:00:00.000Z'));
  } finally {
    await server.close();
  }
});

async function requestJson(baseUrl, pathname, options = {}) {
  const response = await fetch(`${baseUrl}${pathname}`, {
    headers: { 'content-type': 'application/json' },
    ...options
  });
  return { status: response.status, body: await response.json() };
}

async function waitForDreamIdle(call) {
  for (let i = 0; i < 100; i++) {
    const overview = await call('dream');
    assert.equal(overview.status, 200);
    if (!overview.body.running) return overview.body;
    await new Promise(resolve => setTimeout(resolve, 10));
  }
  throw new Error('dream job did not finish in time');
}

test('dream publishes only repeated selections and honors device switches and removals', async t => {
  const token = crypto.randomUUID();
  let evidence;
  let ids = [0, 1];
  const server = await createTestServer(token, async words => {
    evidence = words;
    return { summary: '常用机杼和 programming', ids };
  });
  t.after(server.close);
  const call = (path, data) => requestJson(server.baseUrl, '/v1/input/' + path, {
    headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
    method: data ? 'POST' : 'GET', body: JSON.stringify(data)
  });
  assert.equal((await call('dream')).body.automatic, false);
  assert.equal((await call('dream/run', {})).status, 422);
  const event = { event_type: 'candidate_accepted', occurred_at_ms: Date.now() - 1000, app_id: 'private' };
  for (const device_id of ['android', 'windows']) {
    for (const payload of [
      { input: 'jizhi', spelling: 'jizhu', candidate: '机杼', kind: 'correction' },
      { input: 'prog', candidate: 'Programming', kind: 'english' },
      { input: 'secret', candidate: 'secret', kind: 'english' },
      { input: 'a', candidate: 'a@example.com', kind: 'english' },
      { input: 'woaiAI', candidate: '我爱AI', kind: 'mixed' },
      { input: 'x', candidate: device_id === 'android' ? '新' : '心' }
    ]) {
      assert.equal((await call('events', { ...event, device_id, payload })).status, 201);
    }
  }
  const started = await call('dream/run', {});
  assert.equal(started.status, 202);
  assert.equal(started.body.running, true);
  assert.equal(started.body.devices.length, 2);
  const completed = await waitForDreamIdle(call);
  assert.equal(completed.running, false);
  assert.equal(completed.habits.length, 2);
  const chinese = { spelling: 'jizhu', kind: 'pinyin', text: '机杼' };
  const english = { spelling: 'programming', kind: 'english', text: 'programming' };
  assert.deepEqual(evidence.sort((a, b) => a.text.localeCompare(b.text, 'en')),
    [{ ...english, count: 2 }, { ...chinese, count: 2 }]);
  ids = [7];
  const badStart = await call('dream/run', {});
  assert.equal(badStart.status, 202);
  const badDone = await waitForDreamIdle(call);
  assert.match(badDone.error, /模型调用失败/);
  const download = async name => (await call('habits?device_id=' + name)).body;
  assert.equal((await download('windows')).version, 1);
  await call('dream/settings', { device_id: 'android', enabled: false });
  assert.deepEqual((await download('android')).habits, []);
  assert.equal((await download('windows')).habits.length, 2);
  await call('dream/remove', chinese);
  assert.deepEqual((await download('windows')).habits, [english]);
  ids = [0];
  assert.equal((await call('dream/run', {})).status, 202);
  await waitForDreamIdle(call);
  assert.deepEqual(evidence, [{ ...english, count: 2 }]);
  assert.equal((await call('events')).body.events.length, 12);
});

test('dream runs asynchronously with 202, blocks conflicting mutations, and restores removed habits transactionally', async t => {
  const token = crypto.randomUUID();
  let releaseModel;
  let lastEvidence = [];
  const server = await createTestServer(token, async words => {
    lastEvidence = words;
    await new Promise(resolve => { releaseModel = resolve; });
    return { summary: '常用机杼', ids: [0] };
  });
  t.after(server.close);
  const call = (path, data) => requestJson(server.baseUrl, '/v1/input/' + path, {
    headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
    method: data !== undefined ? 'POST' : 'GET',
    body: data !== undefined ? JSON.stringify(data) : undefined
  });

  const now = Date.now() - 1000;
  for (let i = 0; i < 2; i++) {
    assert.equal((await call('events', {
      event_type: 'candidate_accepted', device_id: 'windows-01', occurred_at_ms: now + i,
      payload: { input: 'jizhu', spelling: 'jizhu', candidate: '机杼' }
    })).status, 201);
  }

  // Trigger async run: returns 202 immediately while model is still pending.
  const runRes = await call('dream/run', {});
  assert.equal(runRes.status, 202);
  assert.equal(runRes.body.running, true);

  // Concurrent run, remove, and restore return 409 while running.
  assert.equal((await call('dream/run', {})).status, 409);
  assert.equal((await call('dream/remove', { spelling: 'jizhu', text: '机杼' })).status, 409);
  assert.equal((await call('dream/restore', { spelling: 'jizhu', text: '机杼', kind: 'pinyin', count: 2 })).status, 409);

  // Release model and confirm polling observes completion.
  releaseModel();
  const done = await waitForDreamIdle(call);
  assert.equal(done.running, false);
  assert.equal(done.version, 1);
  assert.equal(done.habits.length, 1);
  assert.equal(done.habits[0].text, '机杼');

  // Remove habit and verify version increments and download excludes it.
  const removed = await call('dream/remove', { spelling: 'jizhu', text: '机杼' });
  assert.equal(removed.status, 200);
  assert.equal(removed.body.version, 2);
  assert.deepEqual(removed.body.habits, []);

  // Invalid restore input returns 400; non-removed habit returns 404.
  assert.equal((await call('dream/restore', { spelling: 'BAD!', text: '机杼' })).status, 400);
  assert.equal((await call('dream/restore', { spelling: 'other', text: '其他', kind: 'pinyin' })).status, 404);

  // Restore habit: clears removed_habits, re-inserts into dream.habits, increments version.
  const restored = await call('dream/restore', { spelling: 'jizhu', text: '机杼', kind: 'pinyin', count: 2 });
  assert.equal(restored.status, 200);
  assert.equal(restored.body.version, 3);
  assert.equal(restored.body.habits.length, 1);
  assert.equal(restored.body.habits[0].text, '机杼');
  assert.equal(restored.body.habits[0].count, 2);

  // Restoring again returns 404 since removed_habits entry was cleared.
  assert.equal((await call('dream/restore', { spelling: 'jizhu', text: '机杼', kind: 'pinyin' })).status, 404);

  // Subsequent summary includes the restored habit in evidence again.
  const secondRun = await call('dream/run', {});
  assert.equal(secondRun.status, 202);
  releaseModel();
  await waitForDreamIdle(call);
  assert.deepEqual(lastEvidence, [{ spelling: 'jizhu', text: '机杼', kind: 'pinyin', count: 2 }]);
});

test('unconfigured loopback dream route returns plain-Chinese 403 without raw env variable names', async t => {
  const server = await createTestServer();
  t.after(server.close);
  const res = await requestJson(server.baseUrl, '/v1/input/dream');
  assert.equal(res.status, 403);
  assert.equal(res.body.code, 'auth_not_configured');
  assert.doesNotMatch(res.body.error, /JIZHU_API_TOKEN|JIZHU_DREAM_URL|JIZHU_DREAM_MODEL/);
});

test('daily summaries honor consent, local 03:00 and the saved attempt across restarts', async t => {
  const database = openDatabase(fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-daily-')));
  t.after(() => closeDatabase(database));
  const start = new Date(2026, 11, 24, 1);
  const due = new Date(2026, 11, 24, 3);
  for (let i = 0; i < 2; i++) {
    insertInputEvent(database, {
      event_type: 'candidate_accepted', device_id: 'phone', occurred_at_ms: start.getTime() + i,
      payload: { input: 'hel', candidate: 'help', kind: 'english' }
    });
  }
  const model = async () => ({ summary: '常用 help', ids: [0] });
  const dream = createDream(database, model);
  await dream.schedule(due);
  dream.configure({ enabled: true });
  await dream.schedule(start);
  assert.equal(dream.overview().version, 0);
  await dream.schedule(due);
  await createDream(database, model).schedule(due);
  assert.equal(dream.overview().version, 1);
  await dream.schedule(new Date(2026, 11, 25, 4));
  assert.equal(dream.overview().version, 2);
});

test('HTTP API accepts, retries, queries, and weights a complete voice correction', async () => {
  const server = await createTestServer();
  try {
    const input = {
      event_id: 'http-event-01',
      event_type: 'candidate_accepted',
      device_id: 'windows-01',
      app_id: 'editor',
      language: 'zh-CN',
      occurred_at: '2026-12-20T12:30:15.220Z',
      payload: { candidate: '机杼' }
    };
    const firstEvent = await requestJson(server.baseUrl, '/v1/input/events', {
      method: 'POST',
      body: JSON.stringify(input)
    });
    assert.equal(firstEvent.status, 201);
    assert.equal(firstEvent.body.event_id, 'http-event-01');

    const retriedEvent = await requestJson(server.baseUrl, '/v1/input/events', {
      method: 'POST',
      body: JSON.stringify(input)
    });
    assert.equal(retriedEvent.status, 200);
    assert.equal(retriedEvent.body.event_id, 'http-event-01');

    const session = await requestJson(server.baseUrl, '/v1/input/voice-sessions', {
      method: 'POST',
      body: JSON.stringify({
        session_id: 'http-voice-01',
        device_id: 'windows-01',
        app_id: 'editor',
        language: 'zh-CN',
        started_at: '2026-12-20T12:30:15.220Z',
        model_id: 'paraformer-zh-streaming',
        model_version: '2026.12.20.1'
      })
    });
    assert.equal(session.status, 201);
    assert.equal(session.body.status, 'active');

    const voiceEvent = await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-01/events', {
      method: 'POST',
      body: JSON.stringify({
        event_id: 'http-voice-event-01',
        event_type: 'user_correction',
        occurred_at: '2026-12-20T12:30:20.220Z',
        final_text: '今天下午开会，记得带资料。',
        corrected_text: '今天下午开会，记得带项目资料。'
      })
    });
    assert.equal(voiceEvent.status, 201);
    assert.equal(voiceEvent.body.event_id, 'http-voice-event-01');

    const events = await requestJson(server.baseUrl, '/v1/input/events?device_id=windows-01&limit=10');
    assert.equal(events.status, 200);
    assert.equal(events.body.events.length, 1);

    const voiceEvents = await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-01/events');
    assert.equal(voiceEvents.status, 200);
    assert.equal(voiceEvents.body.events[0].corrected_text, '今天下午开会，记得带项目资料。');

    const generated = await requestJson(server.baseUrl, '/v1/input/training/samples', {
      method: 'POST',
      body: JSON.stringify({
        dataset_version: 'http-dataset-01',
        as_of: '2026-12-20T13:00:00.000Z',
        half_life_days: 45
      })
    });
    assert.equal(generated.status, 201);
    assert.equal(generated.body.inserted, 1);

    const samples = await requestJson(server.baseUrl, '/v1/input/training/samples?dataset_version=http-dataset-01');
    assert.equal(samples.status, 200);
    assert.equal(samples.body.samples.length, 1);
    assert.ok(samples.body.samples[0].time_weight > 0);
  } finally {
    await server.close();
  }
});

test('HTTP API rejects invalid limits and missing voice sessions', async () => {
  const server = await createTestServer();
  try {
    const invalidLimit = await requestJson(server.baseUrl, '/v1/input/events?limit=0');
    assert.equal(invalidLimit.status, 400);
    assert.match(invalidLimit.body.error, /limit/);

    const missingSession = await requestJson(server.baseUrl, '/v1/input/voice-sessions/missing/events');
    assert.equal(missingSession.status, 404);
    assert.equal(missingSession.body.error, 'voice_session_not_found');
  } finally {
    await server.close();
  }
});

test('selection samples preserve source spelling, cutoff and version while overview only counts', async t => {
  const server = await createTestServer();
  t.after(server.close);
  const old = { input: 'jizhu', candidate: '机杼' };
  const edit = { ...old, input: 'jizhi', spelling: 'jizhu', kind: 'correction', ranker_version: 1 };
  const start = Date.parse('2026-01-01T00:00:00Z');
  const end = start + 45 * 86400000;
  for (const [time, payload] of [[start, old], [start + 1, edit], [end, edit]]) {
    const event = {
      event_type: 'candidate_accepted', device_id: 'test', model_id: 'librime',
      model_version: '1.19.0', occurred_at_ms: time, payload
    };
    const result = await requestJson(server.baseUrl, '/v1/input/events', { method: 'POST', body: JSON.stringify(event) });
    assert.equal(result.status, 201);
  }
  const range = '?from=2026-01-01&to=2026-02-15';
  const overview = await requestJson(server.baseUrl, '/v1/osmat/overview' + range);
  assert.equal(overview.body.statistics.input.correction_count, 1);
  assert.doesNotMatch(JSON.stringify(overview.body), /jizhi|机杼/);
  const { body } = await requestJson(server.baseUrl, '/v1/input/training/selections' + range);
  assert.equal(body.samples.length, 2);
  const [recent, legacy] = body.samples;
  assert.equal(recent.input, 'jizhi');
  assert.equal(recent.spelling, 'jizhu');
  assert.equal(recent.ranker_version, 1);
  assert.equal(recent.model_version, '1.19.0');
  assert.equal(legacy.spelling, 'jizhu');
  assert.equal(legacy.time_weight, 0.5);
});

test('loopback server rejects non-loopback Host, Origin, Sec-Fetch-Site, and proxy headers', async t => {
  const server = await createTestServer();
  t.after(server.close);

  const canaryEvent = JSON.stringify({
    event_id: 'csrf-canary-1',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    occurred_at: '2026-12-22T00:00:00Z',
    payload: { input: 'canary', candidate: 'CANARY_CSRF' }
  });

  // Cross-origin POST with non-loopback Host, Origin, Sec-Fetch-Site, and text/plain
  const csrfPost = await rawRequest(server.port, {
    method: 'POST',
    pathname: '/v1/input/events',
    headers: {
      host: `untrusted.example:${server.port}`,
      origin: 'https://untrusted.example',
      'sec-fetch-site': 'cross-site',
      'content-type': 'text/plain'
    },
    body: canaryEvent
  });
  assert.equal(csrfPost.status, 403);

  // Non-loopback Host on GET
  const badHostGet = await rawRequest(server.port, {
    pathname: '/v1/input/events',
    headers: { host: `untrusted.example:${server.port}` }
  });
  assert.equal(badHostGet.status, 403);
  assert.equal(badHostGet.body.error, 'invalid_host');

  // Invalid port on loopback Host rejected
  for (const invalidHost of ['127.0.0.1:0', '127.0.0.1:04393', '127.0.0.1:65536', '127.0.0.1:abc']) {
    const badPortGet = await rawRequest(server.port, {
      pathname: '/v1/input/events',
      headers: { host: invalidHost }
    });
    assert.equal(badPortGet.status, 403);
    assert.equal(badPortGet.body.error, 'invalid_host');
  }

  // Origin header rejected on both GET and POST
  for (const method of ['GET', 'POST']) {
    const res = await rawRequest(server.port, {
      method,
      pathname: '/v1/input/events',
      headers: {
        host: `127.0.0.1:${server.port}`,
        origin: 'https://untrusted.example',
        ...(method === 'POST' ? { 'content-type': 'application/json' } : {})
      },
      body: method === 'POST' ? canaryEvent : undefined
    });
    assert.equal(res.status, 403);
    assert.equal(res.body.error, 'origin_not_allowed');
  }

  // Sec-Fetch-Site cross-site and same-site rejected on GET and POST
  for (const fetchSite of ['cross-site', 'same-site']) {
    const getRes = await rawRequest(server.port, {
      pathname: '/v1/input/events',
      headers: { host: `127.0.0.1:${server.port}`, 'sec-fetch-site': fetchSite }
    });
    assert.equal(getRes.status, 403);
    assert.equal(getRes.body.error, 'cross_site_not_allowed');

    const postRes = await rawRequest(server.port, {
      method: 'POST',
      pathname: '/v1/input/events',
      headers: {
        host: `127.0.0.1:${server.port}`,
        'sec-fetch-site': fetchSite,
        'content-type': 'application/json'
      },
      body: canaryEvent
    });
    assert.equal(postRes.status, 403);
    assert.equal(postRes.body.error, 'cross_site_not_allowed');
  }

  // Proxy forwarding headers rejected on GET and POST
  for (const [headerName, headerValue] of [
    ['x-forwarded-for', '203.0.113.10'],
    ['forwarded', 'for=203.0.113.10'],
    ['x-real-ip', '203.0.113.10']
  ]) {
    const getRes = await rawRequest(server.port, {
      pathname: '/v1/input/events',
      headers: { host: `127.0.0.1:${server.port}`, [headerName]: headerValue }
    });
    assert.equal(getRes.status, 403);
    assert.equal(getRes.body.error, 'forwarded_not_allowed');

    const postRes = await rawRequest(server.port, {
      method: 'POST',
      pathname: '/v1/input/events',
      headers: {
        host: `127.0.0.1:${server.port}`,
        [headerName]: headerValue,
        'content-type': 'application/json'
      },
      body: canaryEvent
    });
    assert.equal(postRes.status, 403);
    assert.equal(postRes.body.error, 'forwarded_not_allowed');
  }

  // /health remains accessible
  const health = await rawRequest(server.port, {
    pathname: '/health',
    headers: { host: `untrusted.example:${server.port}` }
  });
  assert.equal(health.status, 200);
  assert.equal(health.body.ok, true);

  // Valid loopback Host variants (including forwarded loopback ports) and Sec-Fetch-Site none/same-origin are accepted; no canary rows were inserted
  const forwardedPort = server.port === 65535 ? 65534 : server.port + 1;
  for (const host of [`127.0.0.1:${server.port}`, `127.0.0.1:${forwardedPort}`, `localhost:${server.port}`, `[::1]:${server.port}`, '127.0.0.1']) {
    for (const fetchSite of ['none', 'same-origin']) {
      const ok = await rawRequest(server.port, {
        pathname: '/v1/input/events',
        headers: { host, 'sec-fetch-site': fetchSite }
      });
      assert.equal(ok.status, 200);
      assert.deepEqual(ok.body.events, []);
    }
  }
});

test('POST routes require application/json media type and accept charset parameters', async t => {
  const server = await createTestServer();
  t.after(server.close);

  const payload = JSON.stringify({
    event_id: 'media-type-01',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    occurred_at: '2026-12-22T00:00:00Z',
    payload: { input: 'jizhu', candidate: '机杼' }
  });

  for (const contentType of ['text/plain', 'text/plain; charset=utf-8', 'application/x-www-form-urlencoded', undefined]) {
    const headers = { host: `127.0.0.1:${server.port}` };
    if (contentType !== undefined) headers['content-type'] = contentType;
    const res = await rawRequest(server.port, {
      method: 'POST',
      pathname: '/v1/input/events',
      headers,
      body: payload
    });
    assert.equal(res.status, 415);
    assert.equal(res.body.error, 'unsupported_media_type');
  }

  // Native client Content-Type with charset parameter succeeds
  const accepted = await rawRequest(server.port, {
    method: 'POST',
    pathname: '/v1/input/events',
    headers: {
      host: `127.0.0.1:${server.port}`,
      'content-type': 'application/json; charset=utf-8'
    },
    body: payload
  });
  assert.equal(accepted.status, 201);
  assert.equal(accepted.body.event_id, 'media-type-01');
});

test('authenticated server allows non-loopback Host and proxy headers while enforcing JSON media type', async t => {
  const token = crypto.randomUUID();
  const server = await createTestServer(token);
  t.after(server.close);

  const getRes = await rawRequest(server.port, {
    pathname: '/v1/input/events',
    headers: {
      host: 'jizhu.example.com',
      'x-forwarded-for': '203.0.113.10',
      authorization: `Bearer ${token}`
    }
  });
  assert.equal(getRes.status, 200);
  assert.deepEqual(getRes.body.events, []);

  const payload = JSON.stringify({
    event_id: 'remote-event-01',
    event_type: 'candidate_accepted',
    device_id: 'android-01',
    occurred_at: '2026-12-22T00:00:00Z',
    payload: { input: 'jizhu', candidate: '机杼' }
  });

  const wrongType = await rawRequest(server.port, {
    method: 'POST',
    pathname: '/v1/input/events',
    headers: {
      host: 'jizhu.example.com',
      authorization: `Bearer ${token}`,
      'content-type': 'text/plain'
    },
    body: payload
  });
  assert.equal(wrongType.status, 415);

  const created = await rawRequest(server.port, {
    method: 'POST',
    pathname: '/v1/input/events',
    headers: {
      host: 'jizhu.example.com',
      'x-forwarded-for': '203.0.113.10',
      authorization: `Bearer ${token}`,
      'content-type': 'application/json; charset=utf-8'
    },
    body: payload
  });
  assert.equal(created.status, 201);
  assert.equal(created.body.event_id, 'remote-event-01');
});

test('HTTP API keeps voice session ended_at_ms monotonic across out-of-order and idempotent session_completed replays', async t => {
  const server = await createTestServer();
  t.after(server.close);
  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');

  // Out-of-order replay: T0+9000 followed by late T0+3000
  const oooSession = await requestJson(server.baseUrl, '/v1/input/voice-sessions', {
    method: 'POST',
    body: JSON.stringify({
      session_id: 'http-voice-ooo',
      device_id: 'windows-01',
      started_at_ms: baseMs
    })
  });
  assert.equal(oooSession.status, 201);

  const lateRes = await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-ooo/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'http-ve-ooo-late',
      event_type: 'session_completed',
      occurred_at_ms: baseMs + 9000
    })
  });
  assert.equal(lateRes.status, 201);

  const earlyRes = await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-ooo/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'http-ve-ooo-early',
      event_type: 'session_completed',
      occurred_at_ms: baseMs + 3000
    })
  });
  assert.equal(earlyRes.status, 201);

  const oooState = await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-ooo');
  assert.equal(oooState.status, 200);
  assert.equal(oooState.body.status, 'completed');
  assert.equal(oooState.body.ended_at_ms, baseMs + 9000);

  // Idempotent retry returns HTTP 200 and preserves ended_at_ms
  const retryRes = await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-ooo/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'http-ve-ooo-early',
      event_type: 'session_completed',
      occurred_at_ms: baseMs + 3000
    })
  });
  assert.equal(retryRes.status, 200);
  assert.equal(retryRes.body.event_id, 'http-ve-ooo-early');

  const oooStateAfterRetry = await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-ooo');
  assert.equal(oooStateAfterRetry.status, 200);
  assert.equal(oooStateAfterRetry.body.ended_at_ms, baseMs + 9000);

  // In-order replay: T0+3000 followed by T0+9000 advances ended_at_ms
  const inOrderSession = await requestJson(server.baseUrl, '/v1/input/voice-sessions', {
    method: 'POST',
    body: JSON.stringify({
      session_id: 'http-voice-in-order',
      device_id: 'windows-01',
      started_at_ms: baseMs
    })
  });
  assert.equal(inOrderSession.status, 201);

  assert.equal((await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-in-order/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'http-ve-io-early',
      event_type: 'session_completed',
      occurred_at_ms: baseMs + 3000
    })
  })).status, 201);

  assert.equal((await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-in-order/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'http-ve-io-late',
      event_type: 'session_completed',
      occurred_at_ms: baseMs + 9000
    })
  })).status, 201);

  const inOrderState = await requestJson(server.baseUrl, '/v1/input/voice-sessions/http-voice-in-order');
  assert.equal(inOrderState.status, 200);
  assert.equal(inOrderState.body.status, 'completed');
  assert.equal(inOrderState.body.ended_at_ms, baseMs + 9000);
});

test('HTTP API rejects conflicting paired timestamps and non-numeric half_life_days with 400 without persisting', async t => {
  const server = await createTestServer();
  t.after(server.close);
  const iso = '2026-12-20T12:30:15.220Z';
  const ms = Date.parse(iso);

  // Matching paired timestamps succeed
  const okEvent = await requestJson(server.baseUrl, '/v1/input/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'paired-http-event-ok',
      event_type: 'candidate_accepted',
      device_id: 'dev-1',
      occurred_at: iso,
      occurred_at_ms: ms,
      payload: { candidate: '机杼' }
    })
  });
  assert.equal(okEvent.status, 201);

  // Conflicting occurred_at / occurred_at_ms on /v1/input/events -> 400
  const badEvent = await requestJson(server.baseUrl, '/v1/input/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'paired-http-event-bad',
      event_type: 'candidate_accepted',
      device_id: 'dev-1',
      occurred_at: iso,
      occurred_at_ms: ms + 1
    })
  });
  assert.equal(badEvent.status, 400);
  const listedEvents = await requestJson(server.baseUrl, '/v1/input/events');
  assert.equal(listedEvents.body.events.length, 1);

  // Conflicting started_at / started_at_ms on /v1/input/voice-sessions -> 400
  const badSession = await requestJson(server.baseUrl, '/v1/input/voice-sessions', {
    method: 'POST',
    body: JSON.stringify({
      session_id: 'paired-http-voice-bad',
      device_id: 'dev-1',
      started_at: iso,
      started_at_ms: ms + 100
    })
  });
  assert.equal(badSession.status, 400);
  assert.equal((await requestJson(server.baseUrl, '/v1/input/voice-sessions/paired-http-voice-bad')).status, 404);

  // Create valid voice session with matching paired timestamps
  const okSession = await requestJson(server.baseUrl, '/v1/input/voice-sessions', {
    method: 'POST',
    body: JSON.stringify({
      session_id: 'paired-http-voice-ok',
      device_id: 'dev-1',
      started_at: iso,
      started_at_ms: ms
    })
  });
  assert.equal(okSession.status, 201);

  // Conflicting occurred_at / occurred_at_ms on /v1/input/voice-sessions/:id/events -> 400
  const badVoiceEvent = await requestJson(server.baseUrl, '/v1/input/voice-sessions/paired-http-voice-ok/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'paired-http-ve-bad',
      event_type: 'user_correction',
      occurred_at: iso,
      occurred_at_ms: ms + 50,
      final_text: '记住',
      corrected_text: '机杼'
    })
  });
  assert.equal(badVoiceEvent.status, 400);
  const listedVoiceEvents = await requestJson(server.baseUrl, '/v1/input/voice-sessions/paired-http-voice-ok/events');
  assert.equal(listedVoiceEvents.body.events.length, 0);

  // Matching voice event succeeds
  const okVoiceEvent = await requestJson(server.baseUrl, '/v1/input/voice-sessions/paired-http-voice-ok/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'paired-http-ve-ok',
      event_type: 'user_correction',
      occurred_at: iso,
      occurred_at_ms: ms,
      final_text: '记住',
      corrected_text: '机杼'
    })
  });
  assert.equal(okVoiceEvent.status, 201);

  // Conflicting as_of / as_of_ms on /v1/input/training/samples -> 400
  const badTraining = await requestJson(server.baseUrl, '/v1/input/training/samples', {
    method: 'POST',
    body: JSON.stringify({
      dataset_version: 'http-ds-conflict',
      as_of: iso,
      as_of_ms: ms + 99_999
    })
  });
  assert.equal(badTraining.status, 400);

  // Non-numeric and out-of-range half_life_days -> 400 without persisting
  for (const invalidHalfLife of [true, false, [7], '7', 0, -1]) {
    const res = await requestJson(server.baseUrl, '/v1/input/training/samples', {
      method: 'POST',
      body: JSON.stringify({
        dataset_version: `http-ds-bad-hl-${JSON.stringify(invalidHalfLife)}`,
        as_of_ms: ms,
        half_life_days: invalidHalfLife
      })
    });
    assert.equal(res.status, 400);
  }

  // Matching as_of / as_of_ms succeeds
  const okTraining = await requestJson(server.baseUrl, '/v1/input/training/samples', {
    method: 'POST',
    body: JSON.stringify({
      dataset_version: 'http-ds-ok',
      as_of: iso,
      as_of_ms: ms,
      half_life_days: 30
    })
  });
  assert.equal(okTraining.status, 201);
  assert.equal(okTraining.body.inserted, 1);

  // Existing dataset_version with conflicting as_of / as_of_ms returns 400 (not 409)
  const conflictExisting = await requestJson(server.baseUrl, '/v1/input/training/samples', {
    method: 'POST',
    body: JSON.stringify({
      dataset_version: 'http-ds-ok',
      as_of: iso,
      as_of_ms: ms + 1
    })
  });
  assert.equal(conflictExisting.status, 400);

  // Only the valid dataset was persisted
  const overview = await requestJson(server.baseUrl, '/v1/osmat/overview');
  assert.deepEqual(
    overview.body.training_datasets.map(d => d.dataset_version),
    ['http-ds-ok']
  );
});

test('read-only GET endpoints parse integer millisecond and ISO 8601 from/to query parameters', async t => {
  const server = await createTestServer();
  t.after(server.close);

  const rangeFromMs = 1796889600000; // 2026-12-10T08:00:00.000Z
  const rangeEventMs = 1797000000000;
  const rangeToMs = 1797840000000; // 2026-12-21T08:00:00.000Z
  const epochEarlyMs = 5000;

  // Insert an early-epoch input event (occurred_at_ms = 5000) and an in-range input event
  for (const [id, occurredAtMs, candidate] of [
    ['ms-early-01', epochEarlyMs, '早期'],
    ['ms-range-01', rangeEventMs, '机杼']
  ]) {
    const res = await requestJson(server.baseUrl, '/v1/input/events', {
      method: 'POST',
      body: JSON.stringify({
        event_id: id,
        event_type: 'candidate_accepted',
        device_id: 'dev-ms',
        app_id: 'editor',
        language: 'zh-CN',
        occurred_at_ms: occurredAtMs,
        payload: { input: 'jizhu', candidate }
      })
    });
    assert.equal(res.status, 201);
  }

  // Create voice session and insert early + in-range voice events
  const session = await requestJson(server.baseUrl, '/v1/input/voice-sessions', {
    method: 'POST',
    body: JSON.stringify({
      session_id: 'ms-voice-01',
      device_id: 'dev-ms',
      app_id: 'editor',
      language: 'zh-CN',
      started_at_ms: epochEarlyMs,
      model_id: 'vosk-zh',
      model_version: '1.0'
    })
  });
  assert.equal(session.status, 201);

  for (const [id, occurredAtMs] of [
    ['ms-voice-ev-early', epochEarlyMs],
    ['ms-voice-ev-range', rangeEventMs]
  ]) {
    const res = await requestJson(server.baseUrl, '/v1/input/voice-sessions/ms-voice-01/events', {
      method: 'POST',
      body: JSON.stringify({
        event_id: id,
        event_type: 'final_result',
        occurred_at_ms: occurredAtMs,
        final_text: '测试文本'
      })
    });
    assert.equal(res.status, 201);
  }

  // 1. Epoch millisecond range (?from=1796889600000&to=1797840000000) across all 5 endpoints
  const msRange = `?from=${rangeFromMs}&to=${rangeToMs}`;

  const overviewMs = await requestJson(server.baseUrl, `/v1/osmat/overview${msRange}`);
  assert.equal(overviewMs.status, 200);
  assert.equal(overviewMs.body.from_ms, rangeFromMs);
  assert.equal(overviewMs.body.to_ms, rangeToMs);
  assert.equal(overviewMs.body.statistics.input.candidate_accepted_count, 1);

  const statsMs = await requestJson(server.baseUrl, `/v1/input/statistics${msRange}`);
  assert.equal(statsMs.status, 200);
  assert.equal(statsMs.body.from_ms, rangeFromMs);
  assert.equal(statsMs.body.to_ms, rangeToMs);
  assert.equal(statsMs.body.input.candidate_accepted_count, 1);

  const eventsMs = await requestJson(server.baseUrl, `/v1/input/events${msRange}`);
  assert.equal(eventsMs.status, 200);
  assert.equal(eventsMs.body.events.length, 1);
  assert.equal(eventsMs.body.events[0].event_id, 'ms-range-01');

  const voiceEventsMs = await requestJson(server.baseUrl, `/v1/input/voice-sessions/ms-voice-01/events${msRange}`);
  assert.equal(voiceEventsMs.status, 200);
  assert.equal(voiceEventsMs.body.events.length, 1);
  assert.equal(voiceEventsMs.body.events[0].event_id, 'ms-voice-ev-range');

  const selectionsMs = await requestJson(server.baseUrl, `/v1/input/training/selections${msRange}`);
  assert.equal(selectionsMs.status, 200);
  assert.equal(selectionsMs.body.as_of_ms, rangeToMs);
  assert.equal(selectionsMs.body.samples.length, 1);
  assert.equal(selectionsMs.body.samples[0].event_id, 'ms-range-01');

  // 2. ?from=0 must mean epoch 0 (not 2000-01-01), matching occurred_at_ms=5000
  const zeroRange = '?from=0&to=10000';

  const overviewZero = await requestJson(server.baseUrl, `/v1/osmat/overview${zeroRange}`);
  assert.equal(overviewZero.status, 200);
  assert.equal(overviewZero.body.from_ms, 0);
  assert.equal(overviewZero.body.to_ms, 10000);
  assert.equal(overviewZero.body.statistics.input.candidate_accepted_count, 1);

  const statsZero = await requestJson(server.baseUrl, `/v1/input/statistics${zeroRange}`);
  assert.equal(statsZero.status, 200);
  assert.equal(statsZero.body.from_ms, 0);
  assert.equal(statsZero.body.input.candidate_accepted_count, 1);

  const eventsZero = await requestJson(server.baseUrl, `/v1/input/events${zeroRange}`);
  assert.equal(eventsZero.status, 200);
  assert.equal(eventsZero.body.events.length, 1);
  assert.equal(eventsZero.body.events[0].event_id, 'ms-early-01');

  const voiceEventsZero = await requestJson(server.baseUrl, `/v1/input/voice-sessions/ms-voice-01/events${zeroRange}`);
  assert.equal(voiceEventsZero.status, 200);
  assert.equal(voiceEventsZero.body.events.length, 1);
  assert.equal(voiceEventsZero.body.events[0].event_id, 'ms-voice-ev-early');

  const selectionsZero = await requestJson(server.baseUrl, `/v1/input/training/selections${zeroRange}`);
  assert.equal(selectionsZero.status, 200);
  assert.equal(selectionsZero.body.as_of_ms, 10000);
  assert.equal(selectionsZero.body.samples.length, 1);
  assert.equal(selectionsZero.body.samples[0].event_id, 'ms-early-01');

  // 3. Whitespace-padded, negative, and empty/whitespace query parameters
  const padded = await requestJson(server.baseUrl, '/v1/input/statistics?from=%200%20&to=%2010000%20');
  assert.equal(padded.status, 200);
  assert.equal(padded.body.from_ms, 0);
  assert.equal(padded.body.to_ms, 10000);
  assert.equal(padded.body.input.candidate_accepted_count, 1);

  const negative = await requestJson(server.baseUrl, '/v1/input/statistics?from=-1000&to=10000');
  assert.equal(negative.status, 200);
  assert.equal(negative.body.from_ms, -1000);
  assert.equal(negative.body.input.candidate_accepted_count, 1);

  const emptyParams = await requestJson(server.baseUrl, '/v1/input/statistics?from=&to=%20%20');
  assert.equal(emptyParams.status, 200);
  assert.equal(emptyParams.body.from_ms, 0);
  assert.ok(emptyParams.body.to_ms > 1_000_000_000_000);

  // 4. ISO 8601 strings remain supported
  const isoRange = `?from=${encodeURIComponent('2026-12-10T08:00:00.000Z')}&to=${encodeURIComponent('2026-12-21T08:00:00.000Z')}`;
  const overviewIso = await requestJson(server.baseUrl, `/v1/osmat/overview${isoRange}`);
  assert.equal(overviewIso.status, 200);
  assert.equal(overviewIso.body.from_ms, rangeFromMs);
  assert.equal(overviewIso.body.to_ms, rangeToMs);
  assert.equal(overviewIso.body.statistics.input.candidate_accepted_count, 1);

  // 5. Invalid timestamp strings and non-safe/out-of-range integers return HTTP 400
  const endpoints = [
    '/v1/osmat/overview',
    '/v1/input/statistics',
    '/v1/input/events',
    '/v1/input/voice-sessions/ms-voice-01/events',
    '/v1/input/training/selections'
  ];
  for (const invalid of ['not-a-date', '1e12', '123.45', '9007199254740992', '99999999999999999999999', '8640000000000001']) {
    for (const endpoint of endpoints) {
      const badFrom = await requestJson(server.baseUrl, `${endpoint}?from=${encodeURIComponent(invalid)}`);
      assert.equal(badFrom.status, 400, `${endpoint}?from=${invalid} should return 400`);
      const badTo = await requestJson(server.baseUrl, `${endpoint}?to=${encodeURIComponent(invalid)}`);
      assert.equal(badTo.status, 400, `${endpoint}?to=${invalid} should return 400`);
    }
  }
});

function parseCssBlocks(css) {
  const rules = [];
  const media = new Map();
  let index = 0;

  function skipSpace() {
    while (index < css.length) {
      if (/\s/.test(css[index])) {
        index += 1;
      } else if (css.startsWith('/*', index)) {
        const end = css.indexOf('*/', index + 2);
        index = end === -1 ? css.length : end + 2;
      } else {
        break;
      }
    }
  }

  function readBlock() {
    let depth = 1;
    const start = index;
    while (index < css.length && depth > 0) {
      if (css[index] === '{') depth += 1;
      else if (css[index] === '}') depth -= 1;
      index += 1;
    }
    return css.slice(start, index - 1);
  }

  function parseDeclarations(body) {
    const declarations = new Map();
    for (const part of body.split(';')) {
      const colon = part.indexOf(':');
      if (colon === -1) continue;
      const property = part.slice(0, colon).trim().toLowerCase();
      const value = part.slice(colon + 1).trim();
      if (property && value) declarations.set(property, value);
    }
    return declarations;
  }

  while (index < css.length) {
    skipSpace();
    if (index >= css.length) break;
    const brace = css.indexOf('{', index);
    if (brace === -1) break;
    const prelude = css.slice(index, brace).trim();
    index = brace + 1;
    const body = readBlock();
    if (prelude.startsWith('@media')) {
      const condition = prelude.slice('@media'.length).trim();
      media.set(condition, parseCssBlocks(body).rules);
    } else {
      rules.push({ selector: prelude, declarations: parseDeclarations(body) });
    }
  }

  return { rules, media };
}

function resolveCssValue(value, tokens) {
  if (!value) return value;
  return value.replace(/var\(\s*(--[a-z0-9-]+)\s*\)/gi, (_, name) => {
    assert.ok(tokens.has(name), `CSS token ${name} must be defined in :root`);
    return tokens.get(name);
  });
}

function contrastRatio(firstColor, secondColor) {
  const named = new Map([['white', '#ffffff'], ['black', '#000000']]);
  const toRgb = color => {
    const normalized = (named.get(color.toLowerCase()) ?? color).trim().toLowerCase();
    assert.match(normalized, /^#[0-9a-f]{6}$/, `expected 6-digit hex color, got ${color}`);
    return [0, 2, 4].map(offset => parseInt(normalized.slice(1 + offset, 3 + offset), 16) / 255);
  };
  const luminance = color => {
    const [r, g, b] = toRgb(color).map(c => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4));
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  };
  const l1 = luminance(firstColor);
  const l2 = luminance(secondColor);
  return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
}

test('manage.css meets WCAG 2.2 SC 1.4.11 contrast for switches, token input, focus outlines, and forced-colors', async t => {
  const server = await createTestServer();
  t.after(server.close);

  const response = await fetch(`${server.baseUrl}/manage.css`);
  assert.equal(response.status, 200);
  assert.match(response.headers.get('content-type') ?? '', /^text\/css\b/i);
  const css = await response.text();

  const parsed = parseCssBlocks(css);
  const findRule = (rules, selector) => {
    const rule = rules.find(entry => entry.selector === selector);
    assert.ok(rule, `expected CSS rule for selector "${selector}"`);
    return rule.declarations;
  };

  const root = findRule(parsed.rules, ':root');
  const tokens = new Map([...root.entries()].filter(([key]) => key.startsWith('--')));
  assert.equal(tokens.get('--rule'), '#c6b4a4');
  assert.equal(tokens.get('--control-border'), '#8a7868');
  assert.equal(tokens.get('--switch-off'), '#87796d');
  assert.equal(tokens.get('--accent'), '#865d24');

  const pageBg = resolveCssValue(root.get('background'), tokens);
  const textColor = resolveCssValue(root.get('color'), tokens);

  const switchRule = findRule(parsed.rules, 'input[role=switch]');
  const switchThumbRule = findRule(parsed.rules, 'input[role=switch]::before');
  const switchCheckedRule = findRule(parsed.rules, 'input[role=switch]:checked');
  assert.equal(switchRule.get('background'), 'var(--switch-off)');
  assert.equal(switchCheckedRule.get('background'), 'var(--accent)');

  const switchOffBg = resolveCssValue(switchRule.get('background'), tokens);
  const switchOnBg = resolveCssValue(switchCheckedRule.get('background'), tokens);
  const switchThumbBg = resolveCssValue(switchThumbRule.get('background'), tokens);

  assert.ok(contrastRatio(switchOffBg, pageBg) >= 3, 'unchecked switch track vs page background must be >= 3:1');
  assert.ok(contrastRatio(switchOffBg, switchThumbBg) >= 3, 'unchecked switch track vs thumb must be >= 3:1');
  assert.ok(contrastRatio(switchOnBg, pageBg) >= 3, 'checked switch track vs page background must be >= 3:1');
  assert.ok(contrastRatio(switchOnBg, switchThumbBg) >= 3, 'checked switch track vs thumb must be >= 3:1');

  const tokenRule = findRule(parsed.rules, '#token');
  assert.equal(tokenRule.get('border'), '1px solid var(--control-border)');
  assert.equal(tokenRule.get('background'), '#ffffff');
  const tokenBorderColor = resolveCssValue(tokenRule.get('border').split(/\s+/).at(-1), tokens);
  const tokenBg = resolveCssValue(tokenRule.get('background'), tokens);

  assert.ok(contrastRatio(tokenBorderColor, pageBg) >= 3, '#token border vs page background must be >= 3:1');
  assert.ok(contrastRatio(tokenBorderColor, tokenBg) >= 3, '#token border vs input fill must be >= 3:1');
  assert.ok(contrastRatio(textColor, tokenBg) >= 4.5, '#token text vs input fill must be >= 4.5:1');

  const focusRule = findRule(parsed.rules, 'input:focus-visible, button:focus-visible');
  assert.equal(focusRule.get('outline'), '2px solid var(--accent)');
  const focusColor = resolveCssValue(focusRule.get('outline').split(/\s+/).at(-1), tokens);
  assert.ok(contrastRatio(focusColor, pageBg) >= 3, 'focus outline vs page background must be >= 3:1');

  const forcedColorsRules = parsed.media.get('(forced-colors: active)');
  assert.ok(forcedColorsRules, 'expected @media (forced-colors: active) fallback block');
  const fcSwitch = findRule(forcedColorsRules, 'input[role=switch]');
  const fcThumb = findRule(forcedColorsRules, 'input[role=switch]::before');
  const fcThumbChecked = findRule(forcedColorsRules, 'input[role=switch]:checked::before');
  assert.equal(fcSwitch.get('border'), '1px solid ButtonText');
  assert.equal(fcThumb.get('background'), 'ButtonText');
  assert.equal(fcThumbChecked.get('background'), 'SelectedItem');
});

test('POST /v1/input/events commits input_events and habit_devices atomically, preserves idempotent contact, rolls back 409, and skips long device_id', async t => {
  const server = await createTestServer();
  t.after(server.close);
  const { database } = server;
  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');

  // 1. Successful ingest commits both input_events (with rollup) and habit_devices together
  const eventInput = {
    event_id: 'tx-event-01',
    event_type: 'candidate_accepted',
    device_id: 'tx-dev-01',
    occurred_at_ms: baseMs,
    payload: { input: 'jizhu', candidate: '机杼', kind: 'completion' }
  };
  const created = await requestJson(server.baseUrl, '/v1/input/events', {
    method: 'POST',
    body: JSON.stringify(eventInput)
  });
  assert.equal(created.status, 201);
  assert.equal(created.body.event_id, 'tx-event-01');
  assert.equal(database.prepare('SELECT COUNT(*) AS count FROM input_events WHERE event_id = ?').get('tx-event-01').count, 1);
  const deviceAfterCreate = database.prepare('SELECT device_id, last_seen_ms, enabled FROM habit_devices WHERE device_id = ?').get('tx-dev-01');
  assert.ok(deviceAfterCreate);
  assert.equal(deviceAfterCreate.enabled, 1);
  assert.equal(database.prepare('SELECT event_count FROM input_daily_rollups WHERE day_key = ?').get(Math.floor(baseMs / 86_400_000)).event_count, 1);

  // 2. Idempotent duplicate returns 200 and still runs dream.contact to refresh last_seen_ms
  database.prepare('UPDATE habit_devices SET last_seen_ms = 1 WHERE device_id = ?').run('tx-dev-01');
  const retry = await requestJson(server.baseUrl, '/v1/input/events', {
    method: 'POST',
    body: JSON.stringify(eventInput)
  });
  assert.equal(retry.status, 200);
  assert.equal(retry.body.event_id, 'tx-event-01');
  const deviceAfterRetry = database.prepare('SELECT last_seen_ms FROM habit_devices WHERE device_id = ?').get('tx-dev-01');
  assert.ok(deviceAfterRetry.last_seen_ms > 1, 'expected idempotent retry to still call dream.contact');
  assert.equal(database.prepare('SELECT COUNT(*) AS count FROM input_events WHERE event_id = ?').get('tx-event-01').count, 1);

  // 3. Conflicting event (409) rolls back cleanly without updating habit_devices or leaving an open transaction
  database.prepare('UPDATE habit_devices SET last_seen_ms = 1 WHERE device_id = ?').run('tx-dev-01');
  const conflictRes = await requestJson(server.baseUrl, '/v1/input/events', {
    method: 'POST',
    body: JSON.stringify({ ...eventInput, payload: { input: 'jizhu', candidate: '灵犀' } })
  });
  assert.equal(conflictRes.status, 409);
  assert.equal(database.prepare('SELECT last_seen_ms FROM habit_devices WHERE device_id = ?').get('tx-dev-01').last_seen_ms, 1);

  // 4. Atomicity: failure in habit_devices rolls back the input_events insert and daily rollup trigger
  database.exec(`
    CREATE TRIGGER fail_habit_devices_insert
    BEFORE INSERT ON habit_devices
    WHEN NEW.device_id = 'tx-dev-atomic-fail'
    BEGIN
      SELECT RAISE(ABORT, 'simulated habit_devices failure');
    END;
  `);
  const failedAtomic = await requestJson(server.baseUrl, '/v1/input/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'tx-event-atomic-fail',
      event_type: 'candidate_accepted',
      device_id: 'tx-dev-atomic-fail',
      occurred_at_ms: baseMs + 1000,
      payload: { input: 'jizhu', candidate: '机杼' }
    })
  });
  assert.equal(failedAtomic.status, 500);
  assert.equal(database.prepare('SELECT 1 FROM input_events WHERE event_id = ?').get('tx-event-atomic-fail'), undefined);
  assert.equal(database.prepare('SELECT 1 FROM habit_devices WHERE device_id = ?').get('tx-dev-atomic-fail'), undefined);
  assert.equal(database.prepare('SELECT event_count FROM input_daily_rollups WHERE day_key = ?').get(Math.floor(baseMs / 86_400_000)).event_count, 1);

  // 5. device_id with length > 256 (or whitespace-only) persists input_events while skipping dream.contact
  const longDeviceId = 'd'.repeat(257);
  const longDeviceRes = await requestJson(server.baseUrl, '/v1/input/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'tx-event-long-device',
      event_type: 'candidate_accepted',
      device_id: longDeviceId,
      occurred_at_ms: baseMs + 2000,
      payload: { input: 'jizhu', candidate: '机杼' }
    })
  });
  assert.equal(longDeviceRes.status, 201);
  assert.equal(database.prepare('SELECT COUNT(*) AS count FROM input_events WHERE event_id = ?').get('tx-event-long-device').count, 1);
  assert.equal(database.prepare('SELECT 1 FROM habit_devices WHERE device_id = ?').get(longDeviceId), undefined);

  const blankDeviceRes = await requestJson(server.baseUrl, '/v1/input/events', {
    method: 'POST',
    body: JSON.stringify({
      event_id: 'tx-event-blank-device',
      event_type: 'candidate_accepted',
      device_id: '   ',
      occurred_at_ms: baseMs + 3000,
      payload: { input: 'jizhu', candidate: '机杼' }
    })
  });
  assert.equal(blankDeviceRes.status, 201);
  assert.equal(database.prepare('SELECT COUNT(*) AS count FROM input_events WHERE event_id = ?').get('tx-event-blank-device').count, 1);
  assert.equal(database.prepare('SELECT 1 FROM habit_devices WHERE device_id = ?').get('   '), undefined);
});

test('dream device identity ingests client hints without overwriting custom names, validates rename/clear, removes devices preserving history, and re-registers cleanly', async t => {
  const token = crypto.randomUUID();
  const server = await createTestServer(token);
  t.after(server.close);
  const { database } = server;
  const authHeaders = { authorization: 'Bearer ' + token, 'content-type': 'application/json' };
  const call = (pathname, data, headers = authHeaders) => requestJson(server.baseUrl, '/v1/input/' + pathname, {
    headers,
    method: data !== undefined ? 'POST' : 'GET',
    body: data !== undefined ? JSON.stringify(data) : undefined
  });

  const androidId = '550e8400-e29b-41d4-a716-446655440000';
  const voiceGuid = '{12345678-1234-1234-1234-123456789abc}';
  const legacyId = 'windows-legacy01';
  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');

  // 1. Habits download with platform & default device_name hints registers device.
  const dl1 = await call(`habits?device_id=${encodeURIComponent(androidId)}&platform=Android&device_name=${encodeURIComponent('Pixel 9')}`);
  assert.equal(dl1.status, 200);

  // 2. Input event from legacy client without platform/display_name stays backward compatible.
  const evLegacy = await call('events', {
    event_id: 'dev-ev-legacy',
    event_type: 'candidate_accepted',
    device_id: legacyId,
    occurred_at_ms: baseMs,
    payload: { input: 'jizhu', candidate: '机杼' }
  });
  assert.equal(evLegacy.status, 201);

  // 3. Input event from Android device with platform hint + voice session from Windows bare GUID.
  const evAndroid = await call('events', {
    event_id: 'dev-ev-android',
    event_type: 'candidate_accepted',
    device_id: androidId,
    platform: 'android',
    occurred_at_ms: baseMs + 1000,
    payload: { input: 'jizhu', candidate: '机杼' }
  });
  assert.equal(evAndroid.status, 201);

  const voiceSession = await call('voice-sessions', {
    session_id: 'dev-voice-01',
    device_id: voiceGuid,
    platform: 'windows',
    started_at_ms: baseMs + 2000,
    model_id: 'vosk-zh'
  });
  assert.equal(voiceSession.status, 201);

  const overview1 = await call('dream');
  assert.equal(overview1.status, 200);
  const byId = list => new Map(list.map(d => [d.device_id, d]));
  const map1 = byId(overview1.body.devices);
  assert.equal(map1.get(androidId).platform, 'android');
  assert.equal(map1.get(androidId).display_name, 'Pixel 9');
  assert.equal(map1.get(legacyId).platform, null);
  assert.equal(map1.get(legacyId).display_name, null);
  assert.equal(map1.get(voiceGuid).platform, 'windows');
  assert.equal(map1.get(voiceGuid).display_name, null);

  // 4. Rename requires authentication (401 without token).
  const unauthRename = await call('dream/devices/rename', { device_id: androidId, display_name: 'Hacked' }, { 'content-type': 'application/json' });
  assert.equal(unauthRename.status, 401);
  const unauthRemove = await call('dream/devices/remove', { device_id: androidId }, { 'content-type': 'application/json' });
  assert.equal(unauthRemove.status, 401);

  // 5. Validation rejects control characters, >64 chars, non-strings, and unknown device IDs.
  assert.equal((await call('dream/devices/rename', { device_id: androidId, display_name: 'a'.repeat(65) })).status, 400);
  assert.equal((await call('dream/devices/rename', { device_id: androidId, display_name: 'Bad\nName' })).status, 400);
  assert.equal((await call('dream/devices/rename', { device_id: androidId, display_name: 'Bad\u0000Name' })).status, 400);
  assert.equal((await call('dream/devices/rename', { device_id: androidId, display_name: 'Bad\u001bName' })).status, 400);
  assert.equal((await call('dream/devices/rename', { device_id: androidId, display_name: 123 })).status, 400);
  assert.equal((await call('dream/devices/rename', { device_id: 'missing-device', display_name: 'Valid' })).status, 404);
  assert.equal((await call('dream/devices/remove', { device_id: 'missing-device' })).status, 404);

  // 6. Valid rename (including 64 trimmed chars) persists and is NOT overwritten by later client hints.
  const exact64 = ' ' + 'a'.repeat(64) + ' ';
  const renamed64 = await call('dream/devices/rename', { device_id: androidId, display_name: exact64 });
  assert.equal(renamed64.status, 200);
  assert.equal(byId(renamed64.body.devices).get(androidId).display_name, 'a'.repeat(64));

  const renamed = await call('dream/devices/rename', { device_id: androidId, display_name: '  我的主力机  ' });
  assert.equal(renamed.status, 200);
  assert.equal(byId(renamed.body.devices).get(androidId).display_name, '我的主力机');

  await call(`habits?device_id=${encodeURIComponent(androidId)}&platform=android&device_name=${encodeURIComponent('Other Name')}`);
  const afterHint = await call('dream');
  assert.equal(byId(afterHint.body.devices).get(androidId).display_name, '我的主力机');

  // 7. Clearing display_name via empty string or null resets to null.
  const cleared = await call('dream/devices/rename', { device_id: androidId, display_name: '   ' });
  assert.equal(cleared.status, 200);
  assert.equal(byId(cleared.body.devices).get(androidId).display_name, null);

  // 8. Removing a device deletes only habit_devices row while keeping input_events and voice_sessions immutable.
  await call('dream/settings', { device_id: androidId, enabled: false });
  const removedAndroid = await call('dream/devices/remove', { device_id: androidId });
  assert.equal(removedAndroid.status, 200);
  assert.equal(byId(removedAndroid.body.devices).has(androidId), false);
  const removedVoice = await call('dream/devices/remove', { device_id: voiceGuid });
  assert.equal(removedVoice.status, 200);
  assert.equal(byId(removedVoice.body.devices).has(voiceGuid), false);

  assert.equal(database.prepare('SELECT COUNT(*) AS count FROM input_events WHERE device_id = ?').get(androidId).count, 1);
  assert.equal(database.prepare('SELECT COUNT(*) AS count FROM voice_sessions WHERE device_id = ?').get(voiceGuid).count, 1);

  // 9. Subsequent contact re-registers the removed device cleanly with default enabled = 1.
  await call(`habits?device_id=${encodeURIComponent(androidId)}&platform=android`);
  const afterRejoin = await call('dream');
  const rejoined = byId(afterRejoin.body.devices).get(androidId);
  assert.ok(rejoined);
  assert.equal(rejoined.enabled, 1);
  assert.equal(rejoined.platform, 'android');
  assert.equal(rejoined.display_name, null);
});

test('manage.css keeps .device svg visible below 480px', async t => {
  const server = await createTestServer();
  t.after(server.close);
  const response = await fetch(`${server.baseUrl}/manage.css`);
  assert.equal(response.status, 200);
  const css = await response.text();
  const parsed = parseCssBlocks(css);
  const narrowRules = parsed.media.get('(max-width: 480px)');
  assert.ok(narrowRules, 'expected @media (max-width: 480px) block');
  const svgRule = narrowRules.find(entry => entry.selector === '.device svg');
  assert.ok(svgRule, 'expected compact .device svg sizing under @media (max-width: 480px)');
  assert.notEqual(svgRule.declarations.get('display'), 'none');
});

test('POST /v1/input/events/batch ingests 50 events in one transaction, deduplicates, reports 409 conflict_id, enforces limit, and contacts each device once', async t => {
  const { baseUrl, database, close } = await createTestServer();
  const execLog = [];
  const origExec = database.exec.bind(database);
  database.exec = sql => {
    execLog.push(sql);
    return origExec(sql);
  };
  t.after(close);

  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');
  const makeEvent = (i, overrides = {}) => ({
    event_id: `batch-ev-${String(i).padStart(3, '0')}`,
    event_type: 'candidate_accepted',
    device_id: i % 2 === 0 ? 'android-batch-1' : 'windows-batch-2',
    platform: i % 2 === 0 ? 'android' : 'windows',
    app_id: 'editor',
    language: 'zh-CN',
    occurred_at_ms: baseMs + i * 1000,
    model_id: 'librime',
    model_version: 'v1',
    payload: { input: 'jizhu', candidate: '机杼', kind: 'pinyin', spelling: 'jizhu', ranker_version: 4 },
    ...overrides
  });

  // 1. Over-limit (51 events) and empty (0 events) rejected with HTTP 400.
  const overLimit = await requestJson(baseUrl, '/v1/input/events/batch', {
    method: 'POST',
    body: JSON.stringify({ events: Array.from({ length: 51 }, (_, i) => makeEvent(i)) })
  });
  assert.equal(overLimit.status, 400);

  const emptyBatch = await requestJson(baseUrl, '/v1/input/events/batch', {
    method: 'POST',
    body: JSON.stringify({ events: [] })
  });
  assert.equal(emptyBatch.status, 400);

  const notArray = await requestJson(baseUrl, '/v1/input/events/batch', {
    method: 'POST',
    body: JSON.stringify({ events: 'nope' })
  });
  assert.equal(notArray.status, 400);

  // 2. 50 valid events commit in exactly ONE BEGIN IMMEDIATE / COMMIT transaction.
  execLog.length = 0;
  const fifty = Array.from({ length: 50 }, (_, i) => makeEvent(i));
  const created = await requestJson(baseUrl, '/v1/input/events/batch', {
    method: 'POST',
    body: JSON.stringify({ events: fifty })
  });
  assert.equal(created.status, 201);
  assert.deepEqual(created.body.event_ids, fifty.map(e => e.event_id));
  assert.equal(created.body.events.length, 50);
  assert.equal(created.body.created, 50);
  assert.equal(created.body.deduplicated, 0);
  assert.deepEqual(execLog, ['BEGIN IMMEDIATE', 'COMMIT']);

  // Verify triggers updated daily rollups and selection_samples, and both devices were recorded.
  const stats = await requestJson(baseUrl, `/v1/input/statistics?from=${baseMs - 1000}&to=${baseMs + 100000}`);
  assert.equal(stats.status, 200);
  assert.equal(stats.body.input.candidate_accepted_count, 50);
  const selections = await requestJson(baseUrl, `/v1/input/training/selections?from=${baseMs - 1000}&to=${baseMs + 100000}&limit=100`);
  assert.equal(selections.status, 200);
  assert.equal(selections.body.samples.length, 50);
  const devices = database.prepare('SELECT device_id, platform FROM habit_devices ORDER BY device_id').all();
  assert.deepEqual(devices.map(d => [d.device_id, d.platform]), [
    ['android-batch-1', 'android'],
    ['windows-batch-2', 'windows']
  ]);

  // 3. Idempotent duplicate retry returns HTTP 200 with all acknowledged IDs.
  const retry = await requestJson(baseUrl, '/v1/input/events/batch', {
    method: 'POST',
    body: JSON.stringify({ events: fifty.slice(0, 5) })
  });
  assert.equal(retry.status, 200);
  assert.deepEqual(retry.body.event_ids, fifty.slice(0, 5).map(e => e.event_id));
  assert.equal(retry.body.created, 0);
  assert.equal(retry.body.deduplicated, 5);

  // 4. Conflict returns HTTP 409 identifying conflicting ID and rolls back the whole batch.
  execLog.length = 0;
  const conflictBatch = await requestJson(baseUrl, '/v1/input/events/batch', {
    method: 'POST',
    body: JSON.stringify({
      events: [
        makeEvent(99),
        makeEvent(0, { payload: { input: 'jizhu', candidate: '不同候选', kind: 'pinyin', spelling: 'jizhu', ranker_version: 4 } })
      ]
    })
  });
  assert.equal(conflictBatch.status, 409);
  assert.equal(conflictBatch.body.conflict_id, 'batch-ev-000');
  assert.match(conflictBatch.body.error, /batch-ev-000/);
  assert.deepEqual(execLog, ['BEGIN IMMEDIATE', 'ROLLBACK']);
  assert.equal(database.prepare('SELECT COUNT(*) AS c FROM input_events WHERE event_id = ?').get('batch-ev-099').c, 0);
  assert.equal(database.prepare('SELECT COUNT(*) AS c FROM input_events').get().c, 50);
});

test('POST /v1/input/voice-sessions/batch ingests bundles in one transaction, marks completed, deduplicates, and reports 409 conflicts', async t => {
  const { baseUrl, database, close } = await createTestServer();
  const execLog = [];
  const origExec = database.exec.bind(database);
  database.exec = sql => {
    execLog.push(sql);
    return origExec(sql);
  };
  t.after(close);

  const baseMs = Date.parse('2026-12-20T13:00:00.000Z');
  const makeBundle = (i, { completed = true } = {}) => ({
    session: {
      session_id: `vs-batch-${i}`,
      device_id: 'android-voice-1',
      platform: 'android',
      app_id: 'notes',
      language: 'zh-CN',
      started_at_ms: baseMs + i * 10_000,
      model_id: 'vosk-zh',
      model_version: '0.22'
    },
    events: [
      {
        event_id: `ve-batch-${i}-1`,
        event_type: 'final_transcript',
        occurred_at_ms: baseMs + i * 10_000 + 1000,
        final_text: '记住输入'
      },
      {
        event_id: `ve-batch-${i}-2`,
        event_type: 'user_correction',
        occurred_at_ms: baseMs + i * 10_000 + 2000,
        final_text: '记住输入',
        corrected_text: '机杼输入'
      },
      ...(completed ? [{
        event_id: `ve-batch-${i}-3`,
        event_type: 'session_completed',
        occurred_at_ms: baseMs + i * 10_000 + 3000
      }] : [])
    ]
  });

  // Empty and over-limit rejected with 400.
  assert.equal((await requestJson(baseUrl, '/v1/input/voice-sessions/batch', {
    method: 'POST',
    body: JSON.stringify({ sessions: [] })
  })).status, 400);
  assert.equal((await requestJson(baseUrl, '/v1/input/voice-sessions/batch', {
    method: 'POST',
    body: JSON.stringify({ sessions: Array.from({ length: 51 }, (_, i) => makeBundle(i)) })
  })).status, 400);

  // Ingest 3 bundles in one transaction (2 completed, 1 active).
  execLog.length = 0;
  const bundles = [makeBundle(1), makeBundle(2), makeBundle(3, { completed: false })];
  const created = await requestJson(baseUrl, '/v1/input/voice-sessions/batch', {
    method: 'POST',
    body: JSON.stringify({ sessions: bundles })
  });
  assert.equal(created.status, 201);
  assert.deepEqual(created.body.session_ids, ['vs-batch-1', 'vs-batch-2', 'vs-batch-3']);
  assert.equal(created.body.sessions[0].status, 'completed');
  assert.equal(created.body.sessions[0].ended_at_ms, baseMs + 13_000);
  assert.equal(created.body.sessions[1].status, 'completed');
  assert.equal(created.body.sessions[2].status, 'active');
  assert.equal(created.body.sessions[2].ended_at_ms, null);
  assert.deepEqual(execLog, ['BEGIN IMMEDIATE', 'COMMIT']);

  // Idempotent duplicate replay returns HTTP 200.
  const replay = await requestJson(baseUrl, '/v1/input/voice-sessions/batch', {
    method: 'POST',
    body: JSON.stringify({ sessions: [bundles[0]] })
  });
  assert.equal(replay.status, 200);
  assert.deepEqual(replay.body.session_ids, ['vs-batch-1']);
  assert.equal(replay.body.results[0].created, false);

  // Conflicting child event returns HTTP 409 with conflict_id and rolls back new session in same batch.
  execLog.length = 0;
  const conflicting = makeBundle(1);
  conflicting.events[0].final_text = '不同转写';
  const conflictRes = await requestJson(baseUrl, '/v1/input/voice-sessions/batch', {
    method: 'POST',
    body: JSON.stringify({ sessions: [makeBundle(99), conflicting] })
  });
  assert.equal(conflictRes.status, 409);
  assert.equal(conflictRes.body.conflict_id, 've-batch-1-1');
  assert.deepEqual(execLog, ['BEGIN IMMEDIATE', 'ROLLBACK']);
  assert.equal((await requestJson(baseUrl, '/v1/input/voice-sessions/vs-batch-99')).status, 404);
});

test('dream classifies HTTP 401/403, 429, 5xx, timeout, network, and invalid JSON/schema errors without leaking secrets or raw bodies', async t => {
  let mockHandler = (_req, res) => {
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ choices: [{ message: { content: '{"summary":"ok","ids":[0]}' } }] }));
  };
  const upstream = http.createServer((req, res) => mockHandler(req, res));
  await new Promise(resolve => upstream.listen(0, '127.0.0.1', resolve));
  t.after(() => new Promise(resolve => upstream.close(resolve)));
  const upstreamUrl = `http://127.0.0.1:${upstream.address().port}/v1/chat/completions`;

  const database = openDatabase(fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-dream-err-')));
  t.after(() => closeDatabase(database));
  const now = Date.now() - 1000;
  for (let i = 0; i < 2; i++) {
    insertInputEvent(database, {
      event_type: 'candidate_accepted',
      device_id: 'dev-err',
      occurred_at_ms: now + i,
      payload: { input: 'jizhu', spelling: 'jizhu', candidate: '机杼' }
    });
  }

  const secretKey = 'sk-secret-token-xyz';
  const rawLeak = 'RAW_UPSTREAM_BODY_LEAK';
  const httpModel = configuredModel({
    JIZHU_DREAM_URL: upstreamUrl,
    JIZHU_DREAM_MODEL: 'gpt-test',
    JIZHU_DREAM_KEY: secretKey
  });
  const dream = createDream(database, httpModel);

  const runAndReadError = async (dreamInstance) => {
    await assert.rejects(() => dreamInstance.run(), err => err.statusCode === 502);
    const errText = dreamInstance.overview().error;
    assert.match(errText, /^模型调用失败/);
    assert.doesNotMatch(errText, new RegExp(secretKey));
    assert.doesNotMatch(errText, new RegExp(rawLeak));
    assert.doesNotMatch(errText, /\bat\s+/);
    return errText;
  };

  mockHandler = (_req, res) => {
    res.writeHead(401, { 'content-type': 'text/plain' });
    res.end(`${rawLeak} ${secretKey}`);
  };
  const err401 = await runAndReadError(dream);
  assert.match(err401, /鉴权失败/);
  assert.match(err401, /HTTP 401/);

  mockHandler = (_req, res) => {
    res.writeHead(403, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ error: rawLeak }));
  };
  const err403 = await runAndReadError(dream);
  assert.match(err403, /鉴权失败/);
  assert.match(err403, /HTTP 403/);

  mockHandler = (_req, res) => {
    res.writeHead(429, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ error: rawLeak }));
  };
  const err429 = await runAndReadError(dream);
  assert.match(err429, /限流/);
  assert.match(err429, /HTTP 429/);

  mockHandler = (_req, res) => {
    res.writeHead(503, { 'content-type': 'text/plain' });
    res.end(rawLeak);
  };
  const err503 = await runAndReadError(dream);
  assert.match(err503, /上游服务异常/);
  assert.match(err503, /HTTP 503/);

  mockHandler = (_req, res) => {
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end('not-json ' + rawLeak);
  };
  const errBadJson = await runAndReadError(dream);
  assert.match(errBadJson, /格式无效/);

  mockHandler = (_req, res) => {
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ choices: [{ message: { content: '{"summary":"ok","ids":[99]}' } }] }));
  };
  const errBadSchema = await runAndReadError(dream);
  assert.match(errBadSchema, /格式无效/);

  const timeoutDream = createDream(database, async () => {
    throw Object.assign(new Error(rawLeak), { name: 'TimeoutError' });
  });
  const errTimeout = await runAndReadError(timeoutDream);
  assert.match(errTimeout, /超时/);

  const closedServer = http.createServer();
  await new Promise(resolve => closedServer.listen(0, '127.0.0.1', resolve));
  const closedPort = closedServer.address().port;
  await new Promise(resolve => closedServer.close(resolve));
  const networkDream = createDream(database, configuredModel({
    JIZHU_DREAM_URL: `http://127.0.0.1:${closedPort}/v1/chat/completions`,
    JIZHU_DREAM_MODEL: 'gpt-test',
    JIZHU_DREAM_KEY: secretKey
  }));
  const errNetwork = await runAndReadError(networkDream);
  assert.match(errNetwork, /网络连接异常/);

  const distinct = new Set([err401, err429, err503, errTimeout, errNetwork, errBadJson]);
  assert.equal(distinct.size, 6);
});

test('dream overview exposes removed_habits ordered newest first and supports restoring any suppressed word', async t => {
  const token = crypto.randomUUID();
  const server = await createTestServer(token, async () => ({ summary: '常用机杼与梦游', ids: [0, 1] }));
  t.after(server.close);
  const call = (pathname, data) => requestJson(server.baseUrl, '/v1/input/' + pathname, {
    headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
    method: data !== undefined ? 'POST' : 'GET',
    body: data !== undefined ? JSON.stringify(data) : undefined
  });

  const now = Date.now() - 2000;
  for (const [spelling, candidate] of [['jizhu', '机杼'], ['jizhu', '机杼'], ['mengyou', '梦游'], ['mengyou', '梦游']]) {
    assert.equal((await call('events', {
      event_type: 'candidate_accepted',
      device_id: 'dev-1',
      occurred_at_ms: now,
      payload: { input: spelling, spelling, candidate }
    })).status, 201);
  }

  assert.equal((await call('dream/run', {})).status, 202);
  const done = await waitForDreamIdle(call);
  assert.deepEqual(done.removed_habits, []);

  // Remove first word, wait briefly, then remove second word so timestamps differ.
  const rm1 = await call('dream/remove', { spelling: 'jizhu', text: '机杼' });
  assert.equal(rm1.status, 200);
  await new Promise(resolve => setTimeout(resolve, 15));
  const rm2 = await call('dream/remove', { spelling: 'mengyou', text: '梦游' });
  assert.equal(rm2.status, 200);

  const overview = await call('dream');
  assert.equal(overview.status, 200);
  assert.equal(overview.body.removed_habits.length, 2);
  assert.equal(overview.body.removed_habits[0].text, '梦游');
  assert.equal(overview.body.removed_habits[1].text, '机杼');
  assert.ok(overview.body.removed_habits[0].removed_ms >= overview.body.removed_habits[1].removed_ms);

  // Restore the older removed word ('机杼') while leaving '梦游' suppressed.
  const restoredFirst = await call('dream/restore', { spelling: 'jizhu', text: '机杼' });
  assert.equal(restoredFirst.status, 200);
  assert.deepEqual(restoredFirst.body.removed_habits.map(item => item.text), ['梦游']);
  assert.deepEqual(restoredFirst.body.habits.map(item => item.text), ['机杼']);

  // Restore the remaining removed word ('梦游').
  const restoredSecond = await call('dream/restore', { spelling: 'mengyou', text: '梦游' });
  assert.equal(restoredSecond.status, 200);
  assert.deepEqual(restoredSecond.body.removed_habits, []);
  assert.deepEqual(restoredSecond.body.habits.map(item => item.text).sort(), ['机杼', '梦游'].sort());
});

test('toggling a device switch while dream summary is running succeeds without causing HTTP 409 in finishRun', async t => {
  const token = crypto.randomUUID();
  let releaseModel;
  const server = await createTestServer(token, async () => {
    await new Promise(resolve => { releaseModel = resolve; });
    return { summary: '常用机杼', ids: [0] };
  });
  t.after(server.close);
  const call = (pathname, data) => requestJson(server.baseUrl, '/v1/input/' + pathname, {
    headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
    method: data !== undefined ? 'POST' : 'GET',
    body: data !== undefined ? JSON.stringify(data) : undefined
  });

  const now = Date.now() - 1000;
  for (let i = 0; i < 2; i++) {
    assert.equal((await call('events', {
      event_type: 'candidate_accepted',
      device_id: 'windows-concurrent',
      occurred_at_ms: now + i,
      payload: { input: 'jizhu', spelling: 'jizhu', candidate: '机杼' }
    })).status, 201);
  }

  const started = await call('dream/run', {});
  assert.equal(started.status, 202);
  assert.equal(started.body.running, true);
  assert.equal(started.body.version, 0);

  // Toggle device switch while running -> succeeds immediately without bumping version.
  const toggled = await call('dream/settings', { device_id: 'windows-concurrent', enabled: false });
  assert.equal(toggled.status, 200);
  assert.equal(toggled.body.version, 0);
  assert.equal(toggled.body.devices[0].enabled, 0);

  // Disabled device immediately downloads empty habits.
  const dlDisabled = await call('habits?device_id=windows-concurrent');
  assert.equal(dlDisabled.status, 200);
  assert.deepEqual(dlDisabled.body.habits, []);

  // Release model -> finishRun commits cleanly without 409 error.
  releaseModel();
  const completed = await waitForDreamIdle(call);
  assert.equal(completed.error, null);
  assert.equal(completed.version, 1);
  assert.equal(completed.habits.length, 1);
  assert.equal(completed.habits[0].text, '机杼');

  // Toggling device switch when idle increments version normally.
  const reenabled = await call('dream/settings', { device_id: 'windows-concurrent', enabled: true });
  assert.equal(reenabled.status, 200);
  assert.equal(reenabled.body.version, 2);
  assert.equal(reenabled.body.devices[0].enabled, 1);
});
