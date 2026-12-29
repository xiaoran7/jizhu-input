import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { closeDatabase, createVoiceSession, generateTrainingSamples, getOsmatOverview, getStatistics, getVoiceSession, insertInputEvent, insertInputEventsBatch, insertVoiceEvent, insertVoiceSessionsBatch, listInputEvents, listTrainingSamples, listVoiceEvents, openDatabase, selectionSamples } from '../src/db.js';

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
    'idx_input_events_device_type_occurred_id',
    'idx_input_events_device_occurred_id',
    'idx_input_events_stats_cover',
    'idx_input_events_day_occurred',
    'idx_input_events_models_cover',
    'idx_voice_events_session_occurred',
    'idx_voice_events_stats_cover',
    'idx_voice_events_corrected_occurred',
    'idx_voice_sessions_started_at',
    'idx_training_samples_dataset_sample_at',
    'idx_training_samples_sample_at',
    'idx_selection_samples_occurred_id'
  ];
  const indexNames = db => new Set(
    db.prepare("SELECT name FROM sqlite_master WHERE type = 'index'").all().map(row => row.name)
  );
  try {
    const initial = indexNames(database);
    for (const name of expectedIndexes) {
      assert.ok(initial.has(name), `expected index ${name} on fresh database`);
    }
    const redundantIndexes = [
      'idx_input_events_type',
      'idx_input_events_occurred_at',
      'idx_voice_events_occurred_at'
    ];
    for (const name of redundantIndexes) {
      assert.equal(initial.has(name), false, `expected redundant ${name} to be absent`);
    }
    database.exec(`
      CREATE INDEX idx_input_events_type ON input_events (event_type);
      CREATE INDEX idx_input_events_occurred_at ON input_events (occurred_at_ms);
      CREATE INDEX idx_voice_events_occurred_at ON voice_events (occurred_at_ms);
    `);
    for (const name of redundantIndexes) {
      assert.equal(indexNames(database).has(name), true);
    }
  } finally {
    closeDatabase(database);
  }

  const reopened = openDatabase(directory);
  t.after(() => closeDatabase(reopened));
  const afterReopen = indexNames(reopened);
  for (const name of expectedIndexes) {
    assert.ok(afterReopen.has(name), `expected index ${name} after reopening database`);
  }
  for (const name of ['idx_input_events_type', 'idx_input_events_occurred_at', 'idx_voice_events_occurred_at']) {
    assert.equal(afterReopen.has(name), false, `expected redundant ${name} to be dropped on reopen`);
  }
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

test('statistics and overview queries use covering indexes on raw fallback and rollup tables on full UTC days', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));

  const runWithSpy = range => {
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
    getOsmatOverview(spy, range);
    return plans;
  };

  // Sub-day window falls back to raw tables and uses covering indexes with no grouping temp B-tree on daily_input
  const rawPlans = runWithSpy({ fromMs: 0, toMs: 43_200_000 });

  const inputStatsPlan = rawPlans[0].details;
  assert.ok(inputStatsPlan.some(line => line.includes('COVERING INDEX idx_input_events_stats_cover')));

  const voiceStatsPlan = rawPlans[1].details;
  assert.ok(voiceStatsPlan.some(line => line.includes('COVERING INDEX idx_voice_events_stats_cover')));

  const dailyInputPlan = rawPlans[2].details;
  assert.ok(dailyInputPlan.some(line => line.includes('COVERING INDEX idx_input_events_day_occurred')));
  assert.equal(dailyInputPlan.some(line => line.includes('USE TEMP B-TREE FOR GROUP BY')), false);

  const dailyVoicePlan = rawPlans[3].details;
  assert.ok(dailyVoicePlan.some(line => line.includes('COVERING INDEX idx_voice_events_stats_cover')));

  const inputModelsPlan = rawPlans[4].details;
  assert.ok(inputModelsPlan.some(line =>
    line.includes('COVERING INDEX idx_input_events_models_cover') && line.includes('occurred_at_ms>')
  ));

  const allRawDetails = rawPlans.flatMap(p => p.details);
  assert.ok(
    allRawDetails.some(line => line.includes('training_datasets')),
    'expected raw-fallback overview query plan to read training_datasets'
  );
  assert.equal(
    allRawDetails.some(line => line.includes('training_samples')),
    false,
    'expected raw-fallback overview query plan not to scan training_samples'
  );
  assert.equal(
    allRawDetails.some(line => line.includes('CORRELATED')),
    false,
    'expected raw-fallback overview query plan not to execute a correlated subquery'
  );

  // Full UTC day window uses rollup tables instead of scanning raw event/session tables
  const rollupPlans = runWithSpy({ fromMs: 0, toMs: 86_400_000 });
  const allRollupDetails = rollupPlans.flatMap(p => p.details);
  for (const table of [
    'input_daily_rollups',
    'input_daily_devices',
    'input_daily_apps',
    'voice_daily_rollups',
    'voice_daily_sessions',
    'input_model_daily_rollups',
    'voice_model_daily_rollups',
    'training_datasets'
  ]) {
    assert.ok(
      allRollupDetails.some(line => line.includes(table)),
      `expected full-day overview query plan to read ${table}`
    );
  }
  for (const rawTable of ['input_events', 'voice_events', 'voice_sessions', 'training_samples']) {
    assert.equal(
      allRollupDetails.some(line => line.includes(rawTable)),
      false,
      `expected full-day overview query plan not to scan ${rawTable}`
    );
  }
  assert.equal(
    allRollupDetails.some(line => line.includes('CORRELATED')),
    false,
    'expected full-day overview query plan not to execute a correlated subquery'
  );
  assert.equal(
    rollupPlans.some(p => p.sql.includes('UNION ALL')),
    false,
    'expected full-day rollup-only fast path to avoid UNION ALL'
  );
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

test('paired timestamp fields accept matching values including epoch 0 and reject conflicts', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));
  const iso = '2026-12-20T12:30:15.220Z';
  const ms = Date.parse(iso);

  const epochEvent = insertInputEvent(database, {
    event_id: 'epoch-01',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    occurred_at: '1970-01-01T00:00:00.000Z',
    occurred_at_ms: 0
  });
  assert.equal(epochEvent.occurred_at_ms, 0);

  const epochOnlyMs = insertInputEvent(database, {
    event_id: 'epoch-02',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    occurred_at_ms: 0
  });
  assert.equal(epochOnlyMs.occurred_at_ms, 0);

  assert.throws(
    () => insertInputEvent(database, {
      event_id: 'conflict-input',
      event_type: 'candidate_accepted',
      device_id: 'dev-1',
      occurred_at: iso,
      occurred_at_ms: ms + 1
    }),
    error => error instanceof TypeError && /occurred_at and occurred_at_ms/.test(error.message)
  );
  assert.equal(database.prepare('SELECT 1 FROM input_events WHERE event_id = ?').get('conflict-input'), undefined);

  const session = createVoiceSession(database, {
    session_id: 'paired-voice-01',
    device_id: 'dev-1',
    started_at: iso,
    started_at_ms: ms
  });
  assert.equal(session.started_at_ms, ms);

  assert.throws(
    () => createVoiceSession(database, {
      session_id: 'conflict-voice',
      device_id: 'dev-1',
      started_at: iso,
      started_at_ms: ms + 1000
    }),
    error => error instanceof TypeError && /started_at and started_at_ms/.test(error.message)
  );
  assert.equal(database.prepare('SELECT 1 FROM voice_sessions WHERE session_id = ?').get('conflict-voice'), undefined);

  const voiceEvent = insertVoiceEvent(database, 'paired-voice-01', {
    event_id: 'paired-ve-01',
    event_type: 'user_correction',
    occurred_at: iso,
    occurred_at_ms: ms,
    final_text: '记住',
    corrected_text: '机杼'
  });
  assert.equal(voiceEvent.occurred_at_ms, ms);

  assert.throws(
    () => insertVoiceEvent(database, 'paired-voice-01', {
      event_id: 'conflict-ve',
      event_type: 'user_correction',
      occurred_at: iso,
      occurred_at_ms: ms + 1,
      final_text: '记住',
      corrected_text: '机杼'
    }),
    error => error instanceof TypeError && /occurred_at and occurred_at_ms/.test(error.message)
  );
  assert.equal(database.prepare('SELECT 1 FROM voice_events WHERE event_id = ?').get('conflict-ve'), undefined);

  const ds = generateTrainingSamples(database, {
    dataset_version: 'ds-paired-ok',
    as_of: iso,
    as_of_ms: ms,
    half_life_days: 30
  });
  assert.equal(ds.as_of_ms, ms);
  assert.equal(ds.inserted, 1);

  assert.throws(
    () => generateTrainingSamples(database, {
      dataset_version: 'ds-paired-conflict',
      as_of: iso,
      as_of_ms: ms + 99_999
    }),
    error => error instanceof TypeError && /as_of and as_of_ms/.test(error.message)
  );
  assert.equal(database.prepare('SELECT 1 FROM training_datasets WHERE dataset_version = ?').get('ds-paired-conflict'), undefined);

  // Existing dataset_version with conflicting paired timestamps fails validation (TypeError) before conflict check
  assert.throws(
    () => generateTrainingSamples(database, {
      dataset_version: 'ds-paired-ok',
      as_of: iso,
      as_of_ms: ms + 1
    }),
    error => error instanceof TypeError && error.code !== 'JIZHU_CONFLICT'
  );
});

test('generateTrainingSamples strictly validates half_life_days as a positive finite number', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));
  const asOfMs = Date.parse('2026-12-20T13:00:00.000Z');

  for (const invalid of [true, false, [7], '7', {}, '']) {
    assert.throws(
      () => generateTrainingSamples(database, {
        dataset_version: `ds-invalid-type-${JSON.stringify(invalid)}`,
        as_of_ms: asOfMs,
        half_life_days: invalid
      }),
      error => error instanceof TypeError && /half_life_days/.test(error.message)
    );
  }

  for (const invalid of [0, -1, Number.NaN, Number.POSITIVE_INFINITY, Number.NEGATIVE_INFINITY]) {
    assert.throws(
      () => generateTrainingSamples(database, {
        dataset_version: `ds-invalid-range-${String(invalid)}`,
        as_of_ms: asOfMs,
        half_life_days: invalid
      }),
      error => error instanceof RangeError && /half_life_days/.test(error.message)
    );
  }

  assert.equal(database.prepare('SELECT COUNT(*) AS count FROM training_datasets').get().count, 0);

  const nullFallback = generateTrainingSamples(database, {
    dataset_version: 'ds-null-half-life',
    as_of_ms: asOfMs,
    half_life_days: null
  });
  assert.equal(nullFallback.half_life_days, 45);
});

test('listVoiceEvents orders same-millisecond same-type events deterministically by event_id regardless of insertion order', t => {
  const time = Date.parse('2026-12-20T12:30:15.500Z');
  const seed = order => {
    const { directory, database } = createTestDatabase();
    t.after(() => {
      closeDatabase(database);
      fs.rmSync(directory, { recursive: true, force: true });
    });
    createVoiceSession(database, {
      session_id: 'voice-tie-break',
      device_id: 'android-01',
      started_at_ms: time - 1000
    });
    for (const event of order) {
      insertVoiceEvent(database, 'voice-tie-break', {
        occurred_at_ms: time,
        ...event
      });
    }
    return listVoiceEvents(database, 'voice-tie-break', { fromMs: time, toMs: time + 1 }).map(e => e.event_id);
  };

  const forward = seed([
    { event_id: 'ev-a', event_type: 'partial_transcript', streaming_text: '机' },
    { event_id: 'ev-b', event_type: 'partial_transcript', streaming_text: '机杼' }
  ]);
  const reverse = seed([
    { event_id: 'ev-b', event_type: 'partial_transcript', streaming_text: '机杼' },
    { event_id: 'ev-a', event_type: 'partial_transcript', streaming_text: '机' }
  ]);
  assert.deepEqual(forward, ['ev-a', 'ev-b']);
  assert.deepEqual(reverse, ['ev-a', 'ev-b']);

  const mixedStage = seed([
    { event_id: 'a-completed', event_type: 'session_completed' },
    { event_id: 'b-correction-2', event_type: 'user_correction', final_text: '记住', corrected_text: '机杼二' },
    { event_id: 'b-correction-1', event_type: 'user_correction', final_text: '记住', corrected_text: '机杼一' },
    { event_id: 'c-final', event_type: 'final_transcript', final_text: '记住' },
    { event_id: 'd-partial-2', event_type: 'partial_transcript', streaming_text: '记住' },
    { event_id: 'd-partial-1', event_type: 'partial_transcript', streaming_text: '记' }
  ]);
  assert.deepEqual(mixedStage, [
    'd-partial-1',
    'd-partial-2',
    'c-final',
    'b-correction-1',
    'b-correction-2',
    'a-completed'
  ]);
});

function computeRawGroundTruth(database, { fromMs, toMs }) {
  const from = Number(fromMs);
  const to = Number(toMs);
  const input = {
    ...database.prepare(`
      SELECT
        COUNT(*) AS event_count,
        COUNT(DISTINCT device_id) AS device_count,
        COUNT(DISTINCT app_id) AS app_count,
        COALESCE(SUM(CASE WHEN event_type = 'candidate_accepted' THEN 1 ELSE 0 END), 0) AS candidate_accepted_count,
        COUNT(*) FILTER (WHERE (CASE WHEN event_type = 'candidate_accepted' THEN payload_json ->> '$.kind' END) = 'completion') AS completion_count,
        COUNT(*) FILTER (WHERE (CASE WHEN event_type = 'candidate_accepted' THEN payload_json ->> '$.kind' END) = 'correction') AS correction_count,
        COUNT(*) FILTER (WHERE (CASE WHEN event_type = 'candidate_accepted' THEN payload_json ->> '$.kind' END) = 'personal') AS personal_count,
        COUNT(*) FILTER (WHERE (CASE WHEN event_type = 'candidate_accepted' THEN payload_json ->> '$.kind' END) = 'mixed') AS mixed_count
      FROM input_events
      WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
    `).get(from, to)
  };
  const voice = {
    ...database.prepare(`
      SELECT
        COUNT(*) AS event_count,
        COUNT(DISTINCT session_id) AS session_count,
        COALESCE(SUM(CASE WHEN corrected_text IS NOT NULL AND length(corrected_text) > 0 THEN 1 ELSE 0 END), 0) AS correction_count,
        AVG(CASE
          WHEN final_text IS NOT NULL AND corrected_text IS NOT NULL
          THEN CASE WHEN final_text = corrected_text THEN 1.0 ELSE 0.0 END
        END) AS exact_final_match_rate
      FROM voice_events
      WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
    `).get(from, to)
  };
  const daily = database.prepare(`
    SELECT
      strftime('%Y-%m-%d', occurred_at_ms / 1000, 'unixepoch') AS day,
      COUNT(*) AS event_count
    FROM input_events
    WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
    GROUP BY day
    ORDER BY day
  `).all(from, to).map(r => ({ ...r }));
  const voiceDaily = database.prepare(`
    SELECT
      strftime('%Y-%m-%d', occurred_at_ms / 1000.0, 'unixepoch') AS day,
      COUNT(DISTINCT session_id) AS session_count,
      COUNT(*) FILTER (WHERE event_type = 'final_transcript') AS transcript_count,
      COALESCE(SUM(CASE WHEN corrected_text IS NOT NULL AND length(corrected_text) > 0 THEN 1 ELSE 0 END), 0) AS correction_count
    FROM voice_events
    WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
    GROUP BY day
    ORDER BY day
  `).all(from, to).map(r => ({ ...r }));
  const inputModels = database.prepare(`
    SELECT model_id, model_version,
      COUNT(*) AS event_count,
      MAX(occurred_at_ms) AS last_occurred_at_ms
    FROM input_events
    WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
      AND model_id IS NOT NULL
    GROUP BY model_id, model_version
    ORDER BY last_occurred_at_ms DESC, model_id, model_version
    LIMIT 100
  `).all(from, to).map(r => ({ ...r }));
  const voiceModels = database.prepare(`
    SELECT model_id, model_version,
      COUNT(*) AS session_count,
      MAX(started_at_ms) AS last_started_at_ms
    FROM voice_sessions
    WHERE started_at_ms >= ? AND started_at_ms < ?
      AND model_id IS NOT NULL
    GROUP BY model_id, model_version
    ORDER BY last_started_at_ms DESC, model_id, model_version
    LIMIT 100
  `).all(from, to).map(r => ({ ...r }));
  return {
    protocol: 'jizhu-input.osmat.v1',
    from_ms: from,
    to_ms: to,
    statistics: {
      from_ms: from,
      to_ms: to,
      input,
      voice,
      daily,
      voice_daily: voiceDaily
    },
    input_models: inputModels,
    voice_models: voiceModels,
    training_datasets: []
  };
}

function normalizeOverview(overview) {
  return {
    ...overview,
    statistics: {
      ...overview.statistics,
      input: { ...overview.statistics.input },
      voice: { ...overview.statistics.voice },
      daily: overview.statistics.daily.map(r => ({ ...r })),
      voice_daily: overview.statistics.voice_daily.map(r => ({ ...r }))
    },
    input_models: overview.input_models.map(r => ({ ...r })),
    voice_models: overview.voice_models.map(r => ({ ...r })),
    training_datasets: overview.training_datasets.map(r => ({ ...r }))
  };
}

test('rollup queries match raw-table ground truth across full-day, partial-day, sub-day, negative, replay, NULL, and midnight-crossing cases', t => {
  const { directory, database } = createTestDatabase();
  t.after(() => {
    closeDatabase(database);
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const DAY = 86_400_000;
  const HOUR = 3_600_000;
  const d0 = Date.parse('2026-12-18T00:00:00.000Z');
  const d1 = d0 + DAY;
  const d2 = d0 + 2 * DAY;
  const d3 = d0 + 3 * DAY;

  // Input events across 4 UTC days with overlapping devices/apps, NULL fields, out-of-order ingestion, and duplicate replays
  const inputEvents = [
    { event_id: 'p-1', event_type: 'candidate_accepted', device_id: 'dev-a', app_id: 'app-1', occurred_at_ms: d0 + 2 * HOUR, model_id: 'librime', model_version: '1.16.1', payload: { kind: 'completion' } },
    { event_id: 'p-2', event_type: 'candidate_accepted', device_id: 'dev-b', app_id: null, occurred_at_ms: d0 + 22 * HOUR, model_id: 'librime', model_version: null, payload: { kind: 'correction' } },
    // Out-of-order: later timestamp inserted before earlier timestamp on d1
    { event_id: 'p-3', event_type: 'candidate_accepted', device_id: 'dev-a', app_id: 'app-2', occurred_at_ms: d1 + 18 * HOUR, model_id: 'librime', model_version: '1.16.1', payload: { kind: 'personal' } },
    { event_id: 'p-4', event_type: 'candidate_accepted', device_id: 'dev-c', app_id: 'app-1', occurred_at_ms: d1 + 6 * HOUR, model_id: 'librime', model_version: '1.16.1', payload: { kind: 'mixed' } },
    { event_id: 'p-5', event_type: 'key_pressed', device_id: 'dev-a', app_id: 'app-3', occurred_at_ms: d2 + 12 * HOUR, model_id: null, model_version: null, payload: { kind: 'completion' } },
    { event_id: 'p-6', event_type: 'candidate_accepted', device_id: 'dev-b', app_id: null, occurred_at_ms: d3 + 4 * HOUR, model_id: 'jizhu-core', model_version: '0.8.2', payload: { kind: 'pinyin' } },
    { event_id: 'p-7', event_type: 'candidate_accepted', device_id: 'dev-d', app_id: 'app-4', occurred_at_ms: d3 + 20 * HOUR, model_id: 'librime', model_version: null, payload: { kind: 'mixed' } },
    // Negative timestamp event
    { event_id: 'p-neg', event_type: 'candidate_accepted', device_id: 'dev-neg', app_id: 'app-neg', occurred_at_ms: -1, model_id: 'legacy', model_version: null, payload: { kind: 'completion' } }
  ];
  for (const ev of inputEvents) {
    assert.equal(insertInputEvent(database, ev).created, true);
  }
  // Idempotent duplicate replay must not double-count rollups
  assert.equal(insertInputEvent(database, inputEvents[0]).created, false);
  // Conflicting replay must fail without modifying rollups
  assert.throws(() => insertInputEvent(database, { ...inputEvents[0], device_id: 'dev-conflict' }), /different content/);

  // Voice sessions including one crossing UTC midnight (d0 -> d1 -> d2) and NULL model_version
  createVoiceSession(database, { session_id: 'vs-cross', device_id: 'dev-a', started_at_ms: d0 + 23 * HOUR, model_id: 'vosk-zh', model_version: null });
  // Idempotent duplicate replay + conflict on voice session
  assert.equal(createVoiceSession(database, { session_id: 'vs-cross', device_id: 'dev-a', started_at_ms: d0 + 23 * HOUR, model_id: 'vosk-zh', model_version: null }).created, false);
  assert.throws(() => createVoiceSession(database, { session_id: 'vs-cross', device_id: 'dev-other', started_at_ms: d0 + 23 * HOUR, model_id: 'vosk-zh', model_version: null }), /different content/);

  createVoiceSession(database, { session_id: 'vs-d2-late', device_id: 'dev-b', started_at_ms: d2 + 15 * HOUR, model_id: 'vosk-zh', model_version: '0.22' });
  createVoiceSession(database, { session_id: 'vs-d2-early', device_id: 'dev-b', started_at_ms: d2 + 5 * HOUR, model_id: 'vosk-zh', model_version: '0.22' });
  createVoiceSession(database, { session_id: 'vs-d3', device_id: 'dev-c', started_at_ms: d3 + 3 * HOUR, model_id: null, model_version: null });

  const voiceEvents = [
    // vs-cross spans d0, d1, and d2!
    ['vs-cross', { event_id: 've-1', event_type: 'final_transcript', occurred_at_ms: d0 + 23 * HOUR + 1000, final_text: '记住' }],
    ['vs-cross', { event_id: 've-2', event_type: 'user_correction', occurred_at_ms: d1 + 1000, final_text: '记住', corrected_text: '机杼' }],
    ['vs-cross', { event_id: 've-3', event_type: 'user_correction', occurred_at_ms: d1 + 2000, final_text: '机杼', corrected_text: '机杼' }],
    ['vs-cross', { event_id: 've-4', event_type: 'session_completed', occurred_at_ms: d2 + 1000 }],
    ['vs-d2-late', { event_id: 've-5', event_type: 'user_correction', occurred_at_ms: d2 + 15 * HOUR + 1000, final_text: '测试', corrected_text: '测试' }],
    ['vs-d3', { event_id: 've-6', event_type: 'user_correction', occurred_at_ms: d3 + 3 * HOUR + 1000, final_text: null, corrected_text: '补录' }]
  ];
  for (const [sid, ev] of voiceEvents) {
    assert.equal(insertVoiceEvent(database, sid, ev).created, true);
  }
  // Idempotent duplicate replay + conflict on voice event
  assert.equal(insertVoiceEvent(database, voiceEvents[1][0], voiceEvents[1][1]).created, false);
  assert.throws(() => insertVoiceEvent(database, voiceEvents[1][0], { ...voiceEvents[1][1], corrected_text: '不同' }), /different content/);

  // Test a wide matrix of time windows against raw ground truth
  const windows = [
    // Full-day windows (pure rollup)
    { name: 'full 4 days', fromMs: d0, toMs: d3 + DAY },
    { name: 'full single day d1', fromMs: d1, toMs: d2 },
    { name: 'full 2 days d1..d2', fromMs: d1, toMs: d3 },
    // Partial-day boundaries (left-only, right-only, both sides)
    { name: 'left boundary + full days', fromMs: d0 + 12 * HOUR, toMs: d3 },
    { name: 'full days + right boundary', fromMs: d1, toMs: d3 + 12 * HOUR },
    { name: 'both left and right boundaries', fromMs: d0 + 12 * HOUR, toMs: d3 + 12 * HOUR },
    { name: 'empty left boundary + full days', fromMs: d0 + 23 * HOUR + 30 * 60_000, toMs: d2 },
    { name: 'full days + empty right boundary', fromMs: d1, toMs: d3 + 1 * HOUR },
    { name: 'both empty boundaries around full day', fromMs: d0 + 23 * HOUR + 30 * 60_000, toMs: d2 + 500 },
    { name: 'tight boundaries around midnight crossing', fromMs: d0 + 23 * HOUR, toMs: d2 + 2000 },
    // Sub-day windows (raw fallback)
    { name: 'sub-day single UTC day', fromMs: d1 + 1 * HOUR, toMs: d1 + 20 * HOUR },
    { name: 'sub-day crossing midnight without full day', fromMs: d0 + 20 * HOUR, toMs: d1 + 10 * HOUR },
    // Empty ranges
    { name: 'empty equal', fromMs: d1, toMs: d1 },
    { name: 'empty inverted', fromMs: d2, toMs: d1 },
    // Negative timestamp fallback
    { name: 'negative start into positive', fromMs: -DAY, toMs: d1 },
    // Epoch 0 start (must not include -1 event)
    { name: 'epoch 0 to d0', fromMs: 0, toMs: d0 }
  ];

  for (const w of windows) {
    const actualOverview = normalizeOverview(getOsmatOverview(database, w));
    const expectedOverview = computeRawGroundTruth(database, w);
    assert.deepEqual(actualOverview, expectedOverview, `overview mismatch for window: ${w.name}`);

    const actualStats = {
      ...getStatistics(database, w),
      input: { ...getStatistics(database, w).input },
      voice: { ...getStatistics(database, w).voice },
      daily: getStatistics(database, w).daily.map(r => ({ ...r })),
      voice_daily: getStatistics(database, w).voice_daily.map(r => ({ ...r }))
    };
    assert.deepEqual(actualStats, expectedOverview.statistics, `statistics mismatch for window: ${w.name}`);
  }

  // Explicit check: vs-cross counted once in voice.session_count across d0..d2, but on each day in voice_daily
  const crossStats = getStatistics(database, { fromMs: d0 + 20 * HOUR, toMs: d2 + 5 * HOUR });
  assert.equal(crossStats.voice.session_count, 1);
  assert.deepEqual(
    crossStats.voice_daily.map(r => ({ day: r.day, session_count: r.session_count })),
    [
      { day: '2026-12-18', session_count: 1 },
      { day: '2026-12-19', session_count: 1 },
      { day: '2026-12-20', session_count: 1 }
    ]
  );
});

test('rollup model queries preserve NULL-first tie-breaking order and LIMIT 100 truncation', t => {
  const { directory, database } = createTestDatabase();
  t.after(() => {
    closeDatabase(database);
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const DAY = 86_400_000;
  const d0 = Date.parse('2026-12-20T00:00:00.000Z');
  const tiedTs = d0 + 10_000;

  // Insert 105 distinct (model_id, model_version) pairs with tied timestamps and NULL versions
  insertInputEvent(database, {
    event_id: 'tie-null',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    occurred_at_ms: tiedTs,
    model_id: 'model-000',
    model_version: null
  });
  insertInputEvent(database, {
    event_id: 'tie-str',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    occurred_at_ms: tiedTs,
    model_id: 'model-000',
    model_version: 'a'
  });
  for (let i = 1; i <= 104; i++) {
    const id = `model-${String(i).padStart(3, '0')}`;
    insertInputEvent(database, {
      event_id: `ie-limit-${i}`,
      event_type: 'candidate_accepted',
      device_id: 'dev-1',
      occurred_at_ms: tiedTs,
      model_id: id,
      model_version: '1.0'
    });
    createVoiceSession(database, {
      session_id: `vs-limit-${i}`,
      device_id: 'dev-1',
      started_at_ms: tiedTs,
      model_id: id,
      model_version: i === 1 ? null : '1.0'
    });
  }

  for (const range of [
    { fromMs: d0, toMs: d0 + DAY },
    { fromMs: d0 - 1000, toMs: d0 + DAY + 1000 }
  ]) {
    const actual = normalizeOverview(getOsmatOverview(database, range));
    const expected = computeRawGroundTruth(database, range);
    assert.equal(actual.input_models.length, 100);
    assert.equal(actual.voice_models.length, 100);
    assert.equal(actual.input_models[0].model_id, 'model-000');
    assert.equal(actual.input_models[0].model_version, null);
    assert.equal(actual.input_models[1].model_id, 'model-000');
    assert.equal(actual.input_models[1].model_version, 'a');
    assert.deepEqual(actual.input_models, expected.input_models);
    assert.deepEqual(actual.voice_models, expected.voice_models);
  }
});

test('openDatabase backfills rollups once for pre-populated legacy databases without duplicating on reopen', t => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-legacy-'));
  let legacyDb = null;
  let migrated = null;
  let reopened = null;
  t.after(() => {
    if (reopened) {
      closeDatabase(reopened);
      reopened = null;
    }
    if (migrated) {
      closeDatabase(migrated);
      migrated = null;
    }
    if (legacyDb) {
      legacyDb.close();
      legacyDb = null;
    }
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const DAY = 86_400_000;
  const d0 = Date.parse('2026-12-19T00:00:00.000Z');
  const d1 = d0 + DAY;

  // Create a legacy database containing only raw tables (no rollup tables or rollup_meta)
  legacyDb = new DatabaseSync(path.join(directory, 'jizhu.sqlite'));
  legacyDb.exec(`
    CREATE TABLE input_events (
      event_id TEXT PRIMARY KEY,
      event_type TEXT NOT NULL,
      device_id TEXT NOT NULL,
      session_id TEXT,
      app_id TEXT,
      language TEXT,
      occurred_at_ms INTEGER NOT NULL,
      received_at_ms INTEGER NOT NULL,
      timezone TEXT,
      model_id TEXT,
      model_version TEXT,
      payload_json TEXT NOT NULL
    ) STRICT;

    CREATE TABLE voice_sessions (
      session_id TEXT PRIMARY KEY,
      device_id TEXT NOT NULL,
      app_id TEXT,
      language TEXT,
      started_at_ms INTEGER NOT NULL,
      ended_at_ms INTEGER,
      model_id TEXT,
      model_version TEXT,
      status TEXT NOT NULL
    ) STRICT;

    CREATE TABLE voice_events (
      event_id TEXT PRIMARY KEY,
      session_id TEXT NOT NULL REFERENCES voice_sessions(session_id),
      event_type TEXT NOT NULL,
      occurred_at_ms INTEGER NOT NULL,
      received_at_ms INTEGER NOT NULL,
      streaming_text TEXT,
      final_text TEXT,
      corrected_text TEXT,
      payload_json TEXT NOT NULL
    ) STRICT;
  `);

  legacyDb.prepare(`
    INSERT INTO input_events VALUES
      ('leg-1', 'candidate_accepted', 'dev-1', NULL, 'app-1', 'zh-CN', ?, ?, 'UTC', 'librime', '1.16.1', '{"kind":"completion"}'),
      ('leg-2', 'candidate_accepted', 'dev-1', NULL, NULL, 'zh-CN', ?, ?, 'UTC', 'librime', NULL, '{"kind":"correction"}'),
      ('leg-3', 'candidate_accepted', 'dev-2', NULL, 'app-2', 'zh-CN', ?, ?, 'UTC', 'jizhu-core', '0.8.2', '{"kind":"mixed"}'),
      ('leg-neg', 'candidate_accepted', 'dev-neg', NULL, 'app-neg', 'zh-CN', -500, -400, 'UTC', 'old', NULL, '{"kind":"personal"}')
  `).run(d0 + 1000, d0 + 1100, d0 + 2000, d0 + 2100, d1 + 1000, d1 + 1100);

  legacyDb.prepare(`
    INSERT INTO voice_sessions VALUES
      ('leg-vs-1', 'dev-1', 'app-1', 'zh-CN', ?, ?, 'vosk-zh', '0.22', 'completed'),
      ('leg-vs-2', 'dev-2', NULL, 'zh-CN', ?, NULL, 'vosk-zh', NULL, 'active')
  `).run(d0 + 500, d1 + 500, d1 + 2000);

  legacyDb.prepare(`
    INSERT INTO voice_events VALUES
      ('leg-ve-1', 'leg-vs-1', 'final_transcript', ?, ?, NULL, '记住', NULL, '{}'),
      ('leg-ve-2', 'leg-vs-1', 'user_correction', ?, ?, NULL, '记住', '机杼', '{}'),
      ('leg-ve-3', 'leg-vs-2', 'user_correction', ?, ?, NULL, '机杼', '机杼', '{}')
  `).run(d0 + 600, d0 + 700, d1 + 400, d1 + 500, d1 + 2500, d1 + 2600);
  legacyDb.close();
  legacyDb = null;

  // First open triggers one-time backfill
  migrated = openDatabase(directory);
  const fullRange = { fromMs: d0, toMs: d1 + DAY };
  const partialRange = { fromMs: d0 + 1500, toMs: d1 + DAY };
  const expectedFull = computeRawGroundTruth(migrated, fullRange);
  const expectedPartial = computeRawGroundTruth(migrated, partialRange);
  assert.deepEqual(normalizeOverview(getOsmatOverview(migrated, fullRange)), expectedFull);
  assert.deepEqual(normalizeOverview(getOsmatOverview(migrated, partialRange)), expectedPartial);
  assert.equal(migrated.prepare("SELECT value FROM rollup_meta WHERE key = 'daily_rollups_v1'").get().value, '1');
  closeDatabase(migrated);
  migrated = null;

  // Second open must NOT duplicate counts
  reopened = openDatabase(directory);
  assert.deepEqual(normalizeOverview(getOsmatOverview(reopened, fullRange)), expectedFull);
  assert.deepEqual(normalizeOverview(getOsmatOverview(reopened, partialRange)), expectedPartial);
});

test('rollups stay consistent across upgrade, rollback raw writes, and re-upgrade', t => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-rollback-'));
  const openHandles = [];
  t.after(() => {
    while (openHandles.length > 0) {
      const handle = openHandles.pop();
      try {
        handle.close();
      } catch {
        // Ignore already-closed handles during cleanup.
      }
    }
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const DAY = 86_400_000;
  const HOUR = 3_600_000;
  const d0 = Date.parse('2026-12-20T00:00:00.000Z');
  const d1 = d0 + DAY;

  // Step 1: Upgrade (new service opens DB, installs triggers, writes events)
  const upgraded = openDatabase(directory);
  openHandles.push(upgraded);

  insertInputEvent(upgraded, {
    event_id: 'rb-ie-new',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    app_id: 'app-1',
    occurred_at_ms: d0 + 2 * HOUR,
    model_id: 'librime',
    model_version: '1.16.1',
    payload: { kind: 'completion' }
  });
  createVoiceSession(upgraded, {
    session_id: 'rb-vs-new',
    device_id: 'dev-1',
    started_at_ms: d0 + 3 * HOUR,
    model_id: 'vosk-zh',
    model_version: '0.22'
  });
  insertVoiceEvent(upgraded, 'rb-vs-new', {
    event_id: 'rb-ve-new',
    event_type: 'user_correction',
    occurred_at_ms: d0 + 3 * HOUR + 1000,
    final_text: '记住',
    corrected_text: '机杼'
  });
  closeDatabase(upgraded);
  openHandles.pop();

  // Step 2: Rollback to old writer (writes directly to raw tables without touching rollups)
  const rolledBack = new DatabaseSync(path.join(directory, 'jizhu.sqlite'));
  openHandles.push(rolledBack);
  rolledBack.exec('PRAGMA foreign_keys = ON;');
  rolledBack.prepare(`
    INSERT INTO input_events VALUES
      ('rb-ie-old-same-day', 'candidate_accepted', 'dev-2', NULL, 'app-2', 'zh-CN', ?, ?, 'UTC', 'librime', '1.16.1', '{"kind":"correction"}'),
      ('rb-ie-old-next-day', 'candidate_accepted', 'dev-1', NULL, NULL, 'zh-CN', ?, ?, 'UTC', 'jizhu-core', NULL, '{"kind":"mixed"}')
  `).run(d0 + 5 * HOUR, d0 + 5 * HOUR + 50, d1 + 1 * HOUR, d1 + 1 * HOUR + 50);
  rolledBack.prepare(`
    INSERT INTO voice_sessions VALUES
      ('rb-vs-old', 'dev-2', NULL, 'zh-CN', ?, NULL, 'vosk-zh', NULL, 'active')
  `).run(d0 + 6 * HOUR);
  rolledBack.prepare(`
    INSERT INTO voice_events VALUES
      ('rb-ve-old', 'rb-vs-old', 'final_transcript', ?, ?, NULL, '机杼', '机杼', '{}')
  `).run(d0 + 6 * HOUR + 500, d0 + 6 * HOUR + 600);
  rolledBack.close();
  openHandles.pop();

  // Step 3: Re-upgrade (new service reopens DB)
  const reupgraded = openDatabase(directory);
  openHandles.push(reupgraded);

  const sameDayFull = { fromMs: d0, toMs: d1 };
  const sameDayPartial = { fromMs: d0 + HOUR, toMs: d0 + 12 * HOUR };
  const twoDaysFull = { fromMs: d0, toMs: d1 + DAY };

  for (const range of [sameDayFull, sameDayPartial, twoDaysFull]) {
    const actual = normalizeOverview(getOsmatOverview(reupgraded, range));
    const expected = computeRawGroundTruth(reupgraded, range);
    assert.deepEqual(actual, expected);
  }
  assert.equal(getStatistics(reupgraded, sameDayFull).input.event_count, 2);
  assert.equal(getStatistics(reupgraded, sameDayFull).voice.event_count, 2);
  assert.equal(getStatistics(reupgraded, sameDayFull).voice.session_count, 2);
});

test('openDatabase detects rollup drift when rollup_meta is already set and rebuilds rollups and triggers', t => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-drift-'));
  const openHandles = [];
  t.after(() => {
    while (openHandles.length > 0) {
      const handle = openHandles.pop();
      try {
        handle.close();
      } catch {
        // Ignore already-closed handles during cleanup.
      }
    }
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const DAY = 86_400_000;
  const HOUR = 3_600_000;
  const d0 = Date.parse('2026-12-21T00:00:00.000Z');
  const d1 = d0 + DAY;

  const initial = openDatabase(directory);
  openHandles.push(initial);
  insertInputEvent(initial, {
    event_id: 'dr-ie-1',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    app_id: 'app-1',
    occurred_at_ms: d0 + HOUR,
    model_id: 'librime',
    model_version: '1.16.1',
    payload: { kind: 'completion' }
  });
  closeDatabase(initial);
  openHandles.pop();

  // Simulate an external/legacy writer that bypassed or dropped triggers while rollup_meta remained '1'
  const external = new DatabaseSync(path.join(directory, 'jizhu.sqlite'));
  openHandles.push(external);
  external.exec(`
    PRAGMA foreign_keys = ON;
    DROP TRIGGER trg_input_events_daily_rollup_insert;
    DROP TRIGGER trg_voice_sessions_daily_rollup_insert;
    DROP TRIGGER trg_voice_events_daily_rollup_insert;
  `);
  external.prepare(`
    INSERT INTO input_events VALUES
      ('dr-ie-2', 'candidate_accepted', 'dev-2', NULL, 'app-2', 'zh-CN', ?, ?, 'UTC', 'librime', NULL, '{"kind":"personal"}')
  `).run(d0 + 4 * HOUR, d0 + 4 * HOUR + 50);
  external.prepare(`
    INSERT INTO voice_sessions VALUES
      ('dr-vs-1', 'dev-2', NULL, 'zh-CN', ?, NULL, 'vosk-zh', '0.22', 'active')
  `).run(d0 + 5 * HOUR);
  external.prepare(`
    INSERT INTO voice_events VALUES
      ('dr-ve-1', 'dr-vs-1', 'final_transcript', ?, ?, NULL, '测试', '测试', '{}')
  `).run(d0 + 5 * HOUR + 100, d0 + 5 * HOUR + 200);
  external.close();
  openHandles.pop();

  // Reopen must detect drift, rebuild all rollups, and restore triggers
  const recovered = openDatabase(directory);
  openHandles.push(recovered);

  const fullDay = { fromMs: d0, toMs: d1 };
  assert.deepEqual(normalizeOverview(getOsmatOverview(recovered, fullDay)), computeRawGroundTruth(recovered, fullDay));
  assert.equal(getStatistics(recovered, fullDay).input.event_count, 2);
  assert.equal(getStatistics(recovered, fullDay).voice.event_count, 1);

  // Triggers were restored, so a subsequent direct raw insert stays in sync
  recovered.prepare(`
    INSERT INTO input_events VALUES
      ('dr-ie-3', 'candidate_accepted', 'dev-3', NULL, 'app-3', 'zh-CN', ?, ?, 'UTC', 'jizhu-core', '0.9.1', '{"kind":"mixed"}')
  `).run(d0 + 6 * HOUR, d0 + 6 * HOUR + 50);
  assert.deepEqual(normalizeOverview(getOsmatOverview(recovered, fullDay)), computeRawGroundTruth(recovered, fullDay));
  assert.equal(getStatistics(recovered, fullDay).input.event_count, 3);
});

test('generateTrainingSamples uses partial correction index and NOT EXISTS anti-join on incremental reruns', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));

  const day = 86_400_000;
  const baseMs = Date.parse('2026-12-20T00:00:00.000Z');
  const asOfMs = baseMs + 10 * day;

  createVoiceSession(database, {
    session_id: 'train-idx-s1',
    device_id: 'android-01',
    started_at_ms: baseMs,
    model_id: 'vosk',
    model_version: '0.22'
  });

  // Non-corrected events (should not be indexed by idx_voice_events_corrected_occurred)
  insertVoiceEvent(database, 'train-idx-s1', {
    event_id: 've-no-corr-null',
    event_type: 'final_transcript',
    occurred_at_ms: baseMs + day,
    final_text: '普通识别',
    corrected_text: null
  });
  database.prepare(`
    INSERT INTO voice_events (
      event_id, session_id, event_type, occurred_at_ms, received_at_ms,
      streaming_text, final_text, corrected_text, payload_json
    ) VALUES (?, 'train-idx-s1', 'user_correction', ?, ?, NULL, '空修正', '', '{}')
  `).run('ve-no-corr-empty', baseMs + 2 * day, baseMs + 2 * day + 50);
  // Corrected event with empty prediction (skipped by prediction.length === 0 guard)
  insertVoiceEvent(database, 'train-idx-s1', {
    event_id: 've-empty-pred',
    event_type: 'user_correction',
    occurred_at_ms: baseMs + 3 * day,
    streaming_text: null,
    final_text: null,
    corrected_text: '无预测文本'
  });
  // Valid initial corrections (one using final_text, one falling back to streaming_text)
  insertVoiceEvent(database, 'train-idx-s1', {
    event_id: 've-corr-1',
    event_type: 'user_correction',
    occurred_at_ms: baseMs + 4 * day,
    final_text: '记住',
    corrected_text: '机杼'
  });
  insertVoiceEvent(database, 'train-idx-s1', {
    event_id: 've-corr-2',
    event_type: 'user_correction',
    occurred_at_ms: asOfMs,
    streaming_text: '输入发',
    final_text: null,
    corrected_text: '输入法'
  });
  // Event after as_of_ms (must not be included)
  insertVoiceEvent(database, 'train-idx-s1', {
    event_id: 've-after-cutoff',
    event_type: 'user_correction',
    occurred_at_ms: asOfMs + 1,
    final_text: '未来',
    corrected_text: '未来修正'
  });

  // Capture EXPLAIN QUERY PLAN for the actual appendCorrections SELECT query
  const capturedPlans = [];
  const spy = {
    exec(sql) {
      return database.exec(sql);
    },
    prepare(sql) {
      if (sql.includes('FROM voice_events') && sql.includes('NOT EXISTS')) {
        capturedPlans.push(
          database.prepare(`EXPLAIN QUERY PLAN ${sql}`).all().map(row => row.detail)
        );
      }
      return database.prepare(sql);
    }
  };

  // Initial generation
  const first = generateTrainingSamples(spy, {
    dataset_version: 'ds-partial-idx-v1',
    as_of_ms: asOfMs,
    half_life_days: 3
  }, asOfMs);
  assert.deepEqual(first, {
    dataset_version: 'ds-partial-idx-v1',
    as_of_ms: asOfMs,
    half_life_days: 3,
    inserted: 2
  });

  assert.equal(capturedPlans.length, 1);
  const planLines = capturedPlans[0];
  assert.ok(
    planLines.some(line => line.includes('INDEX idx_voice_events_corrected_occurred')),
    `expected appendCorrections query plan to use idx_voice_events_corrected_occurred, got: ${planLines.join(' | ')}`
  );
  assert.ok(
    planLines.some(line => line.includes('SEARCH s USING') && line.includes('source_event_id=? AND dataset_version=?')),
    `expected NOT EXISTS subquery to use training_samples unique index, got: ${planLines.join(' | ')}`
  );
  assert.equal(
    planLines.some(line => line.includes('USE TEMP B-TREE')),
    false,
    `expected no temp B-tree in appendCorrections query plan, got: ${planLines.join(' | ')}`
  );

  // Incremental rerun with no new corrections returns inserted: 0
  const rerunEmpty = generateTrainingSamples(database, {
    dataset_version: 'ds-partial-idx-v1'
  }, asOfMs + 1000);
  assert.deepEqual(rerunEmpty, {
    dataset_version: 'ds-partial-idx-v1',
    as_of_ms: asOfMs,
    half_life_days: 3,
    inserted: 0
  });

  // Late-arriving correction with older occurred_at_ms is inserted with exact weight and ordering
  insertVoiceEvent(database, 'train-idx-s1', {
    event_id: 've-corr-late',
    event_type: 'user_correction',
    occurred_at_ms: baseMs + 7 * day,
    final_text: '迟到',
    corrected_text: '迟到修正'
  });

  const rerunLate = generateTrainingSamples(database, {
    dataset_version: 'ds-partial-idx-v1'
  }, asOfMs + 2000);
  assert.deepEqual(rerunLate, {
    dataset_version: 'ds-partial-idx-v1',
    as_of_ms: asOfMs,
    half_life_days: 3,
    inserted: 1
  });

  const samples = listTrainingSamples(database, { datasetVersion: 'ds-partial-idx-v1' });
  assert.deepEqual(
    samples.map(s => ({
      source_event_id: s.source_event_id,
      sample_at_ms: s.sample_at_ms,
      prediction: s.prediction,
      target: s.target,
      time_weight: s.time_weight
    })),
    [
      {
        source_event_id: 've-corr-1',
        sample_at_ms: baseMs + 4 * day,
        prediction: '记住',
        target: '机杼',
        time_weight: 0.25
      },
      {
        source_event_id: 've-corr-late',
        sample_at_ms: baseMs + 7 * day,
        prediction: '迟到',
        target: '迟到修正',
        time_weight: 0.5
      },
      {
        source_event_id: 've-corr-2',
        sample_at_ms: asOfMs,
        prediction: '输入发',
        target: '输入法',
        time_weight: 1
      }
    ]
  );

  // Subsequent rerun is again idempotent
  assert.equal(generateTrainingSamples(database, { dataset_version: 'ds-partial-idx-v1' }, asOfMs + 3000).inserted, 0);

  // A different dataset_version still imports all three corrections independently
  const otherDataset = generateTrainingSamples(database, {
    dataset_version: 'ds-partial-idx-v2',
    as_of_ms: asOfMs,
    half_life_days: 3
  }, asOfMs + 4000);
  assert.equal(otherDataset.inserted, 3);
});

test('listTrainingSamples filters by datasetVersion and returns all datasets when unfiltered', t => {
  const { directory, database } = createTestDatabase();
  t.after(() => {
    closeDatabase(database);
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');
  createVoiceSession(database, {
    session_id: 'vs-train-filter',
    device_id: 'android-01',
    started_at_ms: baseMs,
    model_id: 'vosk-zh',
    model_version: '0.22'
  });
  insertVoiceEvent(database, 'vs-train-filter', {
    event_id: 've-train-1',
    event_type: 'user_correction',
    occurred_at_ms: baseMs + 1000,
    final_text: '记住',
    corrected_text: '机杼'
  });
  generateTrainingSamples(database, {
    dataset_version: 'ds-v1',
    as_of_ms: baseMs + 2000,
    half_life_days: 30
  });
  insertVoiceEvent(database, 'vs-train-filter', {
    event_id: 've-train-2',
    event_type: 'user_correction',
    occurred_at_ms: baseMs + 3000,
    final_text: '测试',
    corrected_text: '测试修正'
  });
  generateTrainingSamples(database, {
    dataset_version: 'ds-v2',
    as_of_ms: baseMs + 4000,
    half_life_days: 45
  });

  const filteredV1 = listTrainingSamples(database, { datasetVersion: 'ds-v1' });
  assert.equal(filteredV1.length, 1);
  assert.equal(filteredV1[0].dataset_version, 'ds-v1');
  assert.equal(filteredV1[0].model_id, 'vosk-zh');
  assert.equal(filteredV1[0].model_version, '0.22');
  assert.equal(filteredV1[0].half_life_days, 30);

  const filteredV2 = listTrainingSamples(database, { datasetVersion: 'ds-v2' });
  assert.equal(filteredV2.length, 2);
  assert.ok(filteredV2.every(s => s.dataset_version === 'ds-v2'));

  const unfiltered = listTrainingSamples(database);
  assert.equal(unfiltered.length, 3);
  assert.deepEqual(unfiltered.map(s => s.dataset_version).sort(), ['ds-v1', 'ds-v2', 'ds-v2']);

  assert.deepEqual(listTrainingSamples(database, { datasetVersion: 'ds-missing' }), []);
});

test('listInputEvents uses device-leading composite indexes without temp B-tree', t => {
  const { directory, database } = createTestDatabase();
  t.after(() => {
    closeDatabase(database);
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const explainListInputEvents = options => {
    const plans = [];
    const spy = {
      prepare(sql) {
        const stmt = database.prepare(sql);
        return {
          all(...params) {
            plans.push(
              database.prepare(`EXPLAIN QUERY PLAN ${sql}`).all(...params).map(row => row.detail)
            );
            return stmt.all(...params);
          }
        };
      }
    };
    listInputEvents(spy, options);
    assert.equal(plans.length, 1);
    return plans[0];
  };

  const range = { fromMs: 0, toMs: Date.parse('2026-12-31T00:00:00.000Z'), limit: 50 };

  const deviceOnlyPlan = explainListInputEvents({ ...range, deviceId: 'dev-a' });
  assert.ok(
    deviceOnlyPlan.some(line => line.includes('USING INDEX idx_input_events_device_occurred_id')),
    `expected device_id-only plan to use idx_input_events_device_occurred_id, got: ${deviceOnlyPlan.join(' | ')}`
  );
  assert.equal(
    deviceOnlyPlan.some(line => line.includes('USE TEMP B-TREE')),
    false,
    `expected device_id-only plan to avoid temp B-tree, got: ${deviceOnlyPlan.join(' | ')}`
  );

  const deviceAndTypePlan = explainListInputEvents({
    ...range,
    deviceId: 'dev-a',
    eventType: 'candidate_accepted'
  });
  assert.ok(
    deviceAndTypePlan.some(line => line.includes('USING INDEX idx_input_events_device_type_occurred_id')),
    `expected device_id + event_type plan to use idx_input_events_device_type_occurred_id, got: ${deviceAndTypePlan.join(' | ')}`
  );
  assert.equal(
    deviceAndTypePlan.some(line => line.includes('USE TEMP B-TREE')),
    false,
    `expected device_id + event_type plan to avoid temp B-tree, got: ${deviceAndTypePlan.join(' | ')}`
  );

  const typeOnlyPlan = explainListInputEvents({ ...range, eventType: 'candidate_accepted' });
  assert.ok(
    typeOnlyPlan.some(line => line.includes('USING INDEX idx_input_events_type_occurred_id')),
    `expected event_type-only plan to use idx_input_events_type_occurred_id, got: ${typeOnlyPlan.join(' | ')}`
  );
  assert.equal(
    typeOnlyPlan.some(line => line.includes('USE TEMP B-TREE')),
    false,
    `expected event_type-only plan to avoid temp B-tree, got: ${typeOnlyPlan.join(' | ')}`
  );
});

test('listInputEvents preserves occurred_at_ms ASC, event_id ASC ordering and LIMIT across devices, types, and equal timestamps', t => {
  const { directory, database } = createTestDatabase();
  t.after(() => {
    closeDatabase(database);
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const t1 = Date.parse('2026-12-20T12:00:00.000Z');
  const t2 = t1 + 1000;
  const t3 = t1 + 2000;

  // Insert intentionally out of (occurred_at_ms, event_id) order across devices and event types
  const fixtures = [
    { event_id: 'ev-d1-t1-c', event_type: 'candidate_accepted', device_id: 'dev-1', occurred_at_ms: t1 },
    { event_id: 'ev-d1-t1-a', event_type: 'key_session', device_id: 'dev-1', occurred_at_ms: t1 },
    { event_id: 'ev-d2-t1-b', event_type: 'candidate_accepted', device_id: 'dev-2', occurred_at_ms: t1 },
    { event_id: 'ev-d1-t1-b', event_type: 'candidate_accepted', device_id: 'dev-1', occurred_at_ms: t1 },
    { event_id: 'ev-d1-t2-b', event_type: 'candidate_accepted', device_id: 'dev-1', occurred_at_ms: t2 },
    { event_id: 'ev-d1-t2-a', event_type: 'candidate_accepted', device_id: 'dev-1', occurred_at_ms: t2 },
    { event_id: 'ev-d2-t2-a', event_type: 'key_session', device_id: 'dev-2', occurred_at_ms: t2 },
    { event_id: 'ev-d1-t3-a', event_type: 'candidate_accepted', device_id: 'dev-1', occurred_at_ms: t3 }
  ];

  for (const item of fixtures) {
    insertInputEvent(database, {
      ...item,
      app_id: 'app.test',
      payload: { kind: 'pinyin' }
    });
  }

  const range = { fromMs: t1, toMs: t3 + 1 };

  // device_id only: all event types for dev-1 ordered by occurred_at_ms ASC, event_id ASC
  const dev1All = listInputEvents(database, { ...range, deviceId: 'dev-1', limit: 20 });
  assert.deepEqual(
    dev1All.map(e => e.event_id),
    ['ev-d1-t1-a', 'ev-d1-t1-b', 'ev-d1-t1-c', 'ev-d1-t2-a', 'ev-d1-t2-b', 'ev-d1-t3-a']
  );

  // device_id only with LIMIT truncation inside equal-timestamp ties
  const dev1Limited = listInputEvents(database, { ...range, deviceId: 'dev-1', limit: 4 });
  assert.deepEqual(
    dev1Limited.map(e => e.event_id),
    ['ev-d1-t1-a', 'ev-d1-t1-b', 'ev-d1-t1-c', 'ev-d1-t2-a']
  );

  // device_id + event_type: only candidate_accepted for dev-1
  const dev1Accepted = listInputEvents(database, {
    ...range,
    deviceId: 'dev-1',
    eventType: 'candidate_accepted',
    limit: 20
  });
  assert.deepEqual(
    dev1Accepted.map(e => e.event_id),
    ['ev-d1-t1-b', 'ev-d1-t1-c', 'ev-d1-t2-a', 'ev-d1-t2-b', 'ev-d1-t3-a']
  );

  // device_id + event_type with LIMIT truncation inside equal-timestamp ties
  const dev1AcceptedLimited = listInputEvents(database, {
    ...range,
    deviceId: 'dev-1',
    eventType: 'candidate_accepted',
    limit: 3
  });
  assert.deepEqual(
    dev1AcceptedLimited.map(e => e.event_id),
    ['ev-d1-t1-b', 'ev-d1-t1-c', 'ev-d1-t2-a']
  );

  // Half-open time bound [fromMs, toMs) excludes t3 when toMs = t3
  const dev1Bounded = listInputEvents(database, {
    fromMs: t1,
    toMs: t3,
    deviceId: 'dev-1',
    eventType: 'candidate_accepted',
    limit: 20
  });
  assert.deepEqual(
    dev1Bounded.map(e => e.event_id),
    ['ev-d1-t1-b', 'ev-d1-t1-c', 'ev-d1-t2-a', 'ev-d1-t2-b']
  );
});

test('openDatabase configures WAL journal_mode and preserves default FULL synchronous mode on new and reopened databases', t => {
  const { directory, database } = createTestDatabase();
  try {
    assert.equal(database.prepare('PRAGMA journal_mode').get().journal_mode.toLowerCase(), 'wal');
    assert.equal(database.prepare('PRAGMA synchronous').get().synchronous, 2);
  } finally {
    closeDatabase(database);
  }

  const reopened = openDatabase(directory);
  t.after(() => closeDatabase(reopened));
  assert.equal(reopened.prepare('PRAGMA journal_mode').get().journal_mode.toLowerCase(), 'wal');
  assert.equal(reopened.prepare('PRAGMA synchronous').get().synchronous, 2);
});

test('openDatabase idempotently migrates legacy habit_devices table with display_name and platform while preserving rows', t => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-legacy-devices-'));
  const sqlitePath = path.join(directory, 'jizhu.sqlite');
  const legacy = new DatabaseSync(sqlitePath);
  legacy.exec(`
    CREATE TABLE habit_devices (
      device_id TEXT PRIMARY KEY,
      last_seen_ms INTEGER NOT NULL,
      enabled INTEGER NOT NULL DEFAULT 1
    ) STRICT;
    INSERT INTO habit_devices (device_id, last_seen_ms, enabled) VALUES
      ('windows-a1b2c3', 1766230215860, 1),
      ('550e8400-e29b-41d4-a716-446655440000', 1766230215000, 0);
  `);
  legacy.close();

  const migrated = openDatabase(directory);
  try {
    const columns = migrated.prepare('PRAGMA table_info(habit_devices)').all().map(col => col.name);
    assert.ok(columns.includes('display_name'));
    assert.ok(columns.includes('platform'));

    const rows = migrated.prepare('SELECT device_id, last_seen_ms, enabled, display_name, platform FROM habit_devices ORDER BY last_seen_ms DESC').all();
    assert.deepEqual(rows.map(row => ({ ...row })), [
      { device_id: 'windows-a1b2c3', last_seen_ms: 1766230215860, enabled: 1, display_name: null, platform: null },
      { device_id: '550e8400-e29b-41d4-a716-446655440000', last_seen_ms: 1766230215000, enabled: 0, display_name: null, platform: null }
    ]);

    migrated.prepare('UPDATE habit_devices SET display_name = ?, platform = ? WHERE device_id = ?')
      .run('Work Laptop', 'windows', 'windows-a1b2c3');
  } finally {
    closeDatabase(migrated);
  }

  // Reopening is idempotent and preserves migrated metadata.
  const reopened = openDatabase(directory);
  t.after(() => closeDatabase(reopened));
  const row = reopened.prepare('SELECT device_id, display_name, platform, enabled FROM habit_devices WHERE device_id = ?').get('windows-a1b2c3');
  assert.deepEqual({ ...row }, { device_id: 'windows-a1b2c3', display_name: 'Work Laptop', platform: 'windows', enabled: 1 });
});

function rawSelectionSamplesGroundTruth(database, { fromMs, toMs, limit }) {
  return database.prepare(`
    SELECT event_id, occurred_at_ms, received_at_ms, model_id, model_version,
      payload_json ->> '$.input' AS input, payload_json ->> '$.candidate' AS candidate,
      COALESCE(payload_json ->> '$.spelling', payload_json ->> '$.input') AS spelling,
      COALESCE(payload_json ->> '$.kind', 'pinyin') AS kind,
      payload_json ->> '$.ranker_version' AS ranker_version
    FROM input_events
    WHERE event_type = 'candidate_accepted' AND occurred_at_ms >= ? AND occurred_at_ms < ?
      AND json_type(payload_json, '$.input') = 'text' AND length(input) > 0
      AND json_type(payload_json, '$.candidate') = 'text' AND length(candidate) > 0
      AND lower(input) <> lower(candidate)
      AND kind IN ('pinyin', 'personal', 'completion', 'correction', 'mixed', 'english')
    ORDER BY occurred_at_ms DESC, event_id DESC LIMIT ?
  `).all(fromMs, toMs, limit).map(row => ({ ...row }));
}

test('selectionSamples syncs via triggers on insertInputEvent, duplicate retries, outer transactions, non-string payloads, negative timestamps, and deletes', t => {
  const { directory, database } = createTestDatabase();
  t.after(() => {
    closeDatabase(database);
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');

  // Insert valid selection inside an outer BEGIN IMMEDIATE transaction (matches POST /v1/input/events)
  database.exec('BEGIN IMMEDIATE');
  try {
    insertInputEvent(database, {
      event_id: 'sel-01-default-kind',
      event_type: 'candidate_accepted',
      device_id: 'dev-1',
      occurred_at_ms: baseMs,
      model_id: 'librime',
      model_version: '1.16.1',
      payload: { input: 'jizhu', candidate: '机杼' }
    }, baseMs + 10);
    database.exec('COMMIT');
  } catch (error) {
    database.exec('ROLLBACK');
    throw error;
  }

  // Idempotent duplicate retry must not fail or duplicate rows
  const duplicate = insertInputEvent(database, {
    event_id: 'sel-01-default-kind',
    event_type: 'candidate_accepted',
    device_id: 'dev-1',
    occurred_at_ms: baseMs,
    model_id: 'librime',
    model_version: '1.16.1',
    payload: { candidate: '机杼', input: 'jizhu' }
  }, baseMs + 20);
  assert.equal(duplicate.created, false);

  // All allowed kinds, equal-timestamp tie-breaking, and non-string spelling / ranker_version payloads
  const validFixtures = [
    {
      event_id: 'sel-02-personal',
      occurred_at_ms: baseMs + 1000,
      payload: { input: 'osmat', candidate: '奥斯玛特', spelling: 'osmat', kind: 'personal', ranker_version: 2 }
    },
    {
      event_id: 'sel-03-completion',
      occurred_at_ms: baseMs + 1000,
      payload: { input: 'shuru', candidate: '输入法', spelling: 42, kind: 'completion', ranker_version: true }
    },
    {
      event_id: 'sel-04-correction',
      occurred_at_ms: baseMs + 2000,
      payload: { input: 'jizhu', candidate: '机杼', spelling: ['ji', 'zhu'], kind: 'correction', ranker_version: { v: 3 } }
    },
    {
      event_id: 'sel-05-mixed',
      occurred_at_ms: baseMs + 3000,
      payload: { input: 'wodeAI', candidate: '我的AI', spelling: { raw: 'wodeAI' }, kind: 'mixed', ranker_version: 1.5 }
    },
    {
      event_id: 'sel-06-english',
      occurred_at_ms: baseMs + 4000,
      payload: { input: 'teh', candidate: 'the', spelling: false, kind: 'english', ranker_version: null }
    },
    {
      event_id: 'sel-07-null-kind',
      occurred_at_ms: baseMs + 5000,
      payload: { input: 'nihao', candidate: '你好', kind: null, ranker_version: 'v4' }
    },
    {
      event_id: 'sel-08-negative-ts',
      occurred_at_ms: -5000,
      payload: { input: 'guoqu', candidate: '过去', kind: 'pinyin', ranker_version: 0 }
    }
  ];
  for (const item of validFixtures) {
    insertInputEvent(database, {
      event_id: item.event_id,
      event_type: 'candidate_accepted',
      device_id: 'dev-1',
      occurred_at_ms: item.occurred_at_ms,
      model_id: 'librime',
      model_version: '1.16.1',
      payload: item.payload
    }, baseMs + 9999);
  }

  // Non-qualifying events must NOT appear in selection_samples
  const excludedFixtures = [
    { event_id: 'exc-type', event_type: 'key_session', payload: { input: 'jizhu', candidate: '机杼', kind: 'pinyin' } },
    { event_id: 'exc-empty-input', event_type: 'candidate_accepted', payload: { input: '', candidate: '机杼', kind: 'pinyin' } },
    { event_id: 'exc-empty-cand', event_type: 'candidate_accepted', payload: { input: 'jizhu', candidate: '', kind: 'pinyin' } },
    { event_id: 'exc-non-text-input', event_type: 'candidate_accepted', payload: { input: 123, candidate: '机杼', kind: 'pinyin' } },
    { event_id: 'exc-non-text-cand', event_type: 'candidate_accepted', payload: { input: 'jizhu', candidate: ['机杼'], kind: 'pinyin' } },
    { event_id: 'exc-same-case', event_type: 'candidate_accepted', payload: { input: 'Hello', candidate: 'hello', kind: 'english' } },
    { event_id: 'exc-bad-kind', event_type: 'candidate_accepted', payload: { input: 'jizhu', candidate: '机杼', kind: 'symbol' } },
    { event_id: 'exc-num-kind', event_type: 'candidate_accepted', payload: { input: 'jizhu', candidate: '机杼', kind: 1 } }
  ];
  for (const item of excludedFixtures) {
    insertInputEvent(database, {
      event_id: item.event_id,
      event_type: item.event_type,
      device_id: 'dev-1',
      occurred_at_ms: baseMs + 6000,
      payload: item.payload
    }, baseMs + 9999);
  }

  const fullRange = { fromMs: -10_000, toMs: baseMs + 10_000, limit: 100 };
  const result = selectionSamples(database, fullRange);
  assert.equal(result.as_of_ms, fullRange.toMs);
  assert.equal(result.half_life_days, 45);
  assert.equal(result.samples.length, 8);
  assert.deepEqual(
    result.samples.map(({ time_weight, ...rest }) => rest),
    rawSelectionSamplesGroundTruth(database, fullRange)
  );
  assert.ok(result.samples.every(s => typeof s.time_weight === 'number' && s.time_weight > 0 && s.time_weight <= 1));

  // Verify non-string spelling and ranker_version values matched SQLite's payload_json ->> output
  const byId = new Map(result.samples.map(s => [s.event_id, s]));
  assert.equal(byId.get('sel-01-default-kind').kind, 'pinyin');
  assert.equal(byId.get('sel-01-default-kind').spelling, 'jizhu');
  assert.equal(byId.get('sel-02-personal').ranker_version, 2);
  assert.equal(byId.get('sel-03-completion').spelling, 42);
  assert.equal(byId.get('sel-03-completion').ranker_version, 1);
  assert.equal(byId.get('sel-04-correction').spelling, '["ji","zhu"]');
  assert.equal(byId.get('sel-04-correction').ranker_version, '{"v":3}');
  assert.equal(byId.get('sel-05-mixed').spelling, '{"raw":"wodeAI"}');
  assert.equal(byId.get('sel-05-mixed').ranker_version, 1.5);
  assert.equal(byId.get('sel-06-english').spelling, 0);
  assert.equal(byId.get('sel-06-english').ranker_version, null);
  assert.equal(byId.get('sel-07-null-kind').kind, 'pinyin');
  assert.equal(byId.get('sel-08-negative-ts').occurred_at_ms, -5000);

  // Verify ORDER BY occurred_at_ms DESC, event_id DESC and LIMIT
  assert.deepEqual(
    selectionSamples(database, { fromMs: baseMs, toMs: baseMs + 2000, limit: 2 }).samples.map(s => s.event_id),
    ['sel-03-completion', 'sel-02-personal']
  );

  // Verify DELETE trigger cleans up selection_samples
  database.prepare('DELETE FROM input_events WHERE event_id = ?').run('sel-03-completion');
  const afterDelete = selectionSamples(database, fullRange);
  assert.equal(afterDelete.samples.length, 7);
  assert.equal(afterDelete.samples.some(s => s.event_id === 'sel-03-completion'), false);
  assert.deepEqual(
    afterDelete.samples.map(({ time_weight, ...rest }) => rest),
    rawSelectionSamplesGroundTruth(database, fullRange)
  );
});

function legacyInputDatabase(t, prefix) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), prefix));
  const openHandles = [];
  t.after(() => {
    while (openHandles.length > 0) {
      const handle = openHandles.pop();
      try {
        handle.close();
      } catch {
        // Ignore already-closed handles during cleanup.
      }
    }
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const legacy = new DatabaseSync(path.join(directory, 'jizhu.sqlite'));
  openHandles.push(legacy);
  legacy.exec(`
    CREATE TABLE input_events (
      event_id TEXT PRIMARY KEY,
      event_type TEXT NOT NULL,
      device_id TEXT NOT NULL,
      session_id TEXT,
      app_id TEXT,
      language TEXT,
      occurred_at_ms INTEGER NOT NULL,
      received_at_ms INTEGER NOT NULL,
      timezone TEXT,
      model_id TEXT,
      model_version TEXT,
      payload_json TEXT NOT NULL
    ) STRICT;
  `);
  return { directory, openHandles, legacy };
}

test('openDatabase migrates legacy 3-column training_datasets, preserves daily rollups, ignores orphan samples, and is idempotent on reopen', t => {
  const { directory, openHandles, legacy: legacyDb } = legacyInputDatabase(t, 'jizhu-ds-legacy-');
  const baseMs = Date.parse('2026-12-20T00:00:00.000Z');
  const dayKey = Math.floor(baseMs / 86_400_000);
  legacyDb.exec(`
    CREATE TABLE training_datasets (
      dataset_version TEXT PRIMARY KEY,
      as_of_ms INTEGER NOT NULL,
      half_life_days REAL NOT NULL
    ) STRICT;

    CREATE TABLE training_samples (
      sample_id TEXT PRIMARY KEY,
      source_event_id TEXT NOT NULL,
      dataset_version TEXT NOT NULL,
      sample_at_ms INTEGER NOT NULL,
      prediction TEXT NOT NULL,
      target TEXT NOT NULL,
      time_weight REAL NOT NULL,
      created_at_ms INTEGER NOT NULL,
      UNIQUE (source_event_id, dataset_version)
    ) STRICT;

    CREATE TABLE rollup_meta (
      key TEXT PRIMARY KEY,
      value TEXT NOT NULL
    ) STRICT;

    CREATE TABLE input_daily_rollups (
      day_key INTEGER PRIMARY KEY,
      event_count INTEGER NOT NULL,
      candidate_accepted_count INTEGER NOT NULL,
      completion_count INTEGER NOT NULL,
      correction_count INTEGER NOT NULL,
      personal_count INTEGER NOT NULL,
      mixed_count INTEGER NOT NULL
    ) STRICT;

    INSERT INTO rollup_meta (key, value) VALUES ('daily_rollups_v1', '1');
  `);

  // Populate 1 raw input event and a matching input_daily_rollups row with a sentinel completion_count=99
  // so we can verify daily rollups are NOT wiped/rebuilt when migrating training_datasets.sample_count.
  legacyDb.prepare(`
    INSERT INTO input_events VALUES (
      'leg-ie-1', 'key_session', 'dev-1', NULL, NULL, 'zh-CN', ?, ?, 'UTC', NULL, NULL, '{}'
    )
  `).run(baseMs + 1000, baseMs + 1100);
  legacyDb.prepare(`
    INSERT INTO input_daily_rollups (
      day_key, event_count, candidate_accepted_count,
      completion_count, correction_count, personal_count, mixed_count
    ) VALUES (?, 1, 0, 99, 0, 0, 0)
  `).run(dayKey);

  // Insert 3-column legacy datasets (zero-sample and populated) plus orphan training_samples rows
  legacyDb.prepare('INSERT INTO training_datasets VALUES (?, ?, ?)').run('ds-empty', baseMs, 45);
  legacyDb.prepare('INSERT INTO training_datasets VALUES (?, ?, ?)').run('ds-one', baseMs + 1000, 30);
  legacyDb.prepare('INSERT INTO training_datasets VALUES (?, ?, ?)').run('ds-two', baseMs + 2000, 15);
  const insertSample = legacyDb.prepare(`
    INSERT INTO training_samples (
      sample_id, source_event_id, dataset_version, sample_at_ms,
      prediction, target, time_weight, created_at_ms
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
  `);
  insertSample.run('s-one-1', 'ev-1', 'ds-one', baseMs, '记住', '机杼', 1, baseMs);
  insertSample.run('s-two-1', 'ev-1', 'ds-two', baseMs, '记住', '机杼', 1, baseMs);
  insertSample.run('s-two-2', 'ev-2', 'ds-two', baseMs + 500, '词组', '机杼', 1, baseMs + 500);
  insertSample.run('s-orphan-1', 'ev-3', 'ds-orphan', baseMs, '遗留', '孤儿', 1, baseMs);
  insertSample.run('s-orphan-2', 'ev-4', 'ds-orphan', baseMs + 100, '遗留二', '孤儿二', 1, baseMs + 100);
  legacyDb.close();
  openHandles.pop();

  const migrated = openDatabase(directory);
  openHandles.push(migrated);
  const columns = migrated.prepare('PRAGMA table_info(training_datasets)').all().map(c => c.name);
  assert.ok(columns.includes('sample_count'));
  assert.equal(
    migrated.prepare("SELECT value FROM rollup_meta WHERE key = 'training_dataset_sample_counts_v1'").get().value,
    '1'
  );
  assert.equal(
    migrated.prepare("SELECT value FROM rollup_meta WHERE key = 'daily_rollups_v1'").get().value,
    '1'
  );

  const expectedDatasets = [
    { dataset_version: 'ds-two', as_of_ms: baseMs + 2000, half_life_days: 15, sample_count: 2 },
    { dataset_version: 'ds-one', as_of_ms: baseMs + 1000, half_life_days: 30, sample_count: 1 },
    { dataset_version: 'ds-empty', as_of_ms: baseMs, half_life_days: 45, sample_count: 0 }
  ];
  const overview1 = getOsmatOverview(migrated, { fromMs: baseMs, toMs: baseMs + 86_400_000 });
  assert.deepEqual(overview1.training_datasets.map(d => ({ ...d })), expectedDatasets);
  assert.equal(
    migrated.prepare('SELECT completion_count FROM input_daily_rollups WHERE day_key = ?').get(dayKey).completion_count,
    99
  );
  closeDatabase(migrated);
  openHandles.pop();

  // Reopen must be idempotent and orphan training_samples must not cause false drift
  const reopened = openDatabase(directory);
  openHandles.push(reopened);
  const overview2 = getOsmatOverview(reopened, { fromMs: baseMs, toMs: baseMs + 86_400_000 });
  assert.deepEqual(overview2.training_datasets.map(d => ({ ...d })), expectedDatasets);
});

test('training_datasets.sample_count stays accurate across incremental, duplicate, zero-sample, update, delete, clamp, and orphan operations', t => {
  const { database } = createTestDatabase();
  t.after(() => closeDatabase(database));

  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');
  createVoiceSession(database, {
    session_id: 'cnt-vs-1',
    device_id: 'android-01',
    started_at_ms: baseMs
  });

  // Zero-sample dataset retains sample_count = 0
  const emptyResult = generateTrainingSamples(database, {
    dataset_version: 'ds-01',
    as_of_ms: baseMs + 60_000,
    half_life_days: 45
  });
  assert.equal(emptyResult.inserted, 0);
  assert.equal(
    database.prepare('SELECT sample_count FROM training_datasets WHERE dataset_version = ?').get('ds-01').sample_count,
    0
  );

  // Incremental generation increments sample_count
  insertVoiceEvent(database, 'cnt-vs-1', {
    event_id: 'cnt-ve-1',
    event_type: 'user_correction',
    occurred_at_ms: baseMs + 1000,
    final_text: '记住',
    corrected_text: '机杼'
  });
  assert.equal(generateTrainingSamples(database, { dataset_version: 'ds-01' }).inserted, 1);

  // Duplicate rerun adds 0 and does not double-count
  assert.equal(generateTrainingSamples(database, { dataset_version: 'ds-01' }).inserted, 0);

  // Direct INSERT OR IGNORE duplicate does not fire AFTER INSERT trigger
  const dupResult = database.prepare(`
    INSERT OR IGNORE INTO training_samples (
      sample_id, source_event_id, dataset_version, sample_at_ms,
      prediction, target, time_weight, created_at_ms
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
  `).run('dup-sample', 'cnt-ve-1', 'ds-01', baseMs + 1000, '记住', '机杼', 1, baseMs + 1000);
  assert.equal(Number(dupResult.changes), 0);

  // Second incremental addition
  insertVoiceEvent(database, 'cnt-vs-1', {
    event_id: 'cnt-ve-2',
    event_type: 'user_correction',
    occurred_at_ms: baseMs + 2000,
    final_text: '输入',
    corrected_text: '机杼输入'
  });
  assert.equal(generateTrainingSamples(database, { dataset_version: 'ds-01' }).inserted, 1);
  assert.equal(
    database.prepare('SELECT sample_count FROM training_datasets WHERE dataset_version = ?').get('ds-01').sample_count,
    2
  );

  // Second dataset for UPDATE OF dataset_version trigger verification
  generateTrainingSamples(database, {
    dataset_version: 'ds-02',
    as_of_ms: baseMs,
    half_life_days: 45
  });
  assert.equal(
    database.prepare('SELECT sample_count FROM training_datasets WHERE dataset_version = ?').get('ds-02').sample_count,
    0
  );

  // Move one sample from ds-01 to ds-02
  database.prepare(`
    UPDATE training_samples
    SET dataset_version = 'ds-02'
    WHERE source_event_id = 'cnt-ve-1' AND dataset_version = 'ds-01'
  `).run();
  // No-op update to same dataset_version leaves counts unchanged
  database.prepare(`
    UPDATE training_samples
    SET dataset_version = 'ds-02'
    WHERE source_event_id = 'cnt-ve-1' AND dataset_version = 'ds-02'
  `).run();
  assert.equal(
    database.prepare('SELECT sample_count FROM training_datasets WHERE dataset_version = ?').get('ds-01').sample_count,
    1
  );
  assert.equal(
    database.prepare('SELECT sample_count FROM training_datasets WHERE dataset_version = ?').get('ds-02').sample_count,
    1
  );

  // Orphan row insert, update, and delete do not error or affect existing datasets
  database.prepare(`
    INSERT INTO training_samples (
      sample_id, source_event_id, dataset_version, sample_at_ms,
      prediction, target, time_weight, created_at_ms
    ) VALUES ('orphan-1', 'cnt-ve-orphan', 'ds-missing-a', ?, '记住', '机杼', 1, ?)
  `).run(baseMs, baseMs);
  database.prepare("UPDATE training_samples SET dataset_version = 'ds-missing-b' WHERE sample_id = 'orphan-1'").run();
  database.prepare("DELETE FROM training_samples WHERE sample_id = 'orphan-1'").run();
  assert.equal(
    database.prepare('SELECT sample_count FROM training_datasets WHERE dataset_version = ?').get('ds-01').sample_count,
    1
  );
  assert.equal(
    database.prepare('SELECT sample_count FROM training_datasets WHERE dataset_version = ?').get('ds-02').sample_count,
    1
  );

  // Delete decrements normally and clamps at 0 if stored count is already 0
  database.prepare("DELETE FROM training_samples WHERE source_event_id = 'cnt-ve-2'").run();
  assert.equal(
    database.prepare('SELECT sample_count FROM training_datasets WHERE dataset_version = ?').get('ds-01').sample_count,
    0
  );
  database.prepare("UPDATE training_datasets SET sample_count = 0 WHERE dataset_version = 'ds-02'").run();
  database.prepare("DELETE FROM training_samples WHERE source_event_id = 'cnt-ve-1'").run();
  assert.equal(
    database.prepare('SELECT sample_count FROM training_datasets WHERE dataset_version = ?').get('ds-02').sample_count,
    0
  );
});

test('openDatabase detects training_datasets.sample_count drift when triggers were bypassed and restores triggers', t => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'jizhu-ds-drift-'));
  const openHandles = [];
  t.after(() => {
    while (openHandles.length > 0) {
      const handle = openHandles.pop();
      try {
        handle.close();
      } catch {
        // Ignore already-closed handles during cleanup.
      }
    }
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const baseMs = Date.parse('2026-12-21T00:00:00.000Z');
  const initial = openDatabase(directory);
  openHandles.push(initial);
  createVoiceSession(initial, {
    session_id: 'ds-drift-vs',
    device_id: 'android-01',
    started_at_ms: baseMs
  });
  insertVoiceEvent(initial, 'ds-drift-vs', {
    event_id: 'ds-drift-ve-1',
    event_type: 'user_correction',
    occurred_at_ms: baseMs + 1000,
    final_text: '记住',
    corrected_text: '机杼'
  });
  generateTrainingSamples(initial, { dataset_version: 'ds-a', as_of_ms: baseMs + 5000, half_life_days: 45 });
  generateTrainingSamples(initial, { dataset_version: 'ds-b', as_of_ms: baseMs + 5000, half_life_days: 45 });
  closeDatabase(initial);
  openHandles.pop();

  // Simulate external mutations with triggers dropped while rollup_meta remains '1'
  const external = new DatabaseSync(path.join(directory, 'jizhu.sqlite'));
  openHandles.push(external);
  external.exec(`
    DROP TRIGGER trg_training_samples_dataset_count_insert;
    DROP TRIGGER trg_training_samples_dataset_count_delete;
    DROP TRIGGER trg_training_samples_dataset_count_update;
  `);
  external.prepare(`
    INSERT INTO training_samples (
      sample_id, source_event_id, dataset_version, sample_at_ms,
      prediction, target, time_weight, created_at_ms
    ) VALUES
      ('ext-a-3', 'ext-ev-3', 'ds-a', ?, '记住', '机杼', 1, ?),
      ('ext-orphan', 'ext-ev-4', 'ds-orphan', ?, '记住', '机杼', 1, ?)
  `).run(baseMs + 3000, baseMs + 3000, baseMs + 4000, baseMs + 4000);
  external.prepare("DELETE FROM training_samples WHERE dataset_version = 'ds-b'").run();
  external.close();
  openHandles.pop();

  // Reopen detects drift, repairs counts, and reinstalls triggers
  const recovered = openDatabase(directory);
  openHandles.push(recovered);
  const overview = getOsmatOverview(recovered, { fromMs: baseMs, toMs: baseMs + 86_400_000 });
  assert.deepEqual(
    overview.training_datasets.map(d => ({ dataset_version: d.dataset_version, sample_count: d.sample_count })),
    [
      { dataset_version: 'ds-b', sample_count: 0 },
      { dataset_version: 'ds-a', sample_count: 2 }
    ]
  );

  // Restored triggers keep subsequent mutations in sync
  recovered.prepare(`
    INSERT INTO training_samples (
      sample_id, source_event_id, dataset_version, sample_at_ms,
      prediction, target, time_weight, created_at_ms
    ) VALUES ('post-b-1', 'ext-ev-5', 'ds-b', ?, '记住', '机杼', 1, ?)
  `).run(baseMs + 5000, baseMs + 5000);
  recovered.prepare("DELETE FROM training_samples WHERE sample_id = 'ext-a-3'").run();
  const afterMutations = getOsmatOverview(recovered, { fromMs: baseMs, toMs: baseMs + 86_400_000 });
  assert.deepEqual(
    afterMutations.training_datasets.map(d => ({ dataset_version: d.dataset_version, sample_count: d.sample_count })),
    [
      { dataset_version: 'ds-b', sample_count: 1 },
      { dataset_version: 'ds-a', sample_count: 1 }
    ]
  );
});

test('openDatabase backfills selection_samples on legacy databases, stays idempotent on reopen, and recovers from drift', t => {
  const { directory, openHandles, legacy } = legacyInputDatabase(t, 'jizhu-selection-migration-');
  const baseMs = Date.parse('2026-12-20T12:00:00.000Z');
  const insertLegacy = legacy.prepare(`
    INSERT INTO input_events VALUES (?, ?, 'dev-legacy', NULL, 'app-1', 'zh-CN', ?, ?, 'UTC', 'librime', '1.16.1', ?)
  `);
  insertLegacy.run('leg-1', 'candidate_accepted', baseMs, baseMs + 50, JSON.stringify({
    input: 'jizhu', candidate: '机杼', kind: 'pinyin', ranker_version: 'v1'
  }));
  insertLegacy.run('leg-2-neg', 'candidate_accepted', -1234, 100, JSON.stringify({
    input: 'laojiu', candidate: '老旧', spelling: 99, kind: 'personal', ranker_version: 7
  }));
  insertLegacy.run('leg-3-ignored', 'candidate_accepted', baseMs + 100, baseMs + 150, JSON.stringify({
    input: 'same', candidate: 'SAME', kind: 'english'
  }));
  legacy.close();
  openHandles.pop();

  // First open migrates and backfills selection_samples
  const migrated = openDatabase(directory);
  openHandles.push(migrated);
  assert.equal(migrated.prepare("SELECT value FROM rollup_meta WHERE key = 'selection_samples_v1'").get().value, '1');
  const range = { fromMs: -10_000, toMs: baseMs + 10_000, limit: 100 };
  assert.deepEqual(
    selectionSamples(migrated, range).samples.map(({ time_weight, ...rest }) => rest),
    rawSelectionSamplesGroundTruth(migrated, range)
  );
  assert.deepEqual(selectionSamples(migrated, range).samples.map(s => s.event_id), ['leg-1', 'leg-2-neg']);
  closeDatabase(migrated);
  openHandles.pop();

  // Reopen is idempotent
  const reopened = openDatabase(directory);
  openHandles.push(reopened);
  assert.deepEqual(
    selectionSamples(reopened, range).samples.map(({ time_weight, ...rest }) => rest),
    rawSelectionSamplesGroundTruth(reopened, range)
  );
  closeDatabase(reopened);
  openHandles.pop();

  const external = new DatabaseSync(path.join(directory, 'jizhu.sqlite'));
  openHandles.push(external);
  external.exec(`
    DROP TRIGGER trg_input_events_selection_samples_insert;
  `);
  external.prepare(`
    INSERT INTO input_events VALUES
      ('leg-4-drifted', 'candidate_accepted', 'dev-ext', NULL, 'app-2', 'zh-CN', ?, ?, 'UTC', 'librime', '1.16.1', ?)
  `).run(baseMs + 500, baseMs + 550, JSON.stringify({ input: 'ceshi', candidate: '测试', kind: 'correction' }));
  external.close();
  openHandles.pop();

  const recovered = openDatabase(directory);
  openHandles.push(recovered);
  assert.deepEqual(
    selectionSamples(recovered, range).samples.map(({ time_weight, ...rest }) => rest),
    rawSelectionSamplesGroundTruth(recovered, range)
  );
  assert.deepEqual(
    selectionSamples(recovered, range).samples.map(s => s.event_id),
    ['leg-4-drifted', 'leg-1', 'leg-2-neg']
  );

  // Trigger was restored, so a subsequent direct raw insert stays in sync
  recovered.prepare(`
    INSERT INTO input_events VALUES
      ('leg-5-after-recover', 'candidate_accepted', 'dev-ext', NULL, 'app-2', 'zh-CN', ?, ?, 'UTC', 'librime', '1.16.1', ?)
  `).run(baseMs + 1000, baseMs + 1050, JSON.stringify({ input: 'huifu', candidate: '恢复', kind: 'completion' }));
  assert.deepEqual(
    selectionSamples(recovered, range).samples.map(s => s.event_id),
    ['leg-5-after-recover', 'leg-4-drifted', 'leg-1', 'leg-2-neg']
  );
});

test('selectionSamples uses idx_selection_samples_occurred_id without scanning input_events or temp B-tree', t => {
  const { directory, database } = createTestDatabase();
  t.after(() => {
    closeDatabase(database);
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const plans = [];
  const spy = {
    prepare(sql) {
      const stmt = database.prepare(sql);
      return {
        all(...params) {
          plans.push(
            database.prepare(`EXPLAIN QUERY PLAN ${sql}`).all(...params).map(row => row.detail)
          );
          return stmt.all(...params);
        }
      };
    }
  };

  selectionSamples(spy, { fromMs: 0, toMs: Date.parse('2026-12-31T00:00:00.000Z'), limit: 200 });
  assert.equal(plans.length, 1);
  const plan = plans[0];
  assert.ok(
    plan.some(line => line.includes('USING INDEX idx_selection_samples_occurred_id')),
    `expected selectionSamples query plan to use idx_selection_samples_occurred_id, got: ${plan.join(' | ')}`
  );
  assert.equal(
    plan.some(line => line.includes('input_events')),
    false,
    `expected selectionSamples query plan not to scan input_events, got: ${plan.join(' | ')}`
  );
  assert.equal(
    plan.some(line => line.includes('USE TEMP B-TREE')),
    false,
    `expected selectionSamples query plan to avoid temp B-tree, got: ${plan.join(' | ')}`
  );
});

test('insertInputEventsBatch and insertVoiceSessionsBatch contact each unique device once and keep triggers intact', t => {
  const { directory, database } = createTestDatabase();
  t.after(() => {
    closeDatabase(database);
    fs.rmSync(directory, { recursive: true, force: true });
  });

  const baseMs = Date.parse('2026-12-20T14:00:00.000Z');
  const contacted = [];
  const inputResult = insertInputEventsBatch(database, [
    {
      event_id: 'db-batch-1',
      event_type: 'candidate_accepted',
      device_id: 'dev-a',
      platform: 'android',
      occurred_at_ms: baseMs,
      payload: { input: 'jizhu', candidate: '机杼', kind: 'pinyin', spelling: 'jizhu', ranker_version: 4 }
    },
    {
      event_id: 'db-batch-2',
      event_type: 'candidate_accepted',
      device_id: 'dev-a',
      occurred_at_ms: baseMs + 1000,
      payload: { input: 'shuru', candidate: '输入', kind: 'pinyin', spelling: 'shuru', ranker_version: 4 }
    },
    {
      event_id: 'db-batch-3',
      event_type: 'candidate_accepted',
      device_id: 'd'.repeat(257),
      platform: 'android',
      occurred_at_ms: baseMs + 2000,
      payload: { input: 'ceshi', candidate: '测试', kind: 'pinyin', spelling: 'ceshi', ranker_version: 4 }
    }
  ], {
    nowMs: baseMs + 5000,
    onDeviceContact: (deviceId, metadata) => contacted.push({ deviceId, metadata })
  });

  assert.equal(inputResult.created, true);
  assert.equal(inputResult.created_count, 3);
  assert.deepEqual(inputResult.event_ids, ['db-batch-1', 'db-batch-2', 'db-batch-3']);
  assert.deepEqual(contacted, [{ deviceId: 'dev-a', metadata: { platform: 'android', display_name: undefined } }]);

  const voiceContacts = [];
  const voiceResult = insertVoiceSessionsBatch(database, [
    {
      session: {
        session_id: 'db-vs-1',
        device_id: 'dev-v',
        platform: 'windows',
        started_at_ms: baseMs
      },
      events: [
        { event_id: 'db-ve-1', event_type: 'final_transcript', occurred_at_ms: baseMs + 500, final_text: '你好' },
        { event_id: 'db-ve-2', event_type: 'session_completed', occurred_at_ms: baseMs + 1000 }
      ]
    },
    {
      session: {
        session_id: 'db-vs-2',
        device_id: 'dev-v',
        platform: 'windows',
        started_at_ms: baseMs + 2000
      },
      events: [
        { event_id: 'db-ve-3', event_type: 'session_completed', occurred_at_ms: baseMs + 3000 }
      ]
    }
  ], {
    nowMs: baseMs + 5000,
    onDeviceContact: (deviceId, metadata) => voiceContacts.push({ deviceId, metadata })
  });

  assert.equal(voiceResult.created, true);
  assert.deepEqual(voiceResult.session_ids, ['db-vs-1', 'db-vs-2']);
  assert.equal(voiceResult.sessions[0].status, 'completed');
  assert.equal(voiceResult.sessions[1].status, 'completed');
  assert.deepEqual(voiceContacts, [{ deviceId: 'dev-v', metadata: { platform: 'windows', display_name: undefined } }]);
});
