import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { closeDatabase, openDatabase } from '../src/db.js';
import { createInputServer } from '../src/server.js';

async function createTestServer(token) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-http-'));
  const database = openDatabase(directory);
  const server = createInputServer({ database, token });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address();
  return {
    baseUrl: `http://127.0.0.1:${address.port}`,
    close: () => new Promise((resolve) => server.close(() => {
      closeDatabase(database);
      resolve();
    }))
  };
}

test('non-loopback startup and all data routes require the configured credential', async t => {
  assert.throws(() => createInputServer({ listenHost: '0.0.0.0', token: '  ' }), /JIZHU_API_TOKEN/);
  const token = crypto.randomUUID();
  const server = await createTestServer(token);
  t.after(server.close);
  assert.equal((await requestJson(server.baseUrl, '/health')).status, 200);
  for (const path of ['/v1/input/events', '/v1/input/statistics', '/v1/input/training/samples', '/v1/input/training/selections']) {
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
