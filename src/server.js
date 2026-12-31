import http from 'node:http';
import { timingSafeEqual } from 'node:crypto';
import project from '../package.json' with { type: 'json' };
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { closeDatabase, createVoiceSession, generateTrainingSamples, getOsmatOverview, getStatistics, getVoiceSession, insertInputEvent, insertInputEventsBatch, insertVoiceEvent, insertVoiceSessionsBatch, listInputEvents, listTrainingSamples, listVoiceEvents, openDatabase, selectionSamples } from './db.js';
import { parseTimestamp } from './time-weight.js';
import { readFileSync } from 'node:fs';
import { configuredModel, createDream } from './dream.js';

const pages = new Map([
  ['/', ['index.html', 'text/html']],
  ['/manage.css', ['manage.css', 'text/css']],
  ['/manage.js', ['manage.js', 'text/javascript']],
  ['/moon.svg', ['moon.svg', 'image/svg+xml']]
]);

const host = process.env.JIZHU_HOST ?? '127.0.0.1';
const port = Number(process.env.JIZHU_PORT ?? 4393);
const dataDirectory = process.env.JIZHU_DATA_DIR ?? fileURLToPath(new URL('../data/', import.meta.url));

function sendJson(response, statusCode, body) {
  const payload = JSON.stringify(body);
  response.writeHead(statusCode, {
    'content-type': 'application/json; charset=utf-8',
    'content-length': Buffer.byteLength(payload)
  });
  response.end(payload);
}

function isJsonContentType(contentType) {
  if (typeof contentType !== 'string') return false;
  const essence = contentType.split(';', 1)[0].trim().toLowerCase();
  return essence === 'application/json';
}

async function readJson(request) {
  if (!isJsonContentType(request.headers['content-type'])) {
    const error = new Error('unsupported_media_type');
    error.statusCode = 415;
    throw error;
  }
  const chunks = [];
  let length = 0;
  for await (const chunk of request) {
    length += chunk.length;
    if (length > 1024 * 1024) throw new RangeError('JSON body exceeds 1 MiB');
    chunks.push(chunk);
  }
  if (chunks.length === 0) return {};
  return JSON.parse(Buffer.concat(chunks).toString('utf8'));
}

function isLoopbackHostHeader(hostHeader) {
  if (typeof hostHeader !== 'string') return false;
  const match = hostHeader.trim().match(/^(\[::1\]|127\.0\.0\.1|localhost)(?::(\d{1,5}))?$/i);
  if (!match) return false;
  if (match[2] === undefined) return true;
  if (match[2].startsWith('0')) return false;
  const parsedPort = Number(match[2]);
  return parsedPort >= 1 && parsedPort <= 65535;
}

function validateLoopbackRequest(request) {
  if (!['127.0.0.1', '::1', '::ffff:127.0.0.1'].includes(request.socket.remoteAddress)) {
    return 'loopback_only';
  }
  if (
    request.headers['x-forwarded-for'] !== undefined ||
    request.headers.forwarded !== undefined ||
    request.headers['x-real-ip'] !== undefined
  ) {
    return 'forwarded_not_allowed';
  }
  if (!isLoopbackHostHeader(request.headers.host)) {
    return 'invalid_host';
  }
  if (request.headers.origin !== undefined) {
    return 'origin_not_allowed';
  }
  if (request.headers['sec-fetch-site'] !== undefined) {
    const fetchSite = typeof request.headers['sec-fetch-site'] === 'string'
      ? request.headers['sec-fetch-site'].trim().toLowerCase()
      : '';
    if (fetchSite !== 'none' && fetchSite !== 'same-origin') {
      return 'cross_site_not_allowed';
    }
  }
  return null;
}

function errorStatus(error) {
  if (Number.isInteger(error?.statusCode)) return error.statusCode;
  if (error instanceof TypeError || error instanceof RangeError || error instanceof SyntaxError || error instanceof URIError) return 400;
  if (error.message?.startsWith('voice session not found')) return 404;
  if (error.code === 'JIZHU_CONFLICT' || error.code === 'SQLITE_CONSTRAINT_PRIMARYKEY' || error.code === 'SQLITE_CONSTRAINT_UNIQUE') return 409;
  return 500;
}

function queryLimit(url, defaultValue, maximum) {
  const value = Number(url.searchParams.get('limit') ?? defaultValue);
  if (!Number.isInteger(value) || value < 1 || value > maximum) {
    throw new RangeError(`limit must be an integer between 1 and ${maximum}`);
  }
  return value;
}

function parseQueryTimestamp(rawValue, fieldName) {
  if (rawValue === null || rawValue === undefined) return null;
  const trimmed = rawValue.trim();
  if (trimmed === '') return null;
  if (/^-?\d+$/.test(trimmed)) {
    const numeric = Number(trimmed);
    if (!Number.isSafeInteger(numeric)) {
      throw new TypeError(`${fieldName} must be an ISO timestamp or milliseconds`);
    }
    return parseTimestamp(numeric === 0 ? 0 : numeric, fieldName);
  }
  return parseTimestamp(trimmed, fieldName);
}

function queryRange(url) {
  const fromMs = parseQueryTimestamp(url.searchParams.get('from'), 'from');
  const toMs = parseQueryTimestamp(url.searchParams.get('to'), 'to');
  return {
    fromMs: fromMs ?? 0,
    toMs: toMs ?? Date.now()
  };
}

function sendCreated(response, result) {
  sendJson(response, result.created ? 201 : 200, result.event ?? result.session);
}

export function createInputServer({ database, token = '', listenHost = '127.0.0.1', summarize }) {
  const expected = token.trim() ? Buffer.from('Bearer ' + token.trim()) : null;
  if (!expected && !['127.0.0.1', '::1', 'localhost'].includes(listenHost)) {
    throw new Error('Set JIZHU_API_TOKEN before listening on a non-loopback address');
  }
  const dream = createDream(database, summarize);
  const server = http.createServer(async (request, response) => {
    try {
      const url = new URL(request.url, 'http://localhost');
      response.setHeader('cache-control', 'no-store');
      if (request.method === 'GET' && pages.has(url.pathname)) {
        const [file, type] = pages.get(url.pathname);
        response.setHeader('content-security-policy', "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
        response.setHeader('content-type', type.startsWith('text/') ? type + '; charset=utf-8' : type);
        response.end(readFileSync(new URL('./web/' + file, import.meta.url)));
        return;
      }
      if (request.method === 'GET' && url.pathname === '/health') {
        sendJson(response, 200, { ok: true, service: project.name, version: project.version });
        return;
      }

      if (!expected) {
        const rejection = validateLoopbackRequest(request);
        if (rejection) {
          sendJson(response, 403, { error: rejection });
          return;
        }
      }
      if (expected) {
        const provided = Buffer.from(request.headers.authorization ?? '');
        if (provided.length !== expected.length || !timingSafeEqual(provided, expected)) {
          response.setHeader('www-authenticate', 'Bearer');
          sendJson(response, 401, { error: 'unauthorized' });
          return;
        }
      }

      if (request.method === 'GET' && url.pathname === '/v1/input/habits') {
        sendJson(response, 200, dream.download(url.searchParams.get('device_id'), {
          platform: url.searchParams.get('platform'),
          display_name: url.searchParams.get('display_name') ?? url.searchParams.get('device_name')
        }));
        return;
      }
      if (url.pathname.startsWith('/v1/input/dream')) {
        if (!expected) {
          sendJson(response, 403, {
            code: 'auth_not_configured',
            error: '服务端尚未配置访问令牌，请在服务端完成访问令牌配置并重启机杼服务。'
          });
          return;
        }
        if (request.method === 'GET' && url.pathname === '/v1/input/dream') {
          sendJson(response, 200, dream.overview());
          return;
        }
        if (request.method === 'POST') {
          const input = await readJson(request);
          if (url.pathname === '/v1/input/dream/settings') return sendJson(response, 200, dream.configure(input));
          if (url.pathname === '/v1/input/dream/devices/rename') return sendJson(response, 200, dream.renameDevice(input));
          if (url.pathname === '/v1/input/dream/devices/remove') return sendJson(response, 200, dream.removeDevice(input));
          if (url.pathname === '/v1/input/dream/remove') return sendJson(response, 200, dream.remove(input));
          if (url.pathname === '/v1/input/dream/restore') return sendJson(response, 200, dream.restore(input));
          if (url.pathname === '/v1/input/dream/run') return sendJson(response, 202, dream.start());
        }
      }

      if (request.method === 'GET' && url.pathname === '/v1/osmat/manifest') {
        sendJson(response, 200, {
          protocol: 'jizhu-input.osmat.v1',
          service: project.name,
          version: project.version,
          access: 'user_authorized_bearer',
          raw_data: {
            immutable: true,
            occurred_at: 'preserved_on_events',
            received_at: 'preserved_on_server'
          },
          capabilities: {
            input_events: ['read', 'append'],
            voice_sessions: ['read', 'append'],
            statistics: ['read'],
            selection_samples: ['read'],
            training_samples: ['read', 'generate']
          },
          endpoints: {
            overview: 'GET /v1/osmat/overview',
            input_events: 'GET /v1/input/events',
            voice_sessions: 'GET /v1/input/voice-sessions/{session_id}',
            statistics: 'GET /v1/input/statistics',
            selection_samples: 'GET /v1/input/training/selections',
            training_samples: 'GET|POST /v1/input/training/samples'
          }
        });
        return;
      }

      if (request.method === 'GET' && url.pathname === '/v1/osmat/overview') {
        sendJson(response, 200, getOsmatOverview(database, queryRange(url)));
        return;
      }

      if (request.method === 'POST' && url.pathname === '/v1/input/events/batch') {
        const input = await readJson(request);
        const result = insertInputEventsBatch(database, input?.events, {
          onDeviceContact: (deviceId, metadata) => dream.contact(deviceId, metadata)
        });
        sendJson(response, result.created ? 201 : 200, {
          event_ids: result.event_ids,
          events: result.events,
          created: result.created_count,
          deduplicated: result.deduplicated_count
        });
        return;
      }

      if (request.method === 'POST' && url.pathname === '/v1/input/events') {
        const input = await readJson(request);
        let result;
        database.exec('BEGIN IMMEDIATE');
        try {
          result = insertInputEvent(database, input);
          if (result.device_id.trim() && result.device_id.length <= 256) {
            dream.contact(result.device_id, {
              platform: input?.platform,
              display_name: input?.display_name ?? input?.device_name
            });
          }
          database.exec('COMMIT');
        } catch (error) {
          database.exec('ROLLBACK');
          throw error;
        }
        sendCreated(response, result);
        return;
      }

      if (request.method === 'POST' && url.pathname === '/v1/input/voice-sessions/batch') {
        const input = await readJson(request);
        const result = insertVoiceSessionsBatch(database, input?.sessions, {
          onDeviceContact: (deviceId, metadata) => dream.contact(deviceId, metadata)
        });
        sendJson(response, result.created ? 201 : 200, {
          session_ids: result.session_ids,
          sessions: result.sessions,
          results: result.results
        });
        return;
      }

      if (request.method === 'POST' && url.pathname === '/v1/input/voice-sessions') {
        const input = await readJson(request);
        const hasDeviceMetadata = input?.platform !== undefined || input?.display_name !== undefined || input?.device_name !== undefined;
        let result;
        if (hasDeviceMetadata) {
          database.exec('BEGIN IMMEDIATE');
          try {
            result = createVoiceSession(database, input);
            if (result.device_id.trim() && result.device_id.length <= 256) {
              dream.contact(result.device_id, {
                platform: input?.platform,
                display_name: input?.display_name ?? input?.device_name
              });
            }
            database.exec('COMMIT');
          } catch (error) {
            database.exec('ROLLBACK');
            throw error;
          }
        } else {
          result = createVoiceSession(database, input);
        }
        sendJson(response, result.created ? 201 : 200, result.session);
        return;
      }

      const voiceEventsMatch = url.pathname.match(/^\/v1\/input\/voice-sessions\/([^/]+)\/events$/);
      if (request.method === 'POST' && voiceEventsMatch) {
        sendCreated(response, insertVoiceEvent(database, decodeURIComponent(voiceEventsMatch[1]), await readJson(request)));
        return;
      }

      const voiceSessionMatch = url.pathname.match(/^\/v1\/input\/voice-sessions\/([^/]+)$/);
      if (request.method === 'GET' && voiceSessionMatch) {
        const sessionId = decodeURIComponent(voiceSessionMatch[1]);
        const session = getVoiceSession(database, sessionId);
        if (!session) {
          sendJson(response, 404, { error: 'voice_session_not_found', session_id: sessionId });
          return;
        }
        sendJson(response, 200, session);
        return;
      }

      if (request.method === 'GET' && voiceEventsMatch) {
        const sessionId = decodeURIComponent(voiceEventsMatch[1]);
        if (!getVoiceSession(database, sessionId)) {
          sendJson(response, 404, { error: 'voice_session_not_found', session_id: sessionId });
          return;
        }
        sendJson(response, 200, {
          session_id: sessionId,
          events: listVoiceEvents(database, sessionId, { ...queryRange(url), limit: queryLimit(url, 200, 500) })
        });
        return;
      }

      if (request.method === 'POST' && url.pathname === '/v1/input/training/samples') {
        sendJson(response, 201, generateTrainingSamples(database, await readJson(request)));
        return;
      }

      if (request.method === 'GET' && url.pathname === '/v1/input/events') {
        sendJson(response, 200, {
          events: listInputEvents(database, {
            ...queryRange(url),
            eventType: url.searchParams.get('event_type'),
            deviceId: url.searchParams.get('device_id'),
            limit: queryLimit(url, 50, 500)
          })
        });
        return;
      }

      if (request.method === 'GET' && url.pathname === '/v1/input/training/selections') {
        sendJson(response, 200, selectionSamples(database, { ...queryRange(url), limit: queryLimit(url, 200, 1000) }));
        return;
      }

      if (request.method === 'GET' && url.pathname === '/v1/input/training/samples') {
        sendJson(response, 200, {
          samples: listTrainingSamples(database, {
            datasetVersion: url.searchParams.get('dataset_version'),
            limit: queryLimit(url, 200, 1000)
          })
        });
        return;
      }

      if (request.method === 'GET' && url.pathname === '/v1/input/statistics') {
        sendJson(response, 200, getStatistics(database, queryRange(url)));
        return;
      }

      sendJson(response, 404, { error: 'route_not_found' });
    } catch (error) {
      const status = errorStatus(error);
      const body = { error: error.message ?? 'internal_error' };
      if (status === 409 && error?.conflictId) body.conflict_id = error.conflictId;
      sendJson(response, status, body);
    }
  });
  if (expected && summarize) {
    const tick = () => dream.schedule().catch(error => console.error('梦游', error.message));
    server.once('listening', () => {
      tick();
      const timer = setInterval(tick, 60_000);
      server.once('close', () => clearInterval(timer));
    });
  }
  return server;
}

const entryUrl = process.argv[1] ? pathToFileURL(path.resolve(process.argv[1])).href : null;

if (import.meta.url === entryUrl) {
  const database = openDatabase(dataDirectory);
  const server = createInputServer({
    database, token: process.env.JIZHU_API_TOKEN, listenHost: host, summarize: configuredModel(process.env)
  });
  server.listen(port, host, () => {
    console.log(`jizhu-input listening on http://${host}:${port}`);
  });
  const shutdown = () => {
    server.close(() => {
      closeDatabase(database);
      process.exit(0);
    });
  };
  process.once('SIGINT', shutdown);
  process.once('SIGTERM', shutdown);
}
