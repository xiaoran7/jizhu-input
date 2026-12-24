import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { isDeepStrictEqual } from 'node:util';
import { calculateTimeWeight, parseTimestamp } from './time-weight.js';

export function openDatabase(dataDirectory) {
  fs.mkdirSync(dataDirectory, { recursive: true });
  const database = new DatabaseSync(path.join(dataDirectory, 'jizhu.sqlite'));
  database.exec(`
    PRAGMA journal_mode = WAL;
    PRAGMA foreign_keys = ON;

    CREATE TABLE IF NOT EXISTS input_events (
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

    DROP INDEX IF EXISTS idx_input_events_occurred_at;
    DROP INDEX IF EXISTS idx_input_events_type;
    CREATE INDEX IF NOT EXISTS idx_input_events_type_occurred_id
      ON input_events (event_type, occurred_at_ms, event_id);
    CREATE INDEX IF NOT EXISTS idx_input_events_stats_cover
      ON input_events (
        occurred_at_ms,
        event_type,
        device_id,
        app_id,
        CASE WHEN event_type = 'candidate_accepted' THEN payload_json ->> '$.kind' END
      );
    CREATE INDEX IF NOT EXISTS idx_input_events_day_occurred
      ON input_events (occurred_at_ms / 86400000, occurred_at_ms);
    CREATE INDEX IF NOT EXISTS idx_input_events_models_cover
      ON input_events (occurred_at_ms, model_id, model_version)
      WHERE model_id IS NOT NULL;

    CREATE TABLE IF NOT EXISTS dream (
      id INTEGER PRIMARY KEY CHECK (id = 1),
      automatic INTEGER NOT NULL DEFAULT 0,
      attempted_ms INTEGER,
      error TEXT,
      generated_ms INTEGER,
      summary TEXT,
      version INTEGER NOT NULL DEFAULT 0,
      habits TEXT NOT NULL DEFAULT '[]'
    ) STRICT;
    INSERT OR IGNORE INTO dream(id) VALUES (1);

    CREATE TABLE IF NOT EXISTS habit_devices (
      device_id TEXT PRIMARY KEY,
      last_seen_ms INTEGER NOT NULL,
      enabled INTEGER NOT NULL DEFAULT 1
    ) STRICT;

    CREATE TABLE IF NOT EXISTS removed_habits (
      spelling TEXT NOT NULL,
      candidate TEXT NOT NULL,
      removed_ms INTEGER NOT NULL,
      PRIMARY KEY (spelling, candidate)
    ) STRICT;

    CREATE TABLE IF NOT EXISTS voice_sessions (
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

    CREATE INDEX IF NOT EXISTS idx_voice_sessions_started_at
      ON voice_sessions (started_at_ms);

    CREATE TABLE IF NOT EXISTS voice_events (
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

    DROP INDEX IF EXISTS idx_voice_events_occurred_at;
    CREATE INDEX IF NOT EXISTS idx_voice_events_session_occurred
      ON voice_events (session_id, occurred_at_ms);
    CREATE INDEX IF NOT EXISTS idx_voice_events_stats_cover
      ON voice_events (
        occurred_at_ms,
        session_id,
        event_type,
        CASE WHEN corrected_text IS NOT NULL AND length(corrected_text) > 0 THEN 1 ELSE 0 END,
        CASE WHEN final_text IS NOT NULL AND corrected_text IS NOT NULL THEN CASE WHEN final_text = corrected_text THEN 1.0 ELSE 0.0 END END
      );

    CREATE TABLE IF NOT EXISTS training_datasets (
      dataset_version TEXT PRIMARY KEY,
      as_of_ms INTEGER NOT NULL,
      half_life_days REAL NOT NULL
    ) STRICT;

    CREATE TABLE IF NOT EXISTS training_samples (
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

    CREATE INDEX IF NOT EXISTS idx_training_samples_dataset_sample_at
      ON training_samples (dataset_version, sample_at_ms, sample_id);
    CREATE INDEX IF NOT EXISTS idx_training_samples_sample_at
      ON training_samples (sample_at_ms, sample_id);
  `);
  return database;
}

function requiredString(value, fieldName) {
  if (typeof value !== 'string' || value.length === 0) {
    throw new TypeError(`${fieldName} must be a non-empty string`);
  }
  return value;
}

function optionalString(value, fieldName) {
  if (value === undefined || value === null) return null;
  return requiredString(value, fieldName);
}

function parsePairedTimestamp(input, isoField, msField, fallback) {
  const hasIso = input[isoField] !== undefined && input[isoField] !== null;
  const hasMs = input[msField] !== undefined && input[msField] !== null;
  if (hasIso && hasMs) {
    const isoMs = parseTimestamp(input[isoField], isoField);
    const msValue = parseTimestamp(input[msField], msField);
    if (isoMs !== msValue) {
      throw new TypeError(`${isoField} and ${msField} must match when both are provided`);
    }
    return isoMs;
  }
  if (hasIso) return parseTimestamp(input[isoField], isoField);
  if (hasMs) return parseTimestamp(input[msField], msField);
  return parseTimestamp(fallback, isoField);
}

function parseHalfLifeDays(value, fallback) {
  const resolved = value === undefined || value === null ? fallback : value;
  if (typeof resolved !== 'number') {
    throw new TypeError('half_life_days must be a positive finite number');
  }
  if (!Number.isFinite(resolved) || resolved <= 0) {
    throw new RangeError('half_life_days must be greater than zero');
  }
  return resolved;
}

function jsonValue(value) {
  return JSON.stringify(value ?? {});
}

function parseJsonValue(value) {
  return JSON.parse(value);
}

function conflict(message) {
  const error = new Error(message);
  error.code = 'JIZHU_CONFLICT';
  return error;
}

function mapInputEvent(row) {
  if (!row) return null;
  return {
    event_id: row.event_id,
    event_type: row.event_type,
    device_id: row.device_id,
    session_id: row.session_id,
    app_id: row.app_id,
    language: row.language,
    occurred_at_ms: row.occurred_at_ms,
    received_at_ms: row.received_at_ms,
    timezone: row.timezone,
    model_id: row.model_id,
    model_version: row.model_version,
    payload: parseJsonValue(row.payload_json)
  };
}

function mapVoiceSession(row) {
  if (!row) return null;
  return {
    session_id: row.session_id,
    device_id: row.device_id,
    app_id: row.app_id,
    language: row.language,
    started_at_ms: row.started_at_ms,
    ended_at_ms: row.ended_at_ms,
    model_id: row.model_id,
    model_version: row.model_version,
    status: row.status
  };
}

function mapVoiceEvent(row) {
  if (!row) return null;
  return {
    event_id: row.event_id,
    session_id: row.session_id,
    event_type: row.event_type,
    occurred_at_ms: row.occurred_at_ms,
    received_at_ms: row.received_at_ms,
    streaming_text: row.streaming_text,
    final_text: row.final_text,
    corrected_text: row.corrected_text,
    payload: parseJsonValue(row.payload_json)
  };
}

function mapTrainingSample(row) {
  if (!row) return null;
  return {
    sample_id: row.sample_id,
    source_event_id: row.source_event_id,
    dataset_version: row.dataset_version,
    sample_at_ms: row.sample_at_ms,
    prediction: row.prediction,
    target: row.target,
    time_weight: row.time_weight,
    created_at_ms: row.created_at_ms,
    as_of_ms: row.as_of_ms,
    half_life_days: row.half_life_days,
    model_id: row.model_id,
    model_version: row.model_version
  };
}

function withCreatedFlag(created, value, nestedKey) {
  return { created, ...value, [nestedKey]: value };
}

export function insertInputEvent(database, input, nowMs = Date.now()) {
  const eventId = requiredString(input.event_id ?? crypto.randomUUID(), 'event_id');
  const eventType = requiredString(input.event_type, 'event_type');
  const deviceId = requiredString(input.device_id, 'device_id');
  const occurredAtMs = parsePairedTimestamp(input, 'occurred_at', 'occurred_at_ms');
  const sessionId = optionalString(input.session_id, 'session_id');
  const appId = optionalString(input.app_id, 'app_id');
  const language = optionalString(input.language, 'language');
  const timezone = optionalString(input.timezone, 'timezone');
  const modelId = optionalString(input.model_id, 'model_id');
  const modelVersion = optionalString(input.model_version, 'model_version');
  const payloadJson = jsonValue(input.payload);

  const existing = database.prepare('SELECT * FROM input_events WHERE event_id = ?').get(eventId);
  if (existing) {
    const sameEvent = existing.event_type === eventType
      && existing.device_id === deviceId
      && existing.session_id === sessionId
      && existing.app_id === appId
      && existing.language === language
      && existing.occurred_at_ms === occurredAtMs
      && existing.timezone === timezone
      && existing.model_id === modelId
      && existing.model_version === modelVersion
      && isDeepStrictEqual(JSON.parse(existing.payload_json), JSON.parse(payloadJson));
    if (!sameEvent) throw conflict(`input event already exists with different content: ${eventId}`);
    return withCreatedFlag(false, mapInputEvent(existing), 'event');
  }

  database.prepare(`
    INSERT INTO input_events (
      event_id, event_type, device_id, session_id, app_id, language,
      occurred_at_ms, received_at_ms, timezone, model_id, model_version, payload_json
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
  `).run(
    eventId,
    eventType,
    deviceId,
    sessionId,
    appId,
    language,
    occurredAtMs,
    nowMs,
    timezone,
    modelId,
    modelVersion,
    payloadJson
  );

  return withCreatedFlag(true, mapInputEvent(database.prepare('SELECT * FROM input_events WHERE event_id = ?').get(eventId)), 'event');
}

export function createVoiceSession(database, input) {
  const sessionId = requiredString(input.session_id ?? crypto.randomUUID(), 'session_id');
  const startedAtMs = parsePairedTimestamp(input, 'started_at', 'started_at_ms');
  const deviceId = requiredString(input.device_id, 'device_id');
  const appId = optionalString(input.app_id, 'app_id');
  const language = optionalString(input.language, 'language');
  const modelId = optionalString(input.model_id, 'model_id');
  const modelVersion = optionalString(input.model_version, 'model_version');

  const existing = database.prepare('SELECT * FROM voice_sessions WHERE session_id = ?').get(sessionId);
  if (existing) {
    const sameSession = existing.device_id === deviceId
      && existing.app_id === appId
      && existing.language === language
      && existing.started_at_ms === startedAtMs
      && existing.model_id === modelId
      && existing.model_version === modelVersion;
    if (!sameSession) throw conflict(`voice session already exists with different content: ${sessionId}`);
    return withCreatedFlag(false, mapVoiceSession(existing), 'session');
  }

  database.prepare(`
    INSERT INTO voice_sessions (
      session_id, device_id, app_id, language, started_at_ms,
      model_id, model_version, status
    ) VALUES (?, ?, ?, ?, ?, ?, ?, 'active')
  `).run(
    sessionId,
    deviceId,
    appId,
    language,
    startedAtMs,
    modelId,
    modelVersion
  );

  return withCreatedFlag(true, mapVoiceSession(database.prepare('SELECT * FROM voice_sessions WHERE session_id = ?').get(sessionId)), 'session');
}

export function insertVoiceEvent(database, sessionId, input, nowMs = Date.now()) {
  requiredString(sessionId, 'session_id');
  const eventId = requiredString(input.event_id ?? crypto.randomUUID(), 'event_id');
  const eventType = requiredString(input.event_type, 'event_type');
  const occurredAtMs = parsePairedTimestamp(input, 'occurred_at', 'occurred_at_ms');
  const streamingText = optionalString(input.streaming_text, 'streaming_text');
  const finalText = optionalString(input.final_text, 'final_text');
  const correctedText = optionalString(input.corrected_text, 'corrected_text');
  const payloadJson = jsonValue(input.payload);

  const session = database.prepare('SELECT session_id FROM voice_sessions WHERE session_id = ?').get(sessionId);
  if (!session) throw new Error(`voice session not found: ${sessionId}`);

  const existing = database.prepare('SELECT * FROM voice_events WHERE event_id = ?').get(eventId);
  if (existing) {
    const sameEvent = existing.session_id === sessionId
      && existing.event_type === eventType
      && existing.occurred_at_ms === occurredAtMs
      && existing.streaming_text === streamingText
      && existing.final_text === finalText
      && existing.corrected_text === correctedText
      && isDeepStrictEqual(JSON.parse(existing.payload_json), JSON.parse(payloadJson));
    if (!sameEvent) throw conflict(`voice event already exists with different content: ${eventId}`);
    return withCreatedFlag(false, mapVoiceEvent(existing), 'event');
  }

  database.exec('BEGIN IMMEDIATE');
  try {
    database.prepare(`
      INSERT INTO voice_events (
        event_id, session_id, event_type, occurred_at_ms, received_at_ms,
        streaming_text, final_text, corrected_text, payload_json
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
    `).run(
      eventId,
      sessionId,
      eventType,
      occurredAtMs,
      nowMs,
      streamingText,
      finalText,
      correctedText,
      payloadJson
    );

    if (eventType === 'session_completed') {
      database.prepare(`
        UPDATE voice_sessions
        SET ended_at_ms = MAX(COALESCE(ended_at_ms, ?), ?), status = 'completed'
        WHERE session_id = ?
      `).run(occurredAtMs, occurredAtMs, sessionId);
    }

    const inserted = database.prepare('SELECT * FROM voice_events WHERE event_id = ?').get(eventId);
    database.exec('COMMIT');
    return withCreatedFlag(true, mapVoiceEvent(inserted), 'event');
  } catch (error) {
    database.exec('ROLLBACK');
    throw error;
  }
}

export function generateTrainingSamples(database, input, nowMs = Date.now()) {
  const datasetVersion = requiredString(input.dataset_version, 'dataset_version');
  const previous = database.prepare('SELECT * FROM training_datasets WHERE dataset_version = ?').get(datasetVersion);
  const asOfMs = parsePairedTimestamp(input, 'as_of', 'as_of_ms', previous?.as_of_ms ?? nowMs);
  const halfLifeDays = parseHalfLifeDays(input.half_life_days, previous?.half_life_days ?? 45);

  if (previous && (previous.as_of_ms !== asOfMs || previous.half_life_days !== halfLifeDays)) {
    throw conflict('dataset_version already uses a different as_of or half_life_days');
  }
  if (!previous && database.prepare('SELECT 1 FROM training_samples WHERE dataset_version = ? LIMIT 1').get(datasetVersion)) {
    throw conflict('legacy dataset has no weight metadata, choose a new dataset_version');
  }

  database.exec('BEGIN IMMEDIATE');
  try {
    if (!previous) {
      database.prepare('INSERT INTO training_datasets VALUES (?, ?, ?)').run(datasetVersion, asOfMs, halfLifeDays);
    }
    const inserted = appendCorrections(database, datasetVersion, asOfMs, halfLifeDays, nowMs);
    database.exec('COMMIT');
    return { dataset_version: datasetVersion, as_of_ms: asOfMs, half_life_days: halfLifeDays, inserted };
  } catch (error) {
    database.exec('ROLLBACK');
    throw error;
  }
}

function appendCorrections(database, datasetVersion, asOfMs, halfLifeDays, nowMs) {
  const corrections = database.prepare(`
    SELECT event_id, occurred_at_ms, final_text, streaming_text, corrected_text
    FROM voice_events
    WHERE occurred_at_ms <= ? AND corrected_text IS NOT NULL AND length(corrected_text) > 0
    ORDER BY occurred_at_ms ASC
  `).iterate(asOfMs);

  const insert = database.prepare(`
    INSERT OR IGNORE INTO training_samples (
      sample_id, source_event_id, dataset_version, sample_at_ms,
      prediction, target, time_weight, created_at_ms
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
  `);

  let inserted = 0;
  for (const correction of corrections) {
    const prediction = correction.final_text ?? correction.streaming_text ?? '';
    const target = correction.corrected_text;
    if (prediction.length === 0 || target.length === 0) continue;
    const result = insert.run(
      crypto.randomUUID(),
      correction.event_id,
      datasetVersion,
      correction.occurred_at_ms,
      prediction,
      target,
      calculateTimeWeight({ sampleAtMs: correction.occurred_at_ms, asOfMs, halfLifeDays }),
      nowMs
    );
    inserted += Number(result.changes);
  }

  return inserted;
}

export function listInputEvents(database, { fromMs = 0, toMs = Date.now(), eventType = null, deviceId = null, limit = 50 } = {}) {
  const parameters = [Number(fromMs), Number(toMs)];
  const conditions = ['occurred_at_ms >= ?', 'occurred_at_ms < ?'];
  if (eventType) {
    conditions.push('event_type = ?');
    parameters.push(eventType);
  }
  if (deviceId) {
    conditions.push('device_id = ?');
    parameters.push(deviceId);
  }
  parameters.push(limit);

  const rows = database.prepare(`
    SELECT * FROM input_events
    WHERE ${conditions.join(' AND ')}
    ORDER BY occurred_at_ms ASC, event_id ASC
    LIMIT ?
  `).all(...parameters);
  return rows.map(mapInputEvent);
}

export function getVoiceSession(database, sessionId) {
  return mapVoiceSession(database.prepare('SELECT * FROM voice_sessions WHERE session_id = ?').get(sessionId));
}

export function listVoiceEvents(database, sessionId, { fromMs = 0, toMs = Date.now(), limit = 200 } = {}) {
  const rows = database.prepare(`
    SELECT * FROM voice_events
    WHERE session_id = ? AND occurred_at_ms >= ? AND occurred_at_ms < ?
    ORDER BY occurred_at_ms ASC, CASE event_type
      WHEN 'partial_transcript' THEN 0
      WHEN 'final_transcript' THEN 1
      WHEN 'user_correction' THEN 2
      WHEN 'session_completed' THEN 3
      ELSE 4 END ASC, event_id ASC
    LIMIT ?
  `).all(sessionId, Number(fromMs), Number(toMs), limit);
  return rows.map(mapVoiceEvent);
}

export function listTrainingSamples(database, { datasetVersion = null, limit = 200 } = {}) {
  const hasDatasetVersion = datasetVersion !== null && datasetVersion !== undefined;
  const rows = hasDatasetVersion
    ? database.prepare(`
        SELECT s.*, d.as_of_ms, d.half_life_days, v.model_id, v.model_version
        FROM training_samples s
        LEFT JOIN training_datasets d USING (dataset_version)
        LEFT JOIN voice_events e ON e.event_id = s.source_event_id
        LEFT JOIN voice_sessions v ON v.session_id = e.session_id
        WHERE s.dataset_version = ?
        ORDER BY s.sample_at_ms ASC, s.sample_id ASC
        LIMIT ?
      `).all(datasetVersion, limit)
    : database.prepare(`
        SELECT s.*, d.as_of_ms, d.half_life_days, v.model_id, v.model_version
        FROM training_samples s
        LEFT JOIN training_datasets d USING (dataset_version)
        LEFT JOIN voice_events e ON e.event_id = s.source_event_id
        LEFT JOIN voice_sessions v ON v.session_id = e.session_id
        ORDER BY s.sample_at_ms ASC, s.sample_id ASC
        LIMIT ?
      `).all(limit);
  return rows.map(mapTrainingSample);
}

export function selectionSamples(database, { fromMs, toMs, limit }) {
  const rows = database.prepare(`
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
  `).all(fromMs, toMs, limit);
  const halfLifeDays = 45;
  return {
    as_of_ms: toMs,
    half_life_days: halfLifeDays,
    samples: rows.map(row => ({
      ...row,
      time_weight: calculateTimeWeight({ sampleAtMs: row.occurred_at_ms, asOfMs: toMs, halfLifeDays })
    }))
  };
}

export function getStatistics(database, { fromMs = 0, toMs = Date.now() } = {}) {
  const range = { from: Number(fromMs), to: Number(toMs) };
  if (!Number.isFinite(range.from) || !Number.isFinite(range.to)) {
    throw new TypeError('fromMs and toMs must be finite numbers');
  }

  const input = database.prepare(`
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
  `).get(range.from, range.to);

  const voice = database.prepare(`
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
  `).get(range.from, range.to);

  const daily = range.from >= 0
    ? database.prepare(`
        SELECT
          strftime('%Y-%m-%d', (occurred_at_ms / 86400000) * 86400, 'unixepoch') AS day,
          COUNT(*) AS event_count
        FROM input_events
        WHERE occurred_at_ms / 86400000 >= ? AND occurred_at_ms / 86400000 <= ?
          AND occurred_at_ms >= ? AND occurred_at_ms < ?
        GROUP BY occurred_at_ms / 86400000
        ORDER BY occurred_at_ms / 86400000
      `).all(
        Math.floor(Math.ceil(range.from) / 86_400_000),
        Math.floor((Math.ceil(range.to) - 1) / 86_400_000),
        range.from,
        range.to
      )
    : database.prepare(`
        SELECT
          strftime('%Y-%m-%d', occurred_at_ms / 1000, 'unixepoch') AS day,
          COUNT(*) AS event_count
        FROM input_events
        WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
        GROUP BY day
        ORDER BY day
      `).all(range.from, range.to);

  const voiceDaily = range.from >= 0
    ? database.prepare(`
        SELECT
          strftime('%Y-%m-%d', (occurred_at_ms / 86400000) * 86400, 'unixepoch') AS day,
          COUNT(DISTINCT session_id) AS session_count,
          COUNT(*) FILTER (WHERE event_type = 'final_transcript') AS transcript_count,
          COALESCE(SUM(CASE WHEN corrected_text IS NOT NULL AND length(corrected_text) > 0 THEN 1 ELSE 0 END), 0) AS correction_count
        FROM voice_events
        WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
        GROUP BY occurred_at_ms / 86400000
        ORDER BY occurred_at_ms / 86400000
      `).all(range.from, range.to)
    : database.prepare(`
        SELECT
          strftime('%Y-%m-%d', occurred_at_ms / 1000.0, 'unixepoch') AS day,
          COUNT(DISTINCT session_id) AS session_count,
          COUNT(*) FILTER (WHERE event_type = 'final_transcript') AS transcript_count,
          COALESCE(SUM(CASE WHEN corrected_text IS NOT NULL AND length(corrected_text) > 0 THEN 1 ELSE 0 END), 0) AS correction_count
        FROM voice_events
        WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
        GROUP BY day
        ORDER BY day
      `).all(range.from, range.to);

  return {
    from_ms: range.from,
    to_ms: range.to,
    input: input ?? {},
    voice: voice ?? {},
    daily,
    voice_daily: voiceDaily
  };
}

export function getOsmatOverview(database, { fromMs = 0, toMs = Date.now() } = {}) {
  const statistics = getStatistics(database, { fromMs, toMs });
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
  `).all(Number(fromMs), Number(toMs));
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
  `).all(Number(fromMs), Number(toMs));
  const trainingDatasets = database.prepare(`
    SELECT dataset_version, as_of_ms, half_life_days,
      (SELECT COUNT(*) FROM training_samples s
        WHERE s.dataset_version = d.dataset_version) AS sample_count
    FROM training_datasets d
    ORDER BY dataset_version DESC
    LIMIT 100
  `).all();
  return {
    protocol: 'jizhu-input.osmat.v1',
    from_ms: Number(fromMs),
    to_ms: Number(toMs),
    statistics,
    input_models: inputModels,
    voice_models: voiceModels,
    training_datasets: trainingDatasets
  };
}

export function closeDatabase(database) {
  database.close();
}
