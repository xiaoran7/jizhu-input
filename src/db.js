import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { isDeepStrictEqual } from 'node:util';
import { calculateTimeWeight, parseTimestamp } from './time-weight.js';

export const MAX_BATCH_ITEMS = 50;
const DAY_MS = 86_400_000;
const ROLLUP_META_KEY = 'daily_rollups_v1';
const TRAINING_DATASET_COUNTS_META_KEY = 'training_dataset_sample_counts_v1';
const SELECTION_SAMPLES_META_KEY = 'selection_samples_v1';
const ACCEPTED_KIND_COUNT_COLUMNS = `
  COALESCE(SUM(CASE WHEN event_type = 'candidate_accepted' THEN 1 ELSE 0 END), 0) AS candidate_accepted_count,
  COUNT(*) FILTER (WHERE (CASE WHEN event_type = 'candidate_accepted' THEN payload_json ->> '$.kind' END) = 'completion') AS completion_count,
  COUNT(*) FILTER (WHERE (CASE WHEN event_type = 'candidate_accepted' THEN payload_json ->> '$.kind' END) = 'correction') AS correction_count,
  COUNT(*) FILTER (WHERE (CASE WHEN event_type = 'candidate_accepted' THEN payload_json ->> '$.kind' END) = 'personal') AS personal_count,
  COUNT(*) FILTER (WHERE (CASE WHEN event_type = 'candidate_accepted' THEN payload_json ->> '$.kind' END) = 'mixed') AS mixed_count
`.trim();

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
    CREATE INDEX IF NOT EXISTS idx_input_events_device_type_occurred_id
      ON input_events (device_id, event_type, occurred_at_ms, event_id);
    CREATE INDEX IF NOT EXISTS idx_input_events_device_occurred_id
      ON input_events (device_id, occurred_at_ms, event_id);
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
      enabled INTEGER NOT NULL DEFAULT 1,
      display_name TEXT,
      platform TEXT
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
    CREATE INDEX IF NOT EXISTS idx_voice_events_corrected_occurred
      ON voice_events (occurred_at_ms, event_id)
      WHERE corrected_text IS NOT NULL AND length(corrected_text) > 0;

    CREATE TABLE IF NOT EXISTS training_datasets (
      dataset_version TEXT PRIMARY KEY,
      as_of_ms INTEGER NOT NULL,
      half_life_days REAL NOT NULL,
      sample_count INTEGER NOT NULL DEFAULT 0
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

    CREATE TABLE IF NOT EXISTS rollup_meta (
      key TEXT PRIMARY KEY,
      value TEXT NOT NULL
    ) STRICT;

    CREATE TABLE IF NOT EXISTS input_daily_rollups (
      day_key INTEGER PRIMARY KEY,
      event_count INTEGER NOT NULL,
      candidate_accepted_count INTEGER NOT NULL,
      completion_count INTEGER NOT NULL,
      correction_count INTEGER NOT NULL,
      personal_count INTEGER NOT NULL,
      mixed_count INTEGER NOT NULL
    ) STRICT;

    CREATE TABLE IF NOT EXISTS input_daily_devices (
      day_key INTEGER NOT NULL,
      device_id TEXT NOT NULL,
      PRIMARY KEY (day_key, device_id)
    ) STRICT, WITHOUT ROWID;

    CREATE TABLE IF NOT EXISTS input_daily_apps (
      day_key INTEGER NOT NULL,
      app_id TEXT NOT NULL,
      PRIMARY KEY (day_key, app_id)
    ) STRICT, WITHOUT ROWID;

    CREATE TABLE IF NOT EXISTS voice_daily_rollups (
      day_key INTEGER PRIMARY KEY,
      event_count INTEGER NOT NULL,
      session_count INTEGER NOT NULL,
      transcript_count INTEGER NOT NULL,
      correction_count INTEGER NOT NULL,
      exact_match_sum INTEGER NOT NULL,
      exact_match_count INTEGER NOT NULL
    ) STRICT;

    CREATE TABLE IF NOT EXISTS voice_daily_sessions (
      day_key INTEGER NOT NULL,
      session_id TEXT NOT NULL,
      PRIMARY KEY (day_key, session_id)
    ) STRICT, WITHOUT ROWID;

    CREATE TABLE IF NOT EXISTS input_model_daily_rollups (
      day_key INTEGER NOT NULL,
      model_id TEXT NOT NULL,
      model_version TEXT NOT NULL,
      event_count INTEGER NOT NULL,
      last_occurred_at_ms INTEGER NOT NULL,
      PRIMARY KEY (day_key, model_id, model_version)
    ) STRICT, WITHOUT ROWID;

    CREATE TABLE IF NOT EXISTS voice_model_daily_rollups (
      day_key INTEGER NOT NULL,
      model_id TEXT NOT NULL,
      model_version TEXT NOT NULL,
      session_count INTEGER NOT NULL,
      last_started_at_ms INTEGER NOT NULL,
      PRIMARY KEY (day_key, model_id, model_version)
    ) STRICT, WITHOUT ROWID;

    DELETE FROM rollup_meta
    WHERE key = '${SELECTION_SAMPLES_META_KEY}' AND (
      NOT EXISTS (SELECT 1 FROM sqlite_schema WHERE type = 'table' AND name = 'selection_samples')
      OR NOT EXISTS (SELECT 1 FROM sqlite_schema WHERE type = 'trigger' AND name = 'trg_input_events_selection_samples_insert')
      OR NOT EXISTS (SELECT 1 FROM sqlite_schema WHERE type = 'trigger' AND name = 'trg_input_events_selection_samples_delete')
    );

    CREATE TABLE IF NOT EXISTS selection_samples (
      event_id TEXT PRIMARY KEY,
      occurred_at_ms INTEGER NOT NULL,
      received_at_ms INTEGER NOT NULL,
      model_id TEXT,
      model_version TEXT,
      input TEXT NOT NULL,
      candidate TEXT NOT NULL,
      spelling ANY NOT NULL,
      kind TEXT NOT NULL,
      ranker_version ANY
    ) STRICT;

    CREATE INDEX IF NOT EXISTS idx_selection_samples_occurred_id
      ON selection_samples (occurred_at_ms DESC, event_id DESC);

    CREATE TRIGGER IF NOT EXISTS trg_input_events_daily_rollup_insert
    AFTER INSERT ON input_events
    WHEN NEW.occurred_at_ms >= 0
    BEGIN
      INSERT INTO input_daily_rollups (
        day_key, event_count, candidate_accepted_count,
        completion_count, correction_count, personal_count, mixed_count
      ) VALUES (
        NEW.occurred_at_ms / 86400000,
        1,
        CASE WHEN NEW.event_type = 'candidate_accepted' THEN 1 ELSE 0 END,
        CASE WHEN NEW.event_type = 'candidate_accepted' AND (NEW.payload_json ->> '$.kind') = 'completion' THEN 1 ELSE 0 END,
        CASE WHEN NEW.event_type = 'candidate_accepted' AND (NEW.payload_json ->> '$.kind') = 'correction' THEN 1 ELSE 0 END,
        CASE WHEN NEW.event_type = 'candidate_accepted' AND (NEW.payload_json ->> '$.kind') = 'personal' THEN 1 ELSE 0 END,
        CASE WHEN NEW.event_type = 'candidate_accepted' AND (NEW.payload_json ->> '$.kind') = 'mixed' THEN 1 ELSE 0 END
      )
      ON CONFLICT (day_key) DO UPDATE SET
        event_count = event_count + 1,
        candidate_accepted_count = candidate_accepted_count + excluded.candidate_accepted_count,
        completion_count = completion_count + excluded.completion_count,
        correction_count = correction_count + excluded.correction_count,
        personal_count = personal_count + excluded.personal_count,
        mixed_count = mixed_count + excluded.mixed_count;

      INSERT OR IGNORE INTO input_daily_devices (day_key, device_id)
      VALUES (NEW.occurred_at_ms / 86400000, NEW.device_id);

      INSERT OR IGNORE INTO input_daily_apps (day_key, app_id)
      SELECT NEW.occurred_at_ms / 86400000, NEW.app_id
      WHERE NEW.app_id IS NOT NULL;

      INSERT INTO input_model_daily_rollups (
        day_key, model_id, model_version, event_count, last_occurred_at_ms
      )
      SELECT
        NEW.occurred_at_ms / 86400000,
        NEW.model_id,
        COALESCE(NEW.model_version, ''),
        1,
        NEW.occurred_at_ms
      WHERE NEW.model_id IS NOT NULL
      ON CONFLICT (day_key, model_id, model_version) DO UPDATE SET
        event_count = event_count + 1,
        last_occurred_at_ms = MAX(last_occurred_at_ms, excluded.last_occurred_at_ms);
    END;

    CREATE TRIGGER IF NOT EXISTS trg_voice_sessions_daily_rollup_insert
    AFTER INSERT ON voice_sessions
    WHEN NEW.started_at_ms >= 0 AND NEW.model_id IS NOT NULL
    BEGIN
      INSERT INTO voice_model_daily_rollups (
        day_key, model_id, model_version, session_count, last_started_at_ms
      ) VALUES (
        NEW.started_at_ms / 86400000,
        NEW.model_id,
        COALESCE(NEW.model_version, ''),
        1,
        NEW.started_at_ms
      )
      ON CONFLICT (day_key, model_id, model_version) DO UPDATE SET
        session_count = session_count + 1,
        last_started_at_ms = MAX(last_started_at_ms, excluded.last_started_at_ms);
    END;

    CREATE TRIGGER IF NOT EXISTS trg_voice_events_daily_rollup_insert
    AFTER INSERT ON voice_events
    WHEN NEW.occurred_at_ms >= 0
    BEGIN
      INSERT INTO voice_daily_rollups (
        day_key, event_count, session_count, transcript_count,
        correction_count, exact_match_sum, exact_match_count
      ) VALUES (
        NEW.occurred_at_ms / 86400000,
        1,
        CASE WHEN EXISTS (
          SELECT 1 FROM voice_daily_sessions
          WHERE day_key = NEW.occurred_at_ms / 86400000 AND session_id = NEW.session_id
        ) THEN 0 ELSE 1 END,
        CASE WHEN NEW.event_type = 'final_transcript' THEN 1 ELSE 0 END,
        CASE WHEN NEW.corrected_text IS NOT NULL AND length(NEW.corrected_text) > 0 THEN 1 ELSE 0 END,
        CASE WHEN NEW.final_text IS NOT NULL AND NEW.corrected_text IS NOT NULL AND NEW.final_text = NEW.corrected_text THEN 1 ELSE 0 END,
        CASE WHEN NEW.final_text IS NOT NULL AND NEW.corrected_text IS NOT NULL THEN 1 ELSE 0 END
      )
      ON CONFLICT (day_key) DO UPDATE SET
        event_count = event_count + 1,
        session_count = session_count + excluded.session_count,
        transcript_count = transcript_count + excluded.transcript_count,
        correction_count = correction_count + excluded.correction_count,
        exact_match_sum = exact_match_sum + excluded.exact_match_sum,
        exact_match_count = exact_match_count + excluded.exact_match_count;

      INSERT OR IGNORE INTO voice_daily_sessions (day_key, session_id)
      VALUES (NEW.occurred_at_ms / 86400000, NEW.session_id);
    END;

    CREATE TRIGGER IF NOT EXISTS trg_input_events_selection_samples_insert
    AFTER INSERT ON input_events
    WHEN NEW.event_type = 'candidate_accepted'
      AND json_type(NEW.payload_json, '$.input') = 'text'
      AND length(NEW.payload_json ->> '$.input') > 0
      AND json_type(NEW.payload_json, '$.candidate') = 'text'
      AND length(NEW.payload_json ->> '$.candidate') > 0
      AND lower(NEW.payload_json ->> '$.input') <> lower(NEW.payload_json ->> '$.candidate')
      AND COALESCE(NEW.payload_json ->> '$.kind', 'pinyin') IN ('pinyin', 'personal', 'completion', 'correction', 'mixed', 'english')
    BEGIN
      INSERT OR REPLACE INTO selection_samples (
        event_id, occurred_at_ms, received_at_ms, model_id, model_version,
        input, candidate, spelling, kind, ranker_version
      ) VALUES (
        NEW.event_id,
        NEW.occurred_at_ms,
        NEW.received_at_ms,
        NEW.model_id,
        NEW.model_version,
        NEW.payload_json ->> '$.input',
        NEW.payload_json ->> '$.candidate',
        COALESCE(NEW.payload_json ->> '$.spelling', NEW.payload_json ->> '$.input'),
        COALESCE(NEW.payload_json ->> '$.kind', 'pinyin'),
        NEW.payload_json ->> '$.ranker_version'
      );
    END;

    CREATE TRIGGER IF NOT EXISTS trg_input_events_selection_samples_delete
    AFTER DELETE ON input_events
    BEGIN
      DELETE FROM selection_samples WHERE event_id = OLD.event_id;
    END;
  `);
  ensureHabitDevicesSchema(database);
  ensureTrainingDatasetsSampleCountColumn(database);
  database.exec(`
    CREATE TRIGGER IF NOT EXISTS trg_training_samples_dataset_count_insert
    AFTER INSERT ON training_samples
    BEGIN
      UPDATE training_datasets
      SET sample_count = sample_count + 1
      WHERE dataset_version = NEW.dataset_version;
    END;

    CREATE TRIGGER IF NOT EXISTS trg_training_samples_dataset_count_delete
    AFTER DELETE ON training_samples
    BEGIN
      UPDATE training_datasets
      SET sample_count = MAX(0, sample_count - 1)
      WHERE dataset_version = OLD.dataset_version;
    END;

    CREATE TRIGGER IF NOT EXISTS trg_training_samples_dataset_count_update
    AFTER UPDATE OF dataset_version ON training_samples
    WHEN OLD.dataset_version IS NOT NEW.dataset_version
    BEGIN
      UPDATE training_datasets
      SET sample_count = MAX(0, sample_count - 1)
      WHERE dataset_version = OLD.dataset_version;

      UPDATE training_datasets
      SET sample_count = sample_count + 1
      WHERE dataset_version = NEW.dataset_version;
    END;
  `);
  ensureSelectionSamplesBackfilled(database);
  ensureDailyRollupsBackfilled(database);
  ensureTrainingDatasetCountsBackfilled(database);
  return database;
}

function ensureHabitDevicesSchema(database) {
  const columns = new Set(
    database.prepare('PRAGMA table_info(habit_devices)').all().map(column => column.name)
  );
  if (!columns.has('display_name')) {
    database.exec('ALTER TABLE habit_devices ADD COLUMN display_name TEXT');
  }
  if (!columns.has('platform')) {
    database.exec('ALTER TABLE habit_devices ADD COLUMN platform TEXT');
  }
}

function ensureTrainingDatasetsSampleCountColumn(database) {
  const columns = database.prepare('PRAGMA table_info(training_datasets)').all();
  if (!columns.some(column => column.name === 'sample_count')) {
    database.exec('ALTER TABLE training_datasets ADD COLUMN sample_count INTEGER NOT NULL DEFAULT 0');
  }
}

function hasRollupDrift(database) {
  const inputDrift = database.prepare(`
    SELECT
      (SELECT COUNT(*) FROM input_events WHERE occurred_at_ms >= 0) AS raw_count,
      (SELECT COALESCE(SUM(event_count), 0) FROM input_daily_rollups) AS rollup_count,
      (SELECT COUNT(*) FROM input_events WHERE occurred_at_ms >= 0 AND model_id IS NOT NULL) AS raw_model_count,
      (SELECT COALESCE(SUM(event_count), 0) FROM input_model_daily_rollups) AS rollup_model_count
  `).get();
  if (
    inputDrift.raw_count !== inputDrift.rollup_count
    || inputDrift.raw_model_count !== inputDrift.rollup_model_count
  ) {
    return true;
  }

  const voiceDrift = database.prepare(`
    SELECT
      (SELECT COUNT(*) FROM voice_events WHERE occurred_at_ms >= 0) AS raw_event_count,
      (SELECT COALESCE(SUM(event_count), 0) FROM voice_daily_rollups) AS rollup_event_count,
      (SELECT COUNT(*) FROM voice_sessions WHERE started_at_ms >= 0 AND model_id IS NOT NULL) AS raw_model_count,
      (SELECT COALESCE(SUM(session_count), 0) FROM voice_model_daily_rollups) AS rollup_model_count
  `).get();
  return (
    voiceDrift.raw_event_count !== voiceDrift.rollup_event_count
    || voiceDrift.raw_model_count !== voiceDrift.rollup_model_count
  );
}

function ensureDailyRollupsBackfilled(database) {
  const ready = database.prepare('SELECT value FROM rollup_meta WHERE key = ?').get(ROLLUP_META_KEY);
  if (ready?.value === '1' && !hasRollupDrift(database)) return;

  database.exec('BEGIN IMMEDIATE');
  try {
    const inside = database.prepare('SELECT value FROM rollup_meta WHERE key = ?').get(ROLLUP_META_KEY);
    if (inside?.value === '1' && !hasRollupDrift(database)) {
      database.exec('COMMIT');
      return;
    }

    database.exec(`
      DELETE FROM input_daily_rollups;
      DELETE FROM input_daily_devices;
      DELETE FROM input_daily_apps;
      DELETE FROM voice_daily_rollups;
      DELETE FROM voice_daily_sessions;
      DELETE FROM input_model_daily_rollups;
      DELETE FROM voice_model_daily_rollups;

      INSERT INTO input_daily_rollups (
        day_key, event_count, candidate_accepted_count,
        completion_count, correction_count, personal_count, mixed_count
      )
      SELECT
        occurred_at_ms / 86400000 AS day_key,
        COUNT(*) AS event_count,
        ${ACCEPTED_KIND_COUNT_COLUMNS}
      FROM input_events
      WHERE occurred_at_ms >= 0
      GROUP BY occurred_at_ms / 86400000;

      INSERT INTO input_daily_devices (day_key, device_id)
      SELECT DISTINCT occurred_at_ms / 86400000, device_id
      FROM input_events
      WHERE occurred_at_ms >= 0;

      INSERT INTO input_daily_apps (day_key, app_id)
      SELECT DISTINCT occurred_at_ms / 86400000, app_id
      FROM input_events
      WHERE occurred_at_ms >= 0 AND app_id IS NOT NULL;

      INSERT INTO voice_daily_rollups (
        day_key, event_count, session_count, transcript_count,
        correction_count, exact_match_sum, exact_match_count
      )
      SELECT
        occurred_at_ms / 86400000 AS day_key,
        COUNT(*) AS event_count,
        COUNT(DISTINCT session_id) AS session_count,
        COUNT(*) FILTER (WHERE event_type = 'final_transcript') AS transcript_count,
        COALESCE(SUM(CASE WHEN corrected_text IS NOT NULL AND length(corrected_text) > 0 THEN 1 ELSE 0 END), 0) AS correction_count,
        COALESCE(SUM(CASE WHEN final_text IS NOT NULL AND corrected_text IS NOT NULL AND final_text = corrected_text THEN 1 ELSE 0 END), 0) AS exact_match_sum,
        COALESCE(SUM(CASE WHEN final_text IS NOT NULL AND corrected_text IS NOT NULL THEN 1 ELSE 0 END), 0) AS exact_match_count
      FROM voice_events
      WHERE occurred_at_ms >= 0
      GROUP BY occurred_at_ms / 86400000;

      INSERT INTO voice_daily_sessions (day_key, session_id)
      SELECT DISTINCT occurred_at_ms / 86400000, session_id
      FROM voice_events
      WHERE occurred_at_ms >= 0;

      INSERT INTO input_model_daily_rollups (
        day_key, model_id, model_version, event_count, last_occurred_at_ms
      )
      SELECT
        occurred_at_ms / 86400000 AS day_key,
        model_id,
        COALESCE(model_version, '') AS model_version,
        COUNT(*) AS event_count,
        MAX(occurred_at_ms) AS last_occurred_at_ms
      FROM input_events
      WHERE occurred_at_ms >= 0 AND model_id IS NOT NULL
      GROUP BY occurred_at_ms / 86400000, model_id, COALESCE(model_version, '');

      INSERT INTO voice_model_daily_rollups (
        day_key, model_id, model_version, session_count, last_started_at_ms
      )
      SELECT
        started_at_ms / 86400000 AS day_key,
        model_id,
        COALESCE(model_version, '') AS model_version,
        COUNT(*) AS session_count,
        MAX(started_at_ms) AS last_started_at_ms
      FROM voice_sessions
      WHERE started_at_ms >= 0 AND model_id IS NOT NULL
      GROUP BY started_at_ms / 86400000, model_id, COALESCE(model_version, '');
    `);

    database.prepare('INSERT OR REPLACE INTO rollup_meta (key, value) VALUES (?, ?)').run(ROLLUP_META_KEY, '1');
    database.exec('COMMIT');
  } catch (error) {
    database.exec('ROLLBACK');
    throw error;
  }
}

function hasTrainingDatasetCountDrift(database) {
  return !!database.prepare(`
    SELECT 1 FROM training_datasets d
    WHERE d.sample_count <> (
      SELECT COUNT(*) FROM training_samples s WHERE s.dataset_version = d.dataset_version
    )
    LIMIT 1
  `).get();
}

function ensureTrainingDatasetCountsBackfilled(database) {
  const ready = database.prepare('SELECT value FROM rollup_meta WHERE key = ?').get(TRAINING_DATASET_COUNTS_META_KEY);
  if (ready?.value === '1' && !hasTrainingDatasetCountDrift(database)) return;

  database.exec('BEGIN IMMEDIATE');
  try {
    const inside = database.prepare('SELECT value FROM rollup_meta WHERE key = ?').get(TRAINING_DATASET_COUNTS_META_KEY);
    if (inside?.value === '1' && !hasTrainingDatasetCountDrift(database)) {
      database.exec('COMMIT');
      return;
    }

    database.exec(`
      UPDATE training_datasets
      SET sample_count = (
        SELECT COUNT(*)
        FROM training_samples s
        WHERE s.dataset_version = training_datasets.dataset_version
      );
    `);

    database.prepare('INSERT OR REPLACE INTO rollup_meta (key, value) VALUES (?, ?)').run(
      TRAINING_DATASET_COUNTS_META_KEY,
      '1'
    );
    database.exec('COMMIT');
  } catch (error) {
    database.exec('ROLLBACK');
    throw error;
  }
}

function ensureSelectionSamplesBackfilled(database) {
  const ready = database.prepare('SELECT value FROM rollup_meta WHERE key = ?').get(SELECTION_SAMPLES_META_KEY);
  if (ready?.value === '1' && !hasRollupDrift(database)) return;

  database.exec('BEGIN IMMEDIATE');
  try {
    database.exec(`
      DELETE FROM selection_samples;

      INSERT INTO selection_samples (
        event_id, occurred_at_ms, received_at_ms, model_id, model_version,
        input, candidate, spelling, kind, ranker_version
      )
      SELECT
        event_id,
        occurred_at_ms,
        received_at_ms,
        model_id,
        model_version,
        payload_json ->> '$.input' AS input,
        payload_json ->> '$.candidate' AS candidate,
        COALESCE(payload_json ->> '$.spelling', payload_json ->> '$.input') AS spelling,
        COALESCE(payload_json ->> '$.kind', 'pinyin') AS kind,
        payload_json ->> '$.ranker_version' AS ranker_version
      FROM input_events
      WHERE event_type = 'candidate_accepted'
        AND json_type(payload_json, '$.input') = 'text' AND length(input) > 0
        AND json_type(payload_json, '$.candidate') = 'text' AND length(candidate) > 0
        AND lower(input) <> lower(candidate)
        AND kind IN ('pinyin', 'personal', 'completion', 'correction', 'mixed', 'english');
    `);

    database.prepare('INSERT OR REPLACE INTO rollup_meta (key, value) VALUES (?, ?)').run(SELECTION_SAMPLES_META_KEY, '1');
    database.exec('COMMIT');
  } catch (error) {
    database.exec('ROLLBACK');
    throw error;
  }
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

function conflict(message, conflictId = null) {
  const error = new Error(message);
  error.code = 'JIZHU_CONFLICT';
  if (conflictId !== null) error.conflictId = conflictId;
  return error;
}

function isPlainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function collectDeviceContact(contacts, deviceId, input) {
  if (typeof deviceId !== 'string' || !deviceId.trim() || deviceId.length > 256) return;
  const platform = input?.platform;
  const displayName = input?.display_name ?? input?.device_name;
  const existing = contacts.get(deviceId);
  if (!existing) {
    contacts.set(deviceId, { platform, display_name: displayName });
    return;
  }
  if (existing.platform === undefined && platform !== undefined) existing.platform = platform;
  if (existing.display_name === undefined && displayName !== undefined) existing.display_name = displayName;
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
    if (!sameEvent) throw conflict(`input event already exists with different content: ${eventId}`, eventId);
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
    if (!sameSession) throw conflict(`voice session already exists with different content: ${sessionId}`, sessionId);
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

function insertVoiceEventInTx(database, sessionId, input, nowMs = Date.now()) {
  requiredString(sessionId, 'session_id');
  if (!isPlainObject(input)) throw new TypeError('voice event must be an object');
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
    if (!sameEvent) throw conflict(`voice event already exists with different content: ${eventId}`, eventId);
    return withCreatedFlag(false, mapVoiceEvent(existing), 'event');
  }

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
  return withCreatedFlag(true, mapVoiceEvent(inserted), 'event');
}

export function insertVoiceEvent(database, sessionId, input, nowMs = Date.now()) {
  database.exec('BEGIN IMMEDIATE');
  try {
    const result = insertVoiceEventInTx(database, sessionId, input, nowMs);
    database.exec('COMMIT');
    return result;
  } catch (error) {
    database.exec('ROLLBACK');
    throw error;
  }
}

export function insertInputEventsBatch(database, items, { nowMs = Date.now(), onDeviceContact } = {}) {
  if (!Array.isArray(items)) {
    throw new TypeError('events must be an array');
  }
  if (items.length < 1 || items.length > MAX_BATCH_ITEMS) {
    throw new RangeError(`events batch size must be between 1 and ${MAX_BATCH_ITEMS}`);
  }
  for (const item of items) {
    if (!isPlainObject(item)) {
      throw new TypeError('each input event must be an object');
    }
  }

  const events = [];
  const eventIds = [];
  const contacts = new Map();
  let createdCount = 0;

  database.exec('BEGIN IMMEDIATE');
  try {
    for (const item of items) {
      const result = insertInputEvent(database, item, nowMs);
      if (result.created) createdCount++;
      events.push(result.event);
      eventIds.push(result.event_id);
      collectDeviceContact(contacts, result.device_id, item);
    }
    if (typeof onDeviceContact === 'function') {
      for (const [deviceId, metadata] of contacts) {
        onDeviceContact(deviceId, metadata);
      }
    }
    database.exec('COMMIT');
  } catch (error) {
    database.exec('ROLLBACK');
    throw error;
  }

  return {
    created: createdCount > 0,
    created_count: createdCount,
    deduplicated_count: events.length - createdCount,
    event_ids: eventIds,
    events
  };
}

export function insertVoiceSessionsBatch(database, bundles, { nowMs = Date.now(), onDeviceContact } = {}) {
  if (!Array.isArray(bundles)) {
    throw new TypeError('sessions must be an array');
  }
  if (bundles.length < 1 || bundles.length > MAX_BATCH_ITEMS) {
    throw new RangeError(`sessions batch size must be between 1 and ${MAX_BATCH_ITEMS}`);
  }
  for (const bundle of bundles) {
    if (!isPlainObject(bundle) || !isPlainObject(bundle.session) || !Array.isArray(bundle.events)) {
      throw new TypeError('each voice session bundle must contain a session object and events array');
    }
  }

  const results = [];
  const sessions = [];
  const sessionIds = [];
  const contacts = new Map();
  let anyCreated = false;

  database.exec('BEGIN IMMEDIATE');
  try {
    for (const bundle of bundles) {
      const sessionInput = bundle.session;
      const sessionResult = createVoiceSession(database, sessionInput);
      if (sessionResult.created) anyCreated = true;

      const hasDeviceMetadata = sessionInput.platform !== undefined
        || sessionInput.display_name !== undefined
        || sessionInput.device_name !== undefined;
      if (hasDeviceMetadata) {
        collectDeviceContact(contacts, sessionResult.device_id, sessionInput);
      }

      const bundleEvents = [];
      const bundleEventIds = [];
      let bundleCreated = sessionResult.created;
      for (const voiceEvent of bundle.events) {
        const eventResult = insertVoiceEventInTx(database, sessionResult.session_id, voiceEvent, nowMs);
        if (eventResult.created) {
          anyCreated = true;
          bundleCreated = true;
        }
        bundleEvents.push(eventResult.event);
        bundleEventIds.push(eventResult.event_id);
      }

      const latestSession = getVoiceSession(database, sessionResult.session_id);
      sessions.push(latestSession);
      sessionIds.push(latestSession.session_id);
      results.push({
        session_id: latestSession.session_id,
        session: latestSession,
        event_ids: bundleEventIds,
        events: bundleEvents,
        created: bundleCreated
      });
    }
    if (typeof onDeviceContact === 'function') {
      for (const [deviceId, metadata] of contacts) {
        onDeviceContact(deviceId, metadata);
      }
    }
    database.exec('COMMIT');
  } catch (error) {
    database.exec('ROLLBACK');
    throw error;
  }

  return {
    created: anyCreated,
    session_ids: sessionIds,
    sessions,
    results
  };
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
      database.prepare(
        'INSERT INTO training_datasets (dataset_version, as_of_ms, half_life_days) VALUES (?, ?, ?)'
      ).run(datasetVersion, asOfMs, halfLifeDays);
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
    WHERE occurred_at_ms <= ?
      AND corrected_text IS NOT NULL
      AND length(corrected_text) > 0
      AND NOT EXISTS (
        SELECT 1
        FROM training_samples s
        WHERE s.source_event_id = voice_events.event_id
          AND s.dataset_version = ?
      )
    ORDER BY occurred_at_ms ASC
  `).iterate(asOfMs, datasetVersion);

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
  const whereClause = hasDatasetVersion ? 'WHERE s.dataset_version = ?' : '';
  const params = hasDatasetVersion ? [datasetVersion, limit] : [limit];
  const rows = database.prepare(`
    SELECT s.*, d.as_of_ms, d.half_life_days, v.model_id, v.model_version
    FROM training_samples s
    LEFT JOIN training_datasets d USING (dataset_version)
    LEFT JOIN voice_events e ON e.event_id = s.source_event_id
    LEFT JOIN voice_sessions v ON v.session_id = e.session_id
    ${whereClause}
    ORDER BY s.sample_at_ms ASC, s.sample_id ASC
    LIMIT ?
  `).all(...params);
  return rows.map(mapTrainingSample);
}

export function selectionSamples(database, { fromMs, toMs, limit }) {
  const rows = database.prepare(`
    SELECT event_id, occurred_at_ms, received_at_ms, model_id, model_version,
      input, candidate, spelling, kind, ranker_version
    FROM selection_samples
    WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
    ORDER BY occurred_at_ms DESC, event_id DESC
    LIMIT ?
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

function splitUtcDayWindow(from, to) {
  if (from < 0 || to <= from) {
    return { useRollups: false };
  }
  const fullStartDay = Math.ceil(from / DAY_MS);
  const fullEndDayExclusive = Math.floor(to / DAY_MS);
  if (fullStartDay >= fullEndDayExclusive) {
    return { useRollups: false };
  }
  const fullStartMs = fullStartDay * DAY_MS;
  const fullEndMs = fullEndDayExclusive * DAY_MS;
  return {
    useRollups: true,
    fullStartDay,
    fullEndDayExclusive,
    fullStartMs,
    fullEndMs,
    hasLeftBoundary: from < fullStartMs,
    hasRightBoundary: fullEndMs < to
  };
}

function getRawStatistics(database, range) {
  const input = database.prepare(`
    SELECT
      COUNT(*) AS event_count,
      COUNT(DISTINCT device_id) AS device_count,
      COUNT(DISTINCT app_id) AS app_count,
      ${ACCEPTED_KIND_COUNT_COLUMNS}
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
        Math.floor(Math.ceil(range.from) / DAY_MS),
        Math.floor((Math.ceil(range.to) - 1) / DAY_MS),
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

function queryInputBoundaryCounts(database, dayKey, fromMs, toMs) {
  return database.prepare(`
    SELECT
      strftime('%Y-%m-%d', ? * 86400, 'unixepoch') AS day,
      COUNT(*) AS event_count,
      ${ACCEPTED_KIND_COUNT_COLUMNS}
    FROM input_events
    WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
  `).get(dayKey, fromMs, toMs);
}

function queryVoiceBoundaryCounts(database, dayKey, fromMs, toMs) {
  return database.prepare(`
    SELECT
      strftime('%Y-%m-%d', ? * 86400, 'unixepoch') AS day,
      COUNT(*) AS event_count,
      COUNT(DISTINCT session_id) AS session_count,
      COUNT(*) FILTER (WHERE event_type = 'final_transcript') AS transcript_count,
      COALESCE(SUM(CASE WHEN corrected_text IS NOT NULL AND length(corrected_text) > 0 THEN 1 ELSE 0 END), 0) AS correction_count,
      COALESCE(SUM(CASE
        WHEN final_text IS NOT NULL AND corrected_text IS NOT NULL
        THEN CASE WHEN final_text = corrected_text THEN 1.0 ELSE 0.0 END
      END), 0) AS exact_match_sum,
      COUNT(CASE
        WHEN final_text IS NOT NULL AND corrected_text IS NOT NULL
        THEN CASE WHEN final_text = corrected_text THEN 1.0 ELSE 0.0 END
      END) AS exact_match_count
    FROM voice_events
    WHERE occurred_at_ms >= ? AND occurred_at_ms < ?
  `).get(dayKey, fromMs, toMs);
}

function queryDistinctAcrossRollupAndBoundaries(database, { rollupTable, rawTable, column, extraRawCondition = '', window, range }) {
  if (!window.hasLeftBoundary && !window.hasRightBoundary) {
    return database.prepare(`
      SELECT COUNT(DISTINCT ${column}) AS count
      FROM ${rollupTable}
      WHERE day_key >= ? AND day_key < ?
    `).get(window.fullStartDay, window.fullEndDayExclusive).count;
  }

  const parts = [`SELECT ${column} FROM ${rollupTable} WHERE day_key >= ? AND day_key < ?`];
  const params = [window.fullStartDay, window.fullEndDayExclusive];
  const rawFilter = extraRawCondition ? ` AND ${extraRawCondition}` : '';

  if (window.hasLeftBoundary) {
    parts.push(`SELECT ${column} FROM ${rawTable} WHERE occurred_at_ms >= ? AND occurred_at_ms < ?${rawFilter}`);
    params.push(range.from, window.fullStartMs);
  }
  if (window.hasRightBoundary) {
    parts.push(`SELECT ${column} FROM ${rawTable} WHERE occurred_at_ms >= ? AND occurred_at_ms < ?${rawFilter}`);
    params.push(window.fullEndMs, range.to);
  }

  return database.prepare(`SELECT COUNT(*) AS count FROM (${parts.join(' UNION ')})`).get(...params).count;
}

function accumulateInputRollupRows(rows) {
  let eventCount = 0;
  let candidateAcceptedCount = 0;
  let completionCount = 0;
  let correctionCount = 0;
  let personalCount = 0;
  let mixedCount = 0;
  const daily = [];

  for (const row of rows) {
    if (!row || row.event_count <= 0) continue;
    eventCount += row.event_count;
    candidateAcceptedCount += row.candidate_accepted_count;
    completionCount += row.completion_count;
    correctionCount += row.correction_count;
    personalCount += row.personal_count;
    mixedCount += row.mixed_count;
    daily.push({ day: row.day, event_count: row.event_count });
  }

  return {
    event_count: eventCount,
    candidate_accepted_count: candidateAcceptedCount,
    completion_count: completionCount,
    correction_count: correctionCount,
    personal_count: personalCount,
    mixed_count: mixedCount,
    daily
  };
}

function accumulateVoiceRollupRows(rows) {
  let eventCount = 0;
  let correctionCount = 0;
  let exactMatchSum = 0;
  let exactMatchCount = 0;
  const voiceDaily = [];

  for (const row of rows) {
    if (!row || row.event_count <= 0) continue;
    eventCount += row.event_count;
    correctionCount += row.correction_count;
    exactMatchSum += row.exact_match_sum;
    exactMatchCount += row.exact_match_count;
    voiceDaily.push({
      day: row.day,
      session_count: row.session_count,
      transcript_count: row.transcript_count,
      correction_count: row.correction_count
    });
  }

  return {
    event_count: eventCount,
    correction_count: correctionCount,
    exact_final_match_rate: exactMatchCount > 0 ? exactMatchSum / exactMatchCount : null,
    voice_daily: voiceDaily
  };
}

export function getStatistics(database, { fromMs = 0, toMs = Date.now() } = {}) {
  const range = { from: Number(fromMs), to: Number(toMs) };
  if (!Number.isFinite(range.from) || !Number.isFinite(range.to)) {
    throw new TypeError('fromMs and toMs must be finite numbers');
  }

  const window = splitUtcDayWindow(range.from, range.to);
  if (!window.useRollups) {
    return getRawStatistics(database, range);
  }

  const inputRollupRows = database.prepare(`
    SELECT
      strftime('%Y-%m-%d', day_key * 86400, 'unixepoch') AS day,
      event_count,
      candidate_accepted_count,
      completion_count,
      correction_count,
      personal_count,
      mixed_count
    FROM input_daily_rollups
    WHERE day_key >= ? AND day_key < ?
    ORDER BY day_key ASC
  `).all(window.fullStartDay, window.fullEndDayExclusive);

  const leftInput = window.hasLeftBoundary
    ? queryInputBoundaryCounts(database, window.fullStartDay - 1, range.from, window.fullStartMs)
    : null;
  const rightInput = window.hasRightBoundary
    ? queryInputBoundaryCounts(database, window.fullEndDayExclusive, window.fullEndMs, range.to)
    : null;
  const inputTotals = accumulateInputRollupRows([leftInput, ...inputRollupRows, rightInput]);

  const deviceCount = queryDistinctAcrossRollupAndBoundaries(database, {
    rollupTable: 'input_daily_devices',
    rawTable: 'input_events',
    column: 'device_id',
    window,
    range
  });
  const appCount = queryDistinctAcrossRollupAndBoundaries(database, {
    rollupTable: 'input_daily_apps',
    rawTable: 'input_events',
    column: 'app_id',
    extraRawCondition: 'app_id IS NOT NULL',
    window,
    range
  });

  const voiceRollupRows = database.prepare(`
    SELECT
      strftime('%Y-%m-%d', day_key * 86400, 'unixepoch') AS day,
      event_count,
      session_count,
      transcript_count,
      correction_count,
      exact_match_sum,
      exact_match_count
    FROM voice_daily_rollups
    WHERE day_key >= ? AND day_key < ?
    ORDER BY day_key ASC
  `).all(window.fullStartDay, window.fullEndDayExclusive);

  const leftVoice = window.hasLeftBoundary
    ? queryVoiceBoundaryCounts(database, window.fullStartDay - 1, range.from, window.fullStartMs)
    : null;
  const rightVoice = window.hasRightBoundary
    ? queryVoiceBoundaryCounts(database, window.fullEndDayExclusive, window.fullEndMs, range.to)
    : null;
  const voiceTotals = accumulateVoiceRollupRows([leftVoice, ...voiceRollupRows, rightVoice]);

  const voiceSessionCount = queryDistinctAcrossRollupAndBoundaries(database, {
    rollupTable: 'voice_daily_sessions',
    rawTable: 'voice_events',
    column: 'session_id',
    window,
    range
  });

  return {
    from_ms: range.from,
    to_ms: range.to,
    input: {
      event_count: inputTotals.event_count,
      device_count: deviceCount,
      app_count: appCount,
      candidate_accepted_count: inputTotals.candidate_accepted_count,
      completion_count: inputTotals.completion_count,
      correction_count: inputTotals.correction_count,
      personal_count: inputTotals.personal_count,
      mixed_count: inputTotals.mixed_count
    },
    voice: {
      event_count: voiceTotals.event_count,
      session_count: voiceSessionCount,
      correction_count: voiceTotals.correction_count,
      exact_final_match_rate: voiceTotals.exact_final_match_rate
    },
    daily: inputTotals.daily,
    voice_daily: voiceTotals.voice_daily
  };
}

function buildModelBoundarySelect({ rawTable, countCol, lastTimeCol, rawTimeCol }) {
  return `
    SELECT model_id, COALESCE(model_version, '') AS model_version,
      COUNT(*) AS ${countCol},
      MAX(${rawTimeCol}) AS ${lastTimeCol}
    FROM ${rawTable}
    WHERE ${rawTimeCol} >= ? AND ${rawTimeCol} < ?
      AND model_id IS NOT NULL
    GROUP BY model_id, COALESCE(model_version, '')
  `;
}

function queryModelRollups(database, { rollupTable, rawTable, countCol, lastTimeCol, rawTimeCol, window, range }) {
  if (!window.useRollups) {
    return database.prepare(`
      SELECT model_id, model_version,
        COUNT(*) AS ${countCol},
        MAX(${rawTimeCol}) AS ${lastTimeCol}
      FROM ${rawTable}
      WHERE ${rawTimeCol} >= ? AND ${rawTimeCol} < ?
        AND model_id IS NOT NULL
      GROUP BY model_id, model_version
      ORDER BY ${lastTimeCol} DESC, model_id, model_version
      LIMIT 100
    `).all(range.from, range.to);
  }

  const params = [window.fullStartDay, window.fullEndDayExclusive];
  let sourceSql = `${rollupTable}
    WHERE day_key >= ? AND day_key < ?`;

  if (window.hasLeftBoundary || window.hasRightBoundary) {
    const boundarySelect = buildModelBoundarySelect({ rawTable, countCol, lastTimeCol, rawTimeCol });
    const parts = [`
      SELECT model_id, model_version, ${countCol}, ${lastTimeCol}
      FROM ${rollupTable}
      WHERE day_key >= ? AND day_key < ?
    `];
    if (window.hasLeftBoundary) {
      parts.push(boundarySelect);
      params.push(range.from, window.fullStartMs);
    }
    if (window.hasRightBoundary) {
      parts.push(boundarySelect);
      params.push(window.fullEndMs, range.to);
    }
    sourceSql = `(${parts.join(' UNION ALL ')})`;
  }

  return database.prepare(`
    SELECT
      model_id,
      NULLIF(model_version, '') AS model_version,
      SUM(${countCol}) AS ${countCol},
      MAX(${lastTimeCol}) AS ${lastTimeCol}
    FROM ${sourceSql}
    GROUP BY model_id, model_version
    ORDER BY ${lastTimeCol} DESC, model_id ASC, NULLIF(model_version, '') ASC
    LIMIT 100
  `).all(...params);
}

export function getOsmatOverview(database, { fromMs = 0, toMs = Date.now() } = {}) {
  const statistics = getStatistics(database, { fromMs, toMs });
  const range = { from: statistics.from_ms, to: statistics.to_ms };
  const window = splitUtcDayWindow(range.from, range.to);
  const inputModels = queryModelRollups(database, {
    rollupTable: 'input_model_daily_rollups',
    rawTable: 'input_events',
    countCol: 'event_count',
    lastTimeCol: 'last_occurred_at_ms',
    rawTimeCol: 'occurred_at_ms',
    window,
    range
  });
  const voiceModels = queryModelRollups(database, {
    rollupTable: 'voice_model_daily_rollups',
    rawTable: 'voice_sessions',
    countCol: 'session_count',
    lastTimeCol: 'last_started_at_ms',
    rawTimeCol: 'started_at_ms',
    window,
    range
  });
  const trainingDatasets = database.prepare(`
    SELECT dataset_version, as_of_ms, half_life_days, sample_count
    FROM training_datasets
    ORDER BY dataset_version DESC
    LIMIT 100
  `).all();
  return {
    protocol: 'jizhu-input.osmat.v1',
    from_ms: range.from,
    to_ms: range.to,
    statistics,
    input_models: inputModels,
    voice_models: voiceModels,
    training_datasets: trainingDatasets
  };
}

export function closeDatabase(database) {
  database.close();
}
