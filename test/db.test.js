import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { closeDatabase, createVoiceSession, generateTrainingSamples, getOsmatOverview, getStatistics, getVoiceSession, insertInputEvent, insertVoiceEvent, listInputEvents, listTrainingSamples, listVoiceEvents, openDatabase } from '../src/db.js';

function createTestDatabase() {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-input-'));
  return { directory, database: openDatabase(directory) };
}

test('input events preserve occurred and received times', () => {
  const { database } = createTestDatabase();
  try {
    const result = insertInputEvent(database, {
      event_type: 'candidate_accepted',
      device_id: 'android-01',
      app_id: 'editor',
      language: 'zh-CN',
      occurred_at: '2026-12-20T12:30:15.220Z',
      model_id: 'librime',
      model_version: 'default',
      payload: { input: 'jizhu', candidate: '机杼' }
    }, 1_766_230_215_860);

    assert.equal(result.event_id.length > 0, true);
    assert.equal(result.occurred_at_ms, Date.parse('2026-12-20T12:30:15.220Z'));
    assert.equal(result.received_at_ms, 1_766_230_215_860);
    assert.equal(database.prepare('SELECT COUNT(*) AS count FROM input_events').get().count, 1);
  } finally {
    closeDatabase(database);
  }
});

test('voice correction becomes a weighted training sample', () => {
  const { database } = createTestDatabase();
  try {
    createVoiceSession(database, {
      session_id: 'voice-01',
      device_id: 'android-01',
      language: 'zh-CN',
      started_at: '2026-12-20T12:30:15.220Z',
      model_id: 'paraformer-zh-streaming',
      model_version: '2026.12.20.1'
    });
    insertVoiceEvent(database, 'voice-01', {
      event_type: 'user_correction',
      occurred_at: '2026-12-20T12:30:20.220Z',
      final_text: '今天下午开会，记得带资料。',
      corrected_text: '今天下午开会，记得带项目资料。'
    }, 1_766_230_220_860);

    const result = generateTrainingSamples(database, {
      dataset_version: 'voice-corrections-2026-12-v1',
      as_of: '2026-12-20T13:00:00.000Z',
      half_life_days: 45
    });

    assert.equal(result.inserted, 1);
    const sample = database.prepare('SELECT prediction, target, time_weight FROM training_samples').get();
    assert.equal(sample.prediction, '今天下午开会，记得带资料。');
    assert.equal(sample.target, '今天下午开会，记得带项目资料。');
    assert.ok(sample.time_weight > 0 && sample.time_weight <= 1);
  } finally {
    closeDatabase(database);
  }
});

test('statistics returns input and voice aggregates for a time range', () => {
  const { database } = createTestDatabase();
  try {
    insertInputEvent(database, {
      event_type: 'candidate_accepted',
      device_id: 'windows-01',
      occurred_at: '2026-12-20T12:30:15.220Z'
    }, 1_766_230_215_860);
    const time = Date.parse('2026-12-20T23:59:59.999Z');
    createVoiceSession(database, { session_id: 'same-ms', device_id: 'ime', started_at_ms: time - 2000 });
    const add = (id, type, at, fields) => insertVoiceEvent(database, 'same-ms', {
      event_id: id, event_type: type, occurred_at_ms: at, ...fields
    });
    add('a', 'session_completed', time);
    add('b', 'user_correction', time, { final_text: '记住', corrected_text: '机杼' });
    add('c', 'final_transcript', time, { final_text: '记住' });
    assert.deepEqual(listVoiceEvents(database, 'same-ms', { toMs: time + 1 }).map(e => e.event_id), ['c', 'b', 'a']);
    createVoiceSession(database, { session_id: 'tomorrow', device_id: 'ime', started_at_ms: time + 1 });
    insertVoiceEvent(database, 'tomorrow', { event_type: 'final_transcript', occurred_at_ms: time + 1 });
    const stats = getStatistics(database, {
      fromMs: Date.parse('2026-12-20T00:00:00.000Z'),
      toMs: Date.parse('2026-12-21T00:00:00.000Z')
    });
    assert.equal(stats.input.event_count, 1);
    assert.equal(stats.input.candidate_accepted_count, 1);
    assert.equal(stats.daily.length, 1);
    assert.equal(stats.voice.event_count, 3);
    assert.equal(stats.voice_daily.length, 1);
    assert.deepEqual({ ...stats.voice_daily[0] }, {
      day: '2026-12-20', session_count: 1, transcript_count: 1, correction_count: 1
    });
  } finally {
    closeDatabase(database);
  }
});

test('repeating an event ID is idempotent and changed content conflicts', () => {
  const { database } = createTestDatabase();
  try {
    const input = {
      event_id: 'event-fixed-01',
      event_type: 'candidate_accepted',
      device_id: 'android-01',
      occurred_at: '2026-12-20T12:30:15.220Z',
      payload: { candidate: '机杼', nested: { a: 1, b: 2 } }
    };
    const first = insertInputEvent(database, input, 100);
    const retry = insertInputEvent(database, { ...input, payload: { nested: { b: 2, a: 1 }, candidate: '机杼' } }, 200);
    assert.equal(first.created, true);
    assert.equal(retry.created, false);
    assert.equal(retry.event_id, 'event-fixed-01');
    assert.equal(database.prepare('SELECT COUNT(*) AS count FROM input_events').get().count, 1);
    assert.throws(() => insertInputEvent(database, { ...input, payload: { candidate: '灵犀' } }, 300), /different content/);
  } finally {
    closeDatabase(database);
  }
});

test('training pins cutoff and half-life on retries, including late arrivals and legacy versions', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));
  const day = 86_400_000;
  createVoiceSession(database, { session_id: 'dictation', started_at_ms: 0, device_id: 'android',
    model_id: 'vosk', model_version: '0.22' });
  const add = occurred_at_ms => insertVoiceEvent(database, 'dictation', {
    event_type: 'user_correction', occurred_at_ms, final_text: '记住', corrected_text: '机杼'
  });
  add(day * 10);
  add(day * 10 + 1);
  const args = { dataset_version: 'v1' };
  assert.equal(generateTrainingSamples(database, { ...args, as_of_ms: day * 10, half_life_days: 3 }).inserted, 1);
  add(day * 7);
  assert.equal(generateTrainingSamples(database, args).inserted, 1);
  const samples = listTrainingSamples(database);
  assert.deepEqual(samples.map(s => s.time_weight), [0.5, 1]);
  assert.equal(samples[0].model_version, '0.22');
  assert.equal(samples[0].as_of_ms, day * 10);
  assert.equal(samples[0].half_life_days, 3);
  assert.throws(() => generateTrainingSamples(database, { ...args, half_life_days: 10 }), /different/);
  assert.throws(() => generateTrainingSamples(database, { ...args, as_of_ms: day * 12 }), /different/);
  database.exec('DELETE FROM training_datasets');
  assert.equal(listTrainingSamples(database).length, 2);
  assert.throws(() => generateTrainingSamples(database, args), /legacy/);
});

test('events and generated samples can be queried by their public filters', () => {
  const { database } = createTestDatabase();
  try {
    insertInputEvent(database, {
      event_id: 'query-event-01',
      event_type: 'candidate_accepted',
      device_id: 'windows-01',
      occurred_at: '2026-12-20T12:30:15.220Z',
      payload: { candidate: '机杼' }
    });
    assert.equal(listInputEvents(database, { deviceId: 'windows-01', eventType: 'candidate_accepted' }).length, 1);

    createVoiceSession(database, {
      session_id: 'query-voice-01',
      device_id: 'windows-01',
      started_at: '2026-12-20T12:30:15.220Z'
    });
    insertVoiceEvent(database, 'query-voice-01', {
      event_id: 'query-voice-event-01',
      event_type: 'user_correction',
      occurred_at: '2026-12-20T12:30:20.220Z',
      final_text: '原始结果',
      corrected_text: '修正结果'
    });
    assert.equal(listVoiceEvents(database, 'query-voice-01').length, 1);

    generateTrainingSamples(database, {
      dataset_version: 'query-dataset-01',
      as_of: '2026-12-20T13:00:00.000Z'
    });
    const samples = listTrainingSamples(database, { datasetVersion: 'query-dataset-01' });
    assert.equal(samples.length, 1);
    assert.equal(samples[0].target, '修正结果');
  } finally {
    closeDatabase(database);
  }
});

test('Osmat overview exposes time-bounded aggregates and model metadata', () => {
  const { database } = createTestDatabase();
  try {
    insertInputEvent(database, {
      event_type: 'candidate_accepted',
      device_id: 'android-01',
      occurred_at: '2026-12-20T12:00:00.000Z',
      model_id: 'librime',
      model_version: '1.16.1'
    });
    createVoiceSession(database, {
      session_id: 'osmat-voice-01',
      device_id: 'android-01',
      started_at: '2026-12-20T12:05:00.000Z',
      model_id: 'vosk-model-small-cn',
      model_version: '0.22'
    });
    const overview = getOsmatOverview(database, {
      fromMs: Date.parse('2026-12-20T00:00:00.000Z'),
      toMs: Date.parse('2026-12-21T00:00:00.000Z')
    });
    assert.equal(overview.protocol, 'jizhu-input.osmat.v1');
    assert.equal(overview.statistics.input.event_count, 1);
    assert.equal(overview.input_models[0].model_version, '1.16.1');
    assert.equal(overview.voice_models[0].model_version, '0.22');
    assert.deepEqual(overview.training_datasets, []);
  } finally {
    closeDatabase(database);
  }
});

test('openDatabase creates composite indexes idempotently on new and reopened databases', t => {
  const { directory, database } = createTestDatabase();
  const expectedIndexes = [
    'idx_input_events_type_occurred_id',
    'idx_input_events_stats_cover',
    'idx_input_events_day_occurred',
    'idx_input_events_models_cover',
    'idx_voice_events_session_occurred',
    'idx_voice_events_stats_cover',
    'idx_voice_sessions_started_at',
    'idx_training_samples_dataset_sample_at',
    'idx_training_samples_sample_at'
  ];
  const indexNames = db => new Set(
    db.prepare("SELECT name FROM sqlite_master WHERE type = 'index'").all().map(row => row.name)
  );
  try {
    const initial = indexNames(database);
    for (const name of expectedIndexes) {
      assert.ok(initial.has(name), `expected index ${name} on fresh database`);
    }
    assert.equal(initial.has('idx_input_events_type'), false, 'expected redundant idx_input_events_type to be absent');
    database.exec('CREATE INDEX idx_input_events_type ON input_events (event_type)');
    assert.equal(indexNames(database).has('idx_input_events_type'), true);
  } finally {
    closeDatabase(database);
  }

  const reopened = openDatabase(directory);
  t.after(() => closeDatabase(reopened));
  const afterReopen = indexNames(reopened);
  for (const name of expectedIndexes) {
    assert.ok(afterReopen.has(name), `expected index ${name} after reopening database`);
  }
  assert.equal(afterReopen.has('idx_input_events_type'), false, 'expected redundant idx_input_events_type to be dropped on reopen');
});

test('Osmat overview reports zero and non-zero training dataset sample counts', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));
  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');
  createVoiceSession(database, {
    session_id: 'overview-voice-01',
    device_id: 'android-01',
    started_at_ms: baseMs,
    model_id: 'vosk-model-small-cn',
    model_version: '0.22'
  });
  insertVoiceEvent(database, 'overview-voice-01', {
    event_id: 'overview-ve-01',
    event_type: 'user_correction',
    occurred_at_ms: baseMs + 10_000,
    final_text: '记住',
    corrected_text: '机杼'
  });
  generateTrainingSamples(database, {
    dataset_version: 'ds-empty',
    as_of_ms: baseMs,
    half_life_days: 45
  });
  generateTrainingSamples(database, {
    dataset_version: 'ds-populated',
    as_of_ms: baseMs + 20_000,
    half_life_days: 45
  });

  const overview = getOsmatOverview(database, {
    fromMs: baseMs - 1000,
    toMs: baseMs + 30_000
  });
  assert.deepEqual(
    overview.training_datasets.map(d => ({ dataset_version: d.dataset_version, sample_count: d.sample_count })),
    [
      { dataset_version: 'ds-populated', sample_count: 1 },
      { dataset_version: 'ds-empty', sample_count: 0 }
    ]
  );
});

test('statistics and overview queries use covering indexes without grouping temp B-trees on daily_input and inputModels', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));

  const plans = [];
  const spy = {
    prepare(sql) {
      plans.push({
        sql,
        details: database.prepare(`EXPLAIN QUERY PLAN ${sql}`).all().map(row => row.detail)
      });
      return database.prepare(sql);
    }
  };

  getOsmatOverview(spy, { fromMs: 0, toMs: 86_400_000 });

  const inputStatsPlan = plans[0].details;
  assert.ok(inputStatsPlan.some(line => line.includes('COVERING INDEX idx_input_events_stats_cover')));

  const voiceStatsPlan = plans[1].details;
  assert.ok(voiceStatsPlan.some(line => line.includes('COVERING INDEX idx_voice_events_stats_cover')));

  const dailyInputPlan = plans[2].details;
  assert.ok(dailyInputPlan.some(line => line.includes('COVERING INDEX idx_input_events_day_occurred')));
  assert.equal(dailyInputPlan.some(line => line.includes('USE TEMP B-TREE FOR GROUP BY')), false);

  const dailyVoicePlan = plans[3].details;
  assert.ok(dailyVoicePlan.some(line => line.includes('COVERING INDEX idx_voice_events_stats_cover')));

  const inputModelsPlan = plans[4].details;
  assert.ok(inputModelsPlan.some(line => line.includes('COVERING INDEX idx_input_events_models_cover')));
  assert.equal(inputModelsPlan.some(line => line.includes('USE TEMP B-TREE FOR GROUP BY')), false);
});

test('statistics and overview handle empty ranges, NULL fields, kind variants, match rate, and negative timestamps', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));

  const day = 86_400_000;
  const d1 = Date.parse('2026-12-20T08:00:00.000Z');
  const d2 = Date.parse('2026-12-21T09:00:00.000Z');

  // Input events covering all payload_json.kind variants, NULL app_id/model_id/model_version, and non-accepted events
  insertInputEvent(database, {
    event_id: 'ie-completion',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    app_id: 'app-a',
    occurred_at_ms: d1,
    model_id: 'librime',
    model_version: '1.16.1',
    payload: { kind: 'completion' }
  });
  insertInputEvent(database, {
    event_id: 'ie-correction',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    app_id: null,
    occurred_at_ms: d1 + 1000,
    model_id: 'librime',
    model_version: null,
    payload: { kind: 'correction' }
  });
  insertInputEvent(database, {
    event_id: 'ie-personal',
    event_type: 'candidate_accepted',
    device_id: 'dev-2',
    app_id: 'app-b',
    occurred_at_ms: d2,
    model_id: 'jizhu-core',
    model_version: '0.8.2',
    payload: { kind: 'personal' }
  });
  insertInputEvent(database, {
    event_id: 'ie-mixed',
    event_type: 'candidate_accepted',
    device_id: 'dev-2',
    app_id: 'app-a',
    occurred_at_ms: d2 + 1000,
    model_id: 'librime',
    model_version: '1.16.1',
    payload: { kind: 'mixed' }
  });
  insertInputEvent(database, {
    event_id: 'ie-pinyin',
    event_type: 'candidate_accepted',
    device_id: 'dev-2',
    app_id: null,
    occurred_at_ms: d2 + 2000,
    model_id: null,
    model_version: null,
    payload: { kind: 'pinyin' }
  });
  insertInputEvent(database, {
    event_id: 'ie-other-type-with-kind',
    event_type: 'key_pressed',
    device_id: 'dev-3',
    app_id: 'app-c',
    occurred_at_ms: d2 + 3000,
    model_id: null,
    model_version: null,
    payload: { kind: 'completion' }
  });

  // Voice events covering exact match, mismatch, NULL texts, and empty corrected_text
  createVoiceSession(database, { session_id: 'vs-1', device_id: 'dev-1', started_at_ms: d1 });
  createVoiceSession(database, { session_id: 'vs-2', device_id: 'dev-2', started_at_ms: d2 });
  insertVoiceEvent(database, 'vs-1', {
    event_id: 've-match',
    event_type: 'user_correction',
    occurred_at_ms: d1 + 100,
    final_text: '机杼',
    corrected_text: '机杼'
  });
  insertVoiceEvent(database, 'vs-1', {
    event_id: 've-mismatch',
    event_type: 'user_correction',
    occurred_at_ms: d1 + 200,
    final_text: '记住',
    corrected_text: '机杼'
  });
  insertVoiceEvent(database, 'vs-2', {
    event_id: 've-final-only',
    event_type: 'final_transcript',
    occurred_at_ms: d2 + 100,
    final_text: '测试',
    corrected_text: null
  });
  insertVoiceEvent(database, 'vs-2', {
    event_id: 've-null-final',
    event_type: 'user_correction',
    occurred_at_ms: d2 + 200,
    final_text: null,
    corrected_text: '补录'
  });

  // Positive range verification
  const overview = getOsmatOverview(database, {
    fromMs: Date.parse('2026-12-20T00:00:00.000Z'),
    toMs: Date.parse('2026-12-22T00:00:00.000Z')
  });
  assert.deepEqual({ ...overview.statistics.input }, {
    event_count: 6,
    device_count: 3,
    app_count: 3,
    candidate_accepted_count: 5,
    completion_count: 1,
    correction_count: 1,
    personal_count: 1,
    mixed_count: 1
  });
  assert.deepEqual({ ...overview.statistics.voice }, {
    event_count: 4,
    session_count: 2,
    correction_count: 3,
    exact_final_match_rate: 0.5
  });
  assert.deepEqual(overview.statistics.daily.map(r => ({ ...r })), [
    { day: '2026-12-20', event_count: 2 },
    { day: '2026-12-21', event_count: 4 }
  ]);
  assert.deepEqual(overview.statistics.voice_daily.map(r => ({ ...r })), [
    { day: '2026-12-20', session_count: 1, transcript_count: 0, correction_count: 2 },
    { day: '2026-12-21', session_count: 1, transcript_count: 1, correction_count: 1 }
  ]);
  assert.deepEqual(overview.input_models.map(r => ({ ...r })), [
    { model_id: 'librime', model_version: '1.16.1', event_count: 2, last_occurred_at_ms: d2 + 1000 },
    { model_id: 'jizhu-core', model_version: '0.8.2', event_count: 1, last_occurred_at_ms: d2 },
    { model_id: 'librime', model_version: null, event_count: 1, last_occurred_at_ms: d1 + 1000 }
  ]);

  // Empty range (toMs <= fromMs) verification
  for (const [fromMs, toMs] of [[d1, d1], [d2, d1], [0, 0]]) {
    const empty = getOsmatOverview(database, { fromMs, toMs });
    assert.deepEqual({ ...empty.statistics.input }, {
      event_count: 0,
      device_count: 0,
      app_count: 0,
      candidate_accepted_count: 0,
      completion_count: 0,
      correction_count: 0,
      personal_count: 0,
      mixed_count: 0
    });
    assert.deepEqual({ ...empty.statistics.voice }, {
      event_count: 0,
      session_count: 0,
      correction_count: 0,
      exact_final_match_rate: null
    });
    assert.deepEqual(empty.statistics.daily, []);
    assert.deepEqual(empty.statistics.voice_daily, []);
    assert.deepEqual(empty.input_models, []);
  }

  // Negative timestamp fallback verification (range.from < 0)
  insertInputEvent(database, {
    event_id: 'ie-neg-1',
    event_type: 'candidate_accepted',
    device_id: 'dev-neg',
    occurred_at_ms: -day - 1000,
    payload: { kind: 'completion' }
  });
  insertInputEvent(database, {
    event_id: 'ie-neg-2',
    event_type: 'candidate_accepted',
    device_id: 'dev-neg',
    occurred_at_ms: 1000,
    payload: { kind: 'mixed' }
  });
  createVoiceSession(database, { session_id: 'vs-neg', device_id: 'dev-neg', started_at_ms: -day - 1000 });
  insertVoiceEvent(database, 'vs-neg', {
    event_id: 've-neg-1',
    event_type: 'final_transcript',
    occurred_at_ms: -1,
    final_text: '负时间'
  });
  insertVoiceEvent(database, 'vs-neg', {
    event_id: 've-neg-2',
    event_type: 'user_correction',
    occurred_at_ms: 1000,
    final_text: '正时间',
    corrected_text: '正时间修正'
  });

  const negStats = getStatistics(database, { fromMs: -2 * day, toMs: day });
  assert.deepEqual(negStats.daily.map(r => ({ ...r })), [
    { day: '1969-12-30', event_count: 1 },
    { day: '1970-01-01', event_count: 1 }
  ]);
  assert.deepEqual(negStats.voice_daily.map(r => ({ ...r })), [
    { day: '1969-12-31', session_count: 1, transcript_count: 1, correction_count: 0 },
    { day: '1970-01-01', session_count: 1, transcript_count: 0, correction_count: 1 }
  ]);
});

test('voice session ended_at_ms stays monotonic across out-of-order session_completed events and rolls back on failure', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));
  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');

  // Out-of-order: T0+9000 arrives first, then late T0+3000 arrives
  createVoiceSession(database, {
    session_id: 'voice-ooo',
    device_id: 'android-01',
    started_at_ms: baseMs
  });
  const lateFirst = insertVoiceEvent(database, 'voice-ooo', {
    event_id: 've-ooo-late',
    event_type: 'session_completed',
    occurred_at_ms: baseMs + 9000
  });
  assert.equal(lateFirst.created, true);
  assert.equal(getVoiceSession(database, 'voice-ooo').ended_at_ms, baseMs + 9000);
  assert.equal(getVoiceSession(database, 'voice-ooo').status, 'completed');

  const earlyLate = insertVoiceEvent(database, 'voice-ooo', {
    event_id: 've-ooo-early',
    event_type: 'session_completed',
    occurred_at_ms: baseMs + 3000
  });
  assert.equal(earlyLate.created, true);
  assert.equal(getVoiceSession(database, 'voice-ooo').ended_at_ms, baseMs + 9000);
  assert.equal(getVoiceSession(database, 'voice-ooo').status, 'completed');

  // Idempotent retry of the earlier event keeps ended_at_ms unchanged
  const retryEarly = insertVoiceEvent(database, 'voice-ooo', {
    event_id: 've-ooo-early',
    event_type: 'session_completed',
    occurred_at_ms: baseMs + 3000
  });
  assert.equal(retryEarly.created, false);
  assert.equal(getVoiceSession(database, 'voice-ooo').ended_at_ms, baseMs + 9000);

  // In-order: T0+3000 arrives first, then T0+9000 advances ended_at_ms
  createVoiceSession(database, {
    session_id: 'voice-in-order',
    device_id: 'android-01',
    started_at_ms: baseMs
  });
  insertVoiceEvent(database, 'voice-in-order', {
    event_id: 've-io-early',
    event_type: 'session_completed',
    occurred_at_ms: baseMs + 3000
  });
  assert.equal(getVoiceSession(database, 'voice-in-order').ended_at_ms, baseMs + 3000);

  insertVoiceEvent(database, 'voice-in-order', {
    event_id: 've-io-late',
    event_type: 'session_completed',
    occurred_at_ms: baseMs + 9000
  });
  assert.equal(getVoiceSession(database, 'voice-in-order').ended_at_ms, baseMs + 9000);
  assert.equal(getVoiceSession(database, 'voice-in-order').status, 'completed');

  // Atomicity: failure during voice_sessions update rolls back voice_events insert
  createVoiceSession(database, {
    session_id: 'voice-atomic',
    device_id: 'android-01',
    started_at_ms: baseMs
  });
  database.exec(`
    CREATE TRIGGER fail_voice_session_update
    BEFORE UPDATE ON voice_sessions
    WHEN NEW.session_id = 'voice-atomic'
    BEGIN
      SELECT RAISE(ABORT, 'simulated session update failure');
    END;
  `);
  assert.throws(() => insertVoiceEvent(database, 'voice-atomic', {
    event_id: 've-atomic-fail',
    event_type: 'session_completed',
    occurred_at_ms: baseMs + 5000
  }), /simulated session update failure/);
  assert.equal(listVoiceEvents(database, 'voice-atomic', { toMs: baseMs + 10_000 }).length, 0);
  assert.equal(getVoiceSession(database, 'voice-atomic').status, 'active');
  assert.equal(getVoiceSession(database, 'voice-atomic').ended_at_ms, null);
});
