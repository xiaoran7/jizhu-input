import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const MANAGE_JS = fs.readFileSync(path.join(__dirname, '..', 'src', 'web', 'manage.js'), 'utf8');

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

async function flushMicrotasks(turns = 8) {
  for (let i = 0; i < turns; i++) {
    await Promise.resolve();
  }
}

function createElement(tag, id = '', docRef = null) {
  const attributes = new Map();
  const children = [];
  const element = {
    tagName: tag.toUpperCase(),
    id,
    type: '',
    className: '',
    title: '',
    value: '',
    textContent: '',
    innerHTML: '',
    hidden: false,
    disabled: false,
    checked: false,
    colSpan: 1,
    dataset: {},
    isConnected: true,
    parentNode: null,
    children,
    onclick: null,
    onchange: null,
    oninput: null,
    onsubmit: null,
    focused: false,
    setAttribute(name, value) {
      attributes.set(name, String(value));
    },
    getAttribute(name) {
      return attributes.has(name) ? attributes.get(name) : null;
    },
    removeAttribute(name) {
      attributes.delete(name);
    },
    append(...nodes) {
      for (const node of nodes) {
        if (node && typeof node === 'object') {
          node.parentNode = element;
          node.isConnected = element.isConnected;
        }
        children.push(node);
      }
    },
    replaceChildren(...nodes) {
      const disconnect = node => {
        if (!node || typeof node !== 'object') return;
        node.isConnected = false;
        if (docRef && docRef.activeElement === node) docRef.activeElement = docRef.body;
        if (Array.isArray(node.children)) {
          for (const child of node.children) disconnect(child);
        }
      };
      for (const child of children) {
        if (child && typeof child === 'object') child.parentNode = null;
        disconnect(child);
      }
      children.length = 0;
      element.textContent = '';
      element.append(...nodes);
    },
    insertRow() {
      const row = createElement('tr', '', docRef);
      row.cells = [];
      row.insertCell = () => {
        const cell = createElement('td', '', docRef);
        row.cells.push(cell);
        row.append(cell);
        return cell;
      };
      element.append(row);
      return row;
    },
    closest(selector) {
      let current = element;
      while (current) {
        if (selector === '[hidden]' && current.hidden) return current;
        if (selector.startsWith('#') && current.id === selector.slice(1)) return current;
        current = current.parentNode;
      }
      return null;
    },
    querySelectorAll(selector) {
      const matches = [];
      const visit = node => {
        if (!node || !Array.isArray(node.children)) return;
        for (const child of node.children) {
          if (!child || typeof child !== 'object') continue;
          if (selector === 'input[role="switch"]' && child.tagName === 'INPUT' && child.getAttribute('role') === 'switch') {
            matches.push(child);
          } else if (selector === 'button[data-habit-index]' && child.tagName === 'BUTTON' && child.dataset.habitIndex !== undefined) {
            matches.push(child);
          } else if (selector === 'button[data-removed-index]' && child.tagName === 'BUTTON' && child.dataset.removedIndex !== undefined) {
            matches.push(child);
          } else if (selector === '[data-device-id]' && child.dataset.deviceId !== undefined) {
            matches.push(child);
          }
          visit(child);
        }
      };
      visit(element);
      return matches;
    },
    reset() {
      if (element.id === 'login' && element._tokenInput) {
        element._tokenInput.value = '';
      }
    },
    focus() {
      element.focused = true;
      if (docRef) docRef.activeElement = element;
    }
  };
  return element;
}

function createManageHarness({ initialStorage = {}, fetchImpl }) {
  const storageMap = new Map(Object.entries(initialStorage));
  const sessionStorage = {
    getItem(key) {
      return storageMap.has(key) ? storageMap.get(key) : null;
    },
    setItem(key, value) {
      storageMap.set(key, String(value));
    },
    removeItem(key) {
      storageMap.delete(key);
    }
  };

  const document = {
    body: null,
    documentElement: null,
    activeElement: null,
    querySelector(selector) {
      const el = elements.get(selector);
      if (!el) throw new Error('Unknown selector: ' + selector);
      return el;
    },
    createElement(tag) {
      return createElement(tag, '', document);
    }
  };

  document.body = createElement('body', '', document);
  document.documentElement = createElement('html', '', document);

  const elements = new Map([
    ['#login', createElement('form', 'login', document)],
    ['#token', createElement('input', 'token', document)],
    ['#connect', createElement('button', 'connect', document)],
    ['nav', createElement('nav', '', document)],
    ['#refresh', createElement('button', 'refresh', document)],
    ['#logout', createElement('button', 'logout', document)],
    ['#actions', createElement('div', 'actions', document)],
    ['#auto', createElement('input', 'auto', document)],
    ['#run', createElement('button', 'run', document)],
    ['#message', createElement('p', 'message', document)],
    ['#status', createElement('p', 'status', document)],
    ['#undo-live', createElement('p', 'undo-live', document)],
    ['#dashboard', createElement('div', 'dashboard', document)],
    ['#error-banner', createElement('section', 'error-banner', document)],
    ['#error-banner-text', createElement('p', 'error-banner-text', document)],
    ['#error-banner-time', createElement('time', 'error-banner-time', document)],
    ['#retry-run', createElement('button', 'retry-run', document)],
    ['#summary', createElement('span', 'summary', document)],
    ['#date', createElement('time', 'date', document)],
    ['#attempt-date', createElement('time', 'attempt-date', document)],
    ['#habits-heading', createElement('h2', 'habits-heading', document)],
    ['#devices-heading', createElement('h2', 'devices-heading', document)],
    ['#undo-banner', createElement('div', 'undo-banner', document)],
    ['#undo-text', createElement('span', 'undo-text', document)],
    ['#undo-btn', createElement('button', 'undo-btn', document)],
    ['#habits', createElement('tbody', 'habits', document)],
    ['#removed-section', createElement('section', 'removed-section', document)],
    ['#removed-toggle', createElement('button', 'removed-toggle', document)],
    ['#removed-arrow', createElement('span', 'removed-arrow', document)],
    ['#removed-heading-text', createElement('span', 'removed-heading-text', document)],
    ['#removed-panel', createElement('div', 'removed-panel', document)],
    ['#removed-habits', createElement('tbody', 'removed-habits', document)],
    ['#devices', createElement('tbody', 'devices', document)]
  ]);

  elements.get('#login')._tokenInput = elements.get('#token');
  elements.get('#token').parentNode = elements.get('#login');
  elements.get('#connect').parentNode = elements.get('#login');
  elements.get('#refresh').parentNode = elements.get('nav');
  elements.get('#logout').parentNode = elements.get('nav');
  elements.get('#auto').parentNode = elements.get('#actions');
  elements.get('#run').parentNode = elements.get('#actions');
  elements.get('#error-banner').parentNode = elements.get('#dashboard');
  elements.get('#error-banner-text').parentNode = elements.get('#error-banner');
  elements.get('#error-banner-time').parentNode = elements.get('#error-banner');
  elements.get('#retry-run').parentNode = elements.get('#error-banner');
  elements.get('#summary').parentNode = elements.get('#dashboard');
  elements.get('#date').parentNode = elements.get('#dashboard');
  elements.get('#attempt-date').parentNode = elements.get('#dashboard');
  elements.get('#habits-heading').parentNode = elements.get('#dashboard');
  elements.get('#devices-heading').parentNode = elements.get('#dashboard');
  elements.get('#undo-banner').parentNode = elements.get('#dashboard');
  elements.get('#undo-text').parentNode = elements.get('#undo-banner');
  elements.get('#undo-btn').parentNode = elements.get('#undo-banner');
  elements.get('#habits').parentNode = elements.get('#dashboard');
  elements.get('#removed-section').parentNode = elements.get('#dashboard');
  elements.get('#removed-toggle').parentNode = elements.get('#removed-section');
  elements.get('#removed-arrow').parentNode = elements.get('#removed-toggle');
  elements.get('#removed-heading-text').parentNode = elements.get('#removed-toggle');
  elements.get('#removed-panel').parentNode = elements.get('#removed-section');
  elements.get('#removed-habits').parentNode = elements.get('#removed-panel');
  elements.get('#devices').parentNode = elements.get('#dashboard');

  elements.get('nav').hidden = true;
  elements.get('#actions').hidden = true;
  elements.get('#dashboard').hidden = true;
  elements.get('#error-banner').hidden = true;
  elements.get('#attempt-date').hidden = true;
  elements.get('#undo-banner').hidden = true;
  elements.get('#removed-section').hidden = true;
  elements.get('#removed-panel').hidden = true;
  document.activeElement = elements.get('#token');

  const timers = new Set();
  const context = {
    document,
    window: { sessionStorage },
    fetch: fetchImpl,
    AbortController,
    setInterval(fn, ms) {
      const id = { fn, ms };
      timers.add(id);
      return id;
    },
    clearInterval(id) {
      timers.delete(id);
    },
    Date,
    Promise,
    JSON,
    Math,
    Boolean,
    Number,
    String,
    Error,
    console
  };

  vm.runInNewContext(MANAGE_JS, context, { filename: 'src/web/manage.js' });

  return {
    document,
    elements,
    storageMap,
    timers,
    submitLogin(tokenValue) {
      elements.get('#token').value = tokenValue;
      elements.get('#login').onsubmit({ preventDefault() {} });
    },
    clickLogout() {
      elements.get('#logout').onclick();
    },
    clickRefresh() {
      elements.get('#refresh').onclick();
    }
  };
}

function jsonResponse(payload, { status = 200, ok = status >= 200 && status < 300, jsonPromise } = {}) {
  return {
    status,
    ok,
    headers: {
      get(name) {
        return name.toLowerCase() === 'content-type' ? 'application/json; charset=utf-8' : null;
      }
    },
    json() {
      return jsonPromise || Promise.resolve(payload);
    }
  };
}

function makeSnapshot(label, overrides = {}) {
  return {
    configured: true,
    automatic: false,
    running: false,
    error: '',
    summary: `Summary ${label}`,
    generated_ms: 1_766_230_215_860,
    habits: [{ spelling: `sp_${label}`, text: `词_${label}`, kind: 'zh', count: 5 }],
    devices: [{ device_id: `windows-${label}`, last_seen_ms: 1_766_230_215_860, enabled: true }],
    ...overrides
  };
}

test('delayed response.json() resolving after logout does not re-render logged-out session', async () => {
  const delayedBody = deferred();
  const signals = [];
  let callIndex = 0;

  const harness = createManageHarness({
    fetchImpl(_url, init) {
      signals.push(init.signal);
      callIndex++;
      if (callIndex === 1) {
        return Promise.resolve(jsonResponse(makeSnapshot('A')));
      }
      return Promise.resolve(jsonResponse(null, { jsonPromise: delayedBody.promise }));
    }
  });

  harness.submitLogin('token-a');
  await flushMicrotasks();

  assert.equal(harness.elements.get('#login').hidden, true);
  assert.equal(harness.elements.get('#summary').textContent, 'Summary A');

  harness.clickRefresh();
  await flushMicrotasks();

  // Headers arrived, body still pending; user clicks logout.
  harness.clickLogout();
  assert.equal(harness.elements.get('#login').hidden, false);
  assert.equal(harness.elements.get('#dashboard').hidden, true);
  assert.equal(harness.elements.get('#summary').textContent, '');
  assert.equal(harness.elements.get('#habits').children.length, 0);
  assert.equal(harness.elements.get('#devices').children.length, 0);
  assert.equal(harness.storageMap.has('jizhu.dream.token'), false);
  assert.equal(signals[1].aborted, true);
  assert.equal(harness.document.activeElement, harness.elements.get('#token'));

  // Release delayed old JSON body after logout.
  delayedBody.resolve(makeSnapshot('A'));
  await flushMicrotasks();

  assert.equal(harness.elements.get('#login').hidden, false);
  assert.equal(harness.elements.get('#dashboard').hidden, true);
  assert.equal(harness.elements.get('#summary').textContent, '');
  assert.equal(harness.elements.get('#habits').children.length, 0);
  assert.equal(harness.elements.get('#devices').children.length, 0);
  assert.equal(harness.storageMap.has('jizhu.dream.token'), false);
  assert.equal(harness.elements.get('#message').textContent, '');
  assert.equal(harness.document.activeElement, harness.elements.get('#token'));
});

test('delayed response.json() from previous session does not overwrite newly connected session', async () => {
  const staleBody = deferred();
  let callIndex = 0;

  const harness = createManageHarness({
    fetchImpl(_url, init) {
      callIndex++;
      if (callIndex === 1) {
        assert.equal(init.headers.authorization, 'Bearer token-a');
        return Promise.resolve(jsonResponse(makeSnapshot('A')));
      }
      if (callIndex === 2) {
        assert.equal(init.headers.authorization, 'Bearer token-a');
        return Promise.resolve(jsonResponse(null, { jsonPromise: staleBody.promise }));
      }
      assert.equal(init.headers.authorization, 'Bearer token-b');
      return Promise.resolve(jsonResponse(makeSnapshot('B')));
    }
  });

  harness.submitLogin('token-a');
  await flushMicrotasks();
  assert.equal(harness.elements.get('#summary').textContent, 'Summary A');

  // Start refresh in session A whose body is delayed.
  harness.clickRefresh();
  await flushMicrotasks();

  // Logout and connect to session B before session A's body resolves.
  harness.clickLogout();
  harness.submitLogin('token-b');
  await flushMicrotasks();

  assert.equal(harness.elements.get('#login').hidden, true);
  assert.equal(harness.elements.get('#summary').textContent, 'Summary B');
  assert.equal(harness.storageMap.get('jizhu.dream.token'), 'token-b');

  // Now session A's delayed body resolves; session B must remain intact.
  staleBody.resolve(makeSnapshot('A'));
  await flushMicrotasks();

  assert.equal(harness.elements.get('#login').hidden, true);
  assert.equal(harness.elements.get('#summary').textContent, 'Summary B');
  assert.equal(harness.elements.get('#habits').children[0].cells[1].children[0], '词_B');
  assert.equal(harness.storageMap.get('jizhu.dream.token'), 'token-b');
});

test('delayed remove and error JSON bodies resolving after logout do not mutate pendingUndo or message', async () => {
  const removeBody = deferred();
  const errorBody = deferred();
  let callIndex = 0;

  const harness = createManageHarness({
    fetchImpl() {
      callIndex++;
      if (callIndex === 1) return Promise.resolve(jsonResponse(makeSnapshot('A')));
      if (callIndex === 2) return Promise.resolve(jsonResponse(null, { jsonPromise: removeBody.promise }));
      return Promise.resolve(jsonResponse(null, { status: 500, ok: false, jsonPromise: errorBody.promise }));
    }
  });

  harness.submitLogin('token-a');
  await flushMicrotasks();

  const removeButton = harness.elements.get('#habits').children[0].cells[3].children[0];
  removeButton.onclick();
  harness.clickRefresh();
  await flushMicrotasks();

  harness.clickLogout();

  removeBody.resolve(makeSnapshot('A', { habits: [] }));
  errorBody.resolve({ error: '旧会话错误' });
  await flushMicrotasks();

  assert.equal(harness.elements.get('#login').hidden, false);
  assert.equal(harness.elements.get('#status').hidden, false);
  assert.equal(harness.elements.get('#status').textContent, '');
  assert.equal(harness.elements.get('#undo-banner').hidden, true);
  assert.equal(harness.elements.get('#undo-live').textContent, '');
  assert.equal(harness.storageMap.has('jizhu.dream.undo'), false);
  assert.equal(harness.elements.get('#message').textContent, '');
});

test('401 on connect and logout during in-flight refresh reset persistent control disabled and aria-busy states', async () => {
  const pendingRefresh = deferred();
  let callIndex = 0;

  const harness = createManageHarness({
    fetchImpl() {
      callIndex++;
      if (callIndex === 1) {
        return Promise.resolve(jsonResponse({ error: 'unauthorized' }, { status: 401, ok: false }));
      }
      if (callIndex === 2) {
        return Promise.resolve(jsonResponse(makeSnapshot('B')));
      }
      return pendingRefresh.promise;
    }
  });

  // 1. Login fails with 401 -> #connect must be re-enabled and aria-busy cleared, #token has error ARIA & focus.
  harness.submitLogin('bad-token');
  await flushMicrotasks();

  const connectBtn = harness.elements.get('#connect');
  const tokenEl = harness.elements.get('#token');
  assert.equal(harness.elements.get('#login').hidden, false);
  assert.equal(harness.elements.get('#message').textContent, '令牌无效，请重新输入。');
  assert.equal(connectBtn.disabled, false);
  assert.equal(connectBtn.getAttribute('aria-busy'), null);
  assert.equal(tokenEl.getAttribute('aria-invalid'), 'true');
  assert.equal(tokenEl.getAttribute('aria-describedby'), 'message');
  assert.equal(harness.document.activeElement, tokenEl);

  // Typing into #token clears error ARIA attributes.
  tokenEl.oninput();
  assert.equal(tokenEl.getAttribute('aria-invalid'), null);
  assert.equal(tokenEl.getAttribute('aria-describedby'), null);

  // 2. Connect succeeds -> focus moves to #refresh; start refresh, then logout while refresh is in flight -> #refresh must be reset.
  harness.submitLogin('good-token');
  await flushMicrotasks();
  assert.equal(harness.document.activeElement, harness.elements.get('#refresh'));

  harness.clickRefresh();
  const refreshBtn = harness.elements.get('#refresh');
  assert.equal(refreshBtn.disabled, true);
  assert.equal(refreshBtn.getAttribute('aria-busy'), 'true');

  harness.clickLogout();
  assert.equal(refreshBtn.disabled, false);
  assert.equal(refreshBtn.getAttribute('aria-busy'), null);
  assert.equal(harness.document.activeElement, tokenEl);

  pendingRefresh.resolve(jsonResponse(makeSnapshot('B')));
  await flushMicrotasks();
  assert.equal(harness.elements.get('#login').hidden, false);
});

test('out-of-order refresh GET (version 1) resolving after remove (version 2) does not revert snapshot or clear pendingUndo', async () => {
  const staleRefresh = deferred();
  const requests = [];
  const word = { spelling: 'ceshi', text: '测试', kind: 'pinyin', count: 6 };

  const harness = createManageHarness({
    fetchImpl(url, init) {
      requests.push({ url, method: init.method, signal: init.signal, body: init.body });
      if (requests.length === 1) {
        return Promise.resolve(jsonResponse(makeSnapshot('v1', { version: 1, habits: [word] })));
      }
      if (requests.length === 2) {
        // Stale refresh GET that will resolve after /remove succeeds.
        return staleRefresh.promise;
      }
      if (url === '/v1/input/dream/remove') {
        return Promise.resolve(jsonResponse(makeSnapshot('v2', { version: 2, habits: [] })));
      }
      if (url === '/v1/input/dream/restore') {
        return Promise.resolve(jsonResponse(makeSnapshot('v3', { version: 3, habits: [word] })));
      }
      throw new Error('Unexpected fetch: ' + url);
    }
  });

  harness.submitLogin('token-a');
  await flushMicrotasks();
  assert.equal(harness.elements.get('#habits').children[0].cells[1].children[0], '测试');

  // Start a manual refresh GET (version 1) and keep it pending.
  harness.clickRefresh();
  const refreshBtn = harness.elements.get('#refresh');
  assert.equal(refreshBtn.disabled, true);

  // Before the refresh finishes, remove the habit (returns version 2, habits: []).
  const removeButton = harness.elements.get('#habits').children[0].cells[3].children[0];
  removeButton.onclick();
  await flushMicrotasks();

  assert.equal(requests[1].signal.aborted, true);
  assert.equal(harness.elements.get('#habits').children[0].cells[0].textContent, '总结后，强化词会在设备下次同步时生效。');
  assert.equal(harness.elements.get('#status').hidden, false);
  assert.equal(harness.elements.get('#undo-banner').hidden, false);
  assert.match(harness.elements.get('#undo-text').textContent, /测试/);
  assert.equal(harness.elements.get('#undo-live').textContent, '已移除「测试」（ceshi）');
  assert.deepEqual(JSON.parse(harness.storageMap.get('jizhu.dream.undo')), word);

  // Release the older GET snapshot (version 1, still containing the removed word).
  staleRefresh.resolve(jsonResponse(makeSnapshot('v1', { version: 1, habits: [word] })));
  await flushMicrotasks();

  // Snapshot must remain at version 2 and undo banner / sessionStorage must stay intact.
  assert.equal(harness.elements.get('#habits').children[0].cells[0].textContent, '总结后，强化词会在设备下次同步时生效。');
  assert.equal(harness.elements.get('#undo-banner').hidden, false);
  assert.equal(harness.elements.get('#undo-live').textContent, '已移除「测试」（ceshi）');
  assert.deepEqual(JSON.parse(harness.storageMap.get('jizhu.dream.undo')), word);
  assert.equal(refreshBtn.disabled, false);
  assert.equal(refreshBtn.getAttribute('aria-busy'), null);

  // Undo button must still be able to restore the removed word.
  harness.elements.get('#undo-btn').onclick();
  await flushMicrotasks();
  assert.equal(requests[3].url, '/v1/input/dream/restore');
  assert.equal(harness.elements.get('#habits').children[0].cells[1].children[0], '测试');
  assert.equal(harness.elements.get('#undo-banner').hidden, true);
  assert.equal(harness.elements.get('#undo-live').textContent, '');
  assert.equal(harness.storageMap.has('jizhu.dream.undo'), false);
});

test('out-of-order poll GET resolving after remove and stale-version GET are ignored, while newer-version restore clears undo', async () => {
  const stalePollBody = deferred();
  const word = { spelling: 'jizhu', text: '机杼', kind: 'pinyin', count: 4 };
  let callIndex = 0;

  const harness = createManageHarness({
    fetchImpl(url) {
      callIndex++;
      if (callIndex === 1) {
        return Promise.resolve(jsonResponse(makeSnapshot('run', { version: 1, running: true, habits: [word] })));
      }
      if (callIndex === 2) {
        // Poll GET whose response body is delayed until after /remove completes.
        return Promise.resolve(jsonResponse(null, { jsonPromise: stalePollBody.promise }));
      }
      if (callIndex === 3) {
        // Manual refresh finishes with running: false so remove button is enabled.
        return Promise.resolve(jsonResponse(makeSnapshot('ready', { version: 1, running: false, habits: [word] })));
      }
      if (url === '/v1/input/dream/remove') {
        return Promise.resolve(jsonResponse(makeSnapshot('removed', { version: 2, running: false, habits: [] })));
      }
      if (callIndex === 5) {
        // Even a subsequent GET returning a stale lower version (e.g. proxy cache) must be rejected.
        return Promise.resolve(jsonResponse(makeSnapshot('cached', { version: 1, running: false, habits: [word] })));
      }
      if (callIndex === 6) {
        // A genuinely newer version (version 3) containing the word clears pendingUndo.
        return Promise.resolve(jsonResponse(makeSnapshot('restored', { version: 3, running: false, habits: [word] })));
      }
      throw new Error('Unexpected fetch call #' + callIndex + ': ' + url);
    }
  });

  harness.submitLogin('token-a');
  await flushMicrotasks();
  assert.equal(harness.timers.size, 1);

  // Trigger poll timer -> starts GET #2 with delayed JSON body.
  const [pollTimer] = [...harness.timers];
  pollTimer.fn();
  await flushMicrotasks();

  // Manual refresh returns running: false -> remove button becomes enabled.
  harness.clickRefresh();
  await flushMicrotasks();

  const removeButton = harness.elements.get('#habits').children[0].cells[3].children[0];
  assert.equal(removeButton.disabled, false);
  removeButton.onclick();
  await flushMicrotasks();

  assert.equal(harness.elements.get('#undo-banner').hidden, false);
  assert.equal(harness.elements.get('#undo-live').textContent, '已移除「机杼」（jizhu）');
  assert.deepEqual(JSON.parse(harness.storageMap.get('jizhu.dream.undo')), word);

  // Release delayed poll body (version 1, still containing the removed word).
  stalePollBody.resolve(makeSnapshot('stale-poll', { version: 1, running: false, habits: [word] }));
  await flushMicrotasks();

  assert.equal(harness.elements.get('#habits').children[0].cells[0].textContent, '总结后，强化词会在设备下次同步时生效。');
  assert.equal(harness.elements.get('#undo-banner').hidden, false);
  assert.equal(harness.elements.get('#undo-live').textContent, '已移除「机杼」（jizhu）');
  assert.deepEqual(JSON.parse(harness.storageMap.get('jizhu.dream.undo')), word);

  // Subsequent GET returning stale version 1 is also rejected.
  harness.clickRefresh();
  await flushMicrotasks();
  assert.equal(harness.elements.get('#habits').children[0].cells[0].textContent, '总结后，强化词会在设备下次同步时生效。');
  assert.equal(harness.elements.get('#undo-banner').hidden, false);
  assert.equal(harness.elements.get('#undo-live').textContent, '已移除「机杼」（jizhu）');
  assert.deepEqual(JSON.parse(harness.storageMap.get('jizhu.dream.undo')), word);

  // Subsequent GET returning newer version 3 with the restored word legitimately clears undo.
  harness.clickRefresh();
  await flushMicrotasks();
  assert.equal(harness.elements.get('#habits').children[0].cells[1].children[0], '机杼');
  assert.equal(harness.elements.get('#undo-banner').hidden, true);
  assert.equal(harness.elements.get('#undo-live').textContent, '');
  assert.equal(harness.storageMap.has('jizhu.dream.undo'), false);
});

test('keyboard focus is restored across device switch rebuild, habit removals, undo restore, #run disabled, and background poll', async () => {
  const habits = [
    { spelling: 'yi', text: '一', kind: 'pinyin', count: 5 },
    { spelling: 'er', text: '二', kind: 'pinyin', count: 4 }
  ];
  const devices = [
    { device_id: 'windows-111111', last_seen_ms: 1_766_230_215_860, enabled: true },
    { device_id: 'android-222222', last_seen_ms: 1_766_230_215_860, enabled: false }
  ];
  let version = 1;
  let running = false;

  const harness = createManageHarness({
    fetchImpl(url, init) {
      if (url === '/v1/input/dream/settings') {
        const body = JSON.parse(init.body);
        if (body.device_id) {
          const d = devices.find(item => item.device_id === body.device_id);
          if (d) d.enabled = body.enabled;
        }
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('settings', { version, running, habits: [...habits], devices: devices.map(d => ({ ...d })) })));
      }
      if (url === '/v1/input/dream/remove') {
        const body = JSON.parse(init.body);
        const idx = habits.findIndex(h => h.spelling === body.spelling && h.text === body.text);
        if (idx >= 0) habits.splice(idx, 1);
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('remove', { version, running, habits: [...habits], devices: devices.map(d => ({ ...d })) })));
      }
      if (url === '/v1/input/dream/restore') {
        const body = JSON.parse(init.body);
        habits.push(body);
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('restore', { version, running, habits: [...habits], devices: devices.map(d => ({ ...d })) })));
      }
      if (url === '/v1/input/dream/run') {
        running = true;
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('run', { version, running, habits: [...habits], devices: devices.map(d => ({ ...d })) }), { status: 202 }));
      }
      return Promise.resolve(jsonResponse(makeSnapshot('get', { version, running, habits: [...habits], devices: devices.map(d => ({ ...d })) })));
    }
  });

  // 1. Valid login moves focus to #refresh.
  harness.submitLogin('good-token');
  await flushMicrotasks();
  assert.equal(harness.document.activeElement, harness.elements.get('#refresh'));

  // 2. Device switch toggle restores focus to the rebuilt switch with same data-device-id.
  const secondDeviceSwitch = harness.elements.get('#devices').querySelectorAll('input[role="switch"]')[1];
  secondDeviceSwitch.focus();
  secondDeviceSwitch.checked = true;
  secondDeviceSwitch.onchange();
  await flushMicrotasks();
  const rebuiltSwitch = harness.elements.get('#devices').querySelectorAll('input[role="switch"]')[1];
  assert.notEqual(rebuiltSwitch, secondDeviceSwitch);
  assert.equal(harness.document.activeElement, rebuiltSwitch);
  assert.equal(rebuiltSwitch.dataset.deviceId, 'android-222222');

  // 3. Removing first habit moves focus to the next row (now index 0), then removing last moves focus to #habits-heading.
  const firstRemove = harness.elements.get('#habits').querySelectorAll('button[data-habit-index]')[0];
  firstRemove.focus();
  firstRemove.onclick();
  await flushMicrotasks();
  const remainingRemove = harness.elements.get('#habits').querySelectorAll('button[data-habit-index]')[0];
  assert.equal(harness.document.activeElement, remainingRemove);
  assert.equal(remainingRemove.getAttribute('aria-label'), '移除 二');

  remainingRemove.onclick();
  await flushMicrotasks();
  assert.equal(harness.document.activeElement, harness.elements.get('#habits-heading'));

  // 4. Clicking #undo-btn hides #undo-banner and restores focus to the restored habit remove button.
  const undoBtn = harness.elements.get('#undo-btn');
  undoBtn.focus();
  undoBtn.onclick();
  await flushMicrotasks();
  assert.equal(harness.elements.get('#undo-banner').hidden, true);
  assert.equal(harness.document.activeElement, harness.elements.get('#habits').querySelectorAll('button[data-habit-index]')[0]);

  // 5. Clicking #run disables #run (202 running: true) and falls back focus to #auto.
  const runBtn = harness.elements.get('#run');
  runBtn.focus();
  runBtn.onclick();
  await flushMicrotasks();
  assert.equal(runBtn.disabled, true);
  assert.equal(harness.document.activeElement, harness.elements.get('#auto'));

  // 6. Background poll while focused on a device switch preserves focus on the rebuilt switch.
  const deviceSwitchBeforePoll = harness.elements.get('#devices').querySelectorAll('input[role="switch"]')[0];
  deviceSwitchBeforePoll.focus();
  const [pollTimer] = [...harness.timers];
  pollTimer.fn();
  await flushMicrotasks();
  const deviceSwitchAfterPoll = harness.elements.get('#devices').querySelectorAll('input[role="switch"]')[0];
  assert.notEqual(deviceSwitchAfterPoll, deviceSwitchBeforePoll);
  assert.equal(harness.document.activeElement, deviceSwitchAfterPoll);
  assert.equal(deviceSwitchAfterPoll.dataset.deviceId, 'windows-111111');
});

test('status and undo live regions stay mounted, skip redundant poll writes, and clear on restore and logout', async () => {
  const word = { spelling: 'mengyou', text: '梦游', kind: 'pinyin', count: 3 };
  let habits = [word];
  let running = false;
  let version = 1;

  const harness = createManageHarness({
    fetchImpl(url) {
      if (url === '/v1/input/dream/remove') {
        habits = [];
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('remove', { version, running, habits: [...habits] })));
      }
      if (url === '/v1/input/dream/run') {
        running = true;
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('run', { version, running, habits: [...habits] }), { status: 202 }));
      }
      if (url === '/v1/input/dream/restore') {
        habits = [word];
        running = false;
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('restore', { version, running, habits: [...habits] })));
      }
      return Promise.resolve(jsonResponse(makeSnapshot('get', { version, running, habits: [...habits] })));
    }
  });

  const statusEl = harness.elements.get('#status');
  const undoLiveEl = harness.elements.get('#undo-live');
  const statusWrites = [];
  const undoLiveWrites = [];

  const trackTextWrites = (el, log) => {
    let value = el.textContent;
    Object.defineProperty(el, 'textContent', {
      get() {
        return value;
      },
      set(next) {
        value = String(next);
        log.push(value);
      },
      configurable: true
    });
  };
  trackTextWrites(statusEl, statusWrites);
  trackTextWrites(undoLiveEl, undoLiveWrites);

  assert.equal(statusEl.hidden, false);
  assert.equal(undoLiveEl.hidden, false);

  harness.submitLogin('good-token');
  await flushMicrotasks();
  assert.equal(statusEl.hidden, false);
  assert.equal(statusEl.textContent, '');
  assert.deepEqual(statusWrites, ['正在连接…', '']);
  assert.deepEqual(undoLiveWrites, []);

  // Remove habit -> updates #undo-live once and keeps #status unhidden.
  const removeBtn = harness.elements.get('#habits').children[0].cells[3].children[0];
  removeBtn.onclick();
  await flushMicrotasks();
  assert.equal(statusEl.hidden, false);
  assert.equal(harness.elements.get('#undo-banner').hidden, false);
  assert.equal(undoLiveEl.textContent, '已移除「梦游」（mengyou）');
  assert.deepEqual(undoLiveWrites, ['已移除「梦游」（mengyou）']);

  // Start background summary -> polling must not redundantly rewrite unchanged #status or #undo-live text.
  harness.elements.get('#run').onclick();
  await flushMicrotasks();
  assert.equal(statusEl.hidden, false);
  assert.equal(statusEl.textContent, '正在后台总结强化词，页面可继续浏览，完成后将自动更新…');
  const statusCountBeforePoll = statusWrites.length;
  const undoCountBeforePoll = undoLiveWrites.length;

  const [pollTimer] = [...harness.timers];
  pollTimer.fn();
  await flushMicrotasks();
  pollTimer.fn();
  await flushMicrotasks();

  assert.equal(statusEl.hidden, false);
  assert.equal(statusWrites.length, statusCountBeforePoll);
  assert.equal(undoLiveWrites.length, undoCountBeforePoll);

  // Logout clears both live regions without hiding #status.
  harness.clickLogout();
  assert.equal(statusEl.hidden, false);
  assert.equal(statusEl.textContent, '');
  assert.equal(undoLiveEl.textContent, '');
  assert.equal(harness.elements.get('#undo-banner').hidden, true);
});

test('devices table displays custom names, platform icons with neutral fallback, human-readable aria-labels, and inline rename/remove with focus preservation', async () => {
  const androidUuid = '550e8400-e29b-41d4-a716-446655440000';
  const voiceGuid = '{12345678-1234-1234-1234-123456789abc}';
  const unknownId = 'custom-unknown-device-987654';
  let devices = [
    { device_id: androidUuid, last_seen_ms: 1_766_230_215_860, enabled: 1, display_name: 'Pixel 9', platform: 'android' },
    { device_id: voiceGuid, last_seen_ms: 1_766_230_215_800, enabled: 1, display_name: null, platform: 'windows' },
    { device_id: unknownId, last_seen_ms: 1_766_230_215_700, enabled: 0, display_name: null, platform: null }
  ];
  let version = 1;
  const calls = [];

  const harness = createManageHarness({
    fetchImpl(url, init) {
      calls.push({ url, method: init.method, body: init.body ? JSON.parse(init.body) : null });
      if (url === '/v1/input/dream/devices/rename') {
        const body = JSON.parse(init.body);
        const target = devices.find(d => d.device_id === body.device_id);
        if (target) target.display_name = body.display_name;
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('rename', { version, devices: devices.map(d => ({ ...d })) })));
      }
      if (url === '/v1/input/dream/devices/remove') {
        const body = JSON.parse(init.body);
        devices = devices.filter(d => d.device_id !== body.device_id);
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('remove-device', { version, devices: devices.map(d => ({ ...d })) })));
      }
      return Promise.resolve(jsonResponse(makeSnapshot('get', { version, devices: devices.map(d => ({ ...d })) })));
    }
  });

  harness.submitLogin('good-token');
  await flushMicrotasks();

  const devicesBody = harness.elements.get('#devices');
  assert.equal(devicesBody.children.length, 3);

  // 1. Check displayed names, platform icons (stored platform priority + neutral fallback), and aria-labels (no raw UUIDs).
  const [row0, row1, row2] = devicesBody.children;
  assert.match(row0.cells[0].children[0].innerHTML, /data-platform="android"/);
  assert.equal(row0.cells[0].children[0].children[0].textContent, 'Pixel 9');
  assert.equal(row0.cells[2].children[0].getAttribute('aria-label'), 'Pixel 9 接收强化词');

  assert.match(row1.cells[0].children[0].innerHTML, /data-platform="windows"/);
  assert.equal(row1.cells[0].children[0].children[0].textContent, 'Windows · 789abc');
  assert.equal(row1.cells[2].children[0].getAttribute('aria-label'), 'Windows · 789abc 接收强化词');
  assert.doesNotMatch(row1.cells[2].children[0].getAttribute('aria-label'), /12345678-1234/);

  assert.match(row2.cells[0].children[0].innerHTML, /data-platform="generic"/);
  assert.equal(row2.cells[0].children[0].children[0].textContent, '设备 · 987654');
  assert.equal(row2.cells[2].children[0].getAttribute('aria-label'), '设备 · 987654 接收强化词');

  // 2. Open inline rename on row1, press Escape -> cancels and restores focus to rename button.
  const renameBtn1 = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === voiceGuid && el.dataset.deviceAction === 'rename');
  assert.equal(renameBtn1.getAttribute('aria-label'), '重命名 Windows · 789abc');
  renameBtn1.onclick();
  const input1 = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === voiceGuid && el.dataset.deviceAction === 'rename-input');
  assert.ok(input1);
  assert.equal(harness.document.activeElement, input1);
  input1.onkeydown({ key: 'Escape', isComposing: true });
  assert.equal(harness.document.activeElement, input1);
  input1.onkeydown({ key: 'Escape', preventDefault() {} });
  assert.equal(harness.document.activeElement.dataset.deviceId, voiceGuid);
  assert.equal(harness.document.activeElement.dataset.deviceAction, 'rename');

  // 3. Inline rename save -> updates display_name and restores focus to rename button.
  const renameBtn1Again = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === voiceGuid && el.dataset.deviceAction === 'rename');
  renameBtn1Again.onclick();
  const input1Again = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === voiceGuid && el.dataset.deviceAction === 'rename-input');
  input1Again.value = 'Work Laptop';
  input1Again.oninput();
  const saveBtn1 = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === voiceGuid && el.dataset.deviceAction === 'rename-save');
  saveBtn1.onclick();
  input1Again.parentNode.onsubmit({ preventDefault() {} });
  await flushMicrotasks();

  assert.equal(calls.filter(call => call.url === '/v1/input/dream/devices/rename').length, 1);
  assert.equal(calls.at(-1).url, '/v1/input/dream/devices/rename');
  assert.deepEqual(calls.at(-1).body, { device_id: voiceGuid, display_name: 'Work Laptop' });
  assert.equal(devicesBody.children[1].cells[0].children[0].children[0].textContent, 'Work Laptop');
  assert.equal(devicesBody.children[1].cells[2].children[0].getAttribute('aria-label'), 'Work Laptop 接收强化词');
  assert.equal(harness.document.activeElement.dataset.deviceId, voiceGuid);
  assert.equal(harness.document.activeElement.dataset.deviceAction, 'rename');

  // 4. Inline remove confirmation -> cancel restores focus, confirm removes device and moves focus to next row / heading.
  const removeBtn1 = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === voiceGuid && el.dataset.deviceAction === 'remove');
  assert.equal(removeBtn1.getAttribute('aria-label'), '移除设备 Work Laptop');
  removeBtn1.onclick();
  const confirmBtn1 = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === voiceGuid && el.dataset.deviceAction === 'remove-confirm');
  assert.match(confirmBtn1.getAttribute('aria-label'), /确认移除设备 Work Laptop。移除不撤销访问权限，重连后将默认接收强化词/);
  assert.equal(harness.document.activeElement, confirmBtn1);

  const cancelRemoveBtn1 = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === voiceGuid && el.dataset.deviceAction === 'remove-cancel');
  cancelRemoveBtn1.onclick();
  assert.equal(harness.document.activeElement.dataset.deviceId, voiceGuid);
  assert.equal(harness.document.activeElement.dataset.deviceAction, 'remove');

  // Confirm deletion of row1 -> focus moves to remaining row at index 1 (unknownId).
  harness.document.activeElement.onclick();
  const confirmBtn1Again = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === voiceGuid && el.dataset.deviceAction === 'remove-confirm');
  confirmBtn1Again.onclick();
  await flushMicrotasks();
  assert.equal(calls.at(-1).url, '/v1/input/dream/devices/remove');
  assert.deepEqual(calls.at(-1).body, { device_id: voiceGuid });
  assert.equal(devicesBody.children.length, 2);
  assert.equal(harness.document.activeElement.dataset.deviceId, unknownId);
  assert.equal(harness.document.activeElement.dataset.deviceAction, 'remove');
});

test('devices rows emit data-label and ARIA roles, while empty state and habits omit data-label', async () => {
  let devices = [
    { device_id: 'windows-111111', last_seen_ms: 1_766_230_215_860, enabled: 1, display_name: 'Office PC', platform: 'windows' }
  ];
  let version = 1;

  const harness = createManageHarness({
    fetchImpl(url) {
      if (url === '/v1/input/dream/devices/remove') {
        devices = [];
        version++;
      }
      return Promise.resolve(jsonResponse(makeSnapshot('labels', { version, devices: devices.map(d => ({ ...d })) })));
    }
  });

  harness.submitLogin('good-token');
  await flushMicrotasks();

  const deviceRow = harness.elements.get('#devices').children[0];
  assert.equal(deviceRow.getAttribute('role'), 'row');
  assert.deepEqual(
    deviceRow.cells.map(cell => cell.getAttribute('data-label')),
    ['设备', '最近联系', '接收强化词', '操作']
  );
  assert.deepEqual(
    deviceRow.cells.map(cell => cell.getAttribute('role')),
    ['cell', 'cell', 'cell', 'cell']
  );

  // Habits rows keep their existing markup without data-label.
  const habitRow = harness.elements.get('#habits').children[0];
  assert.deepEqual(
    habitRow.cells.map(cell => cell.getAttribute('data-label')),
    [null, null, null, null]
  );

  // Remove the only device -> empty colspan cell has role="cell" and no data-label.
  const removeBtn = harness.elements.get('#devices').querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceAction === 'remove');
  removeBtn.onclick();
  const confirmBtn = harness.elements.get('#devices').querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceAction === 'remove-confirm');
  confirmBtn.onclick();
  await flushMicrotasks();

  const emptyRow = harness.elements.get('#devices').children[0];
  assert.equal(emptyRow.getAttribute('role'), 'row');
  assert.equal(emptyRow.cells[0].getAttribute('role'), 'cell');
  assert.equal(emptyRow.cells[0].getAttribute('data-label'), null);
  assert.equal(emptyRow.cells[0].colSpan, 4);
});

test('setFieldError links #token and .device-name-input to #message on HTTP/network errors, preserves rename focus, and clears on edit/cancel/logout', async () => {
  const deviceId = 'windows-abcdef';
  let renameMode = 'http-error';
  let version = 1;
  let devices = [
    { device_id: deviceId, last_seen_ms: 1_766_230_215_860, enabled: 1, display_name: 'Desk PC', platform: 'windows' }
  ];

  const harness = createManageHarness({
    fetchImpl(url, init) {
      if (init.headers.authorization === 'Bearer bad-token') {
        return Promise.resolve(jsonResponse({ error: 'unauthorized' }, { status: 401, ok: false }));
      }
      if (url === '/v1/input/dream/devices/rename') {
        if (renameMode === 'http-error') {
          return Promise.resolve(jsonResponse({ error: '设备名称包含不支持的控制字符。' }, { status: 400, ok: false }));
        }
        if (renameMode === 'network-error') {
          return Promise.reject(new Error('network down'));
        }
        const body = JSON.parse(init.body);
        devices[0].display_name = body.display_name;
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('renamed', { version, devices: devices.map(d => ({ ...d })) })));
      }
      return Promise.resolve(jsonResponse(makeSnapshot('ok', { version, devices: devices.map(d => ({ ...d })) })));
    }
  });

  // 1. #token error uses shared setFieldError.
  harness.submitLogin('bad-token');
  await flushMicrotasks();
  const tokenEl = harness.elements.get('#token');
  assert.equal(tokenEl.getAttribute('aria-invalid'), 'true');
  assert.equal(tokenEl.getAttribute('aria-describedby'), 'message');
  tokenEl.oninput();
  assert.equal(tokenEl.getAttribute('aria-invalid'), null);
  assert.equal(tokenEl.getAttribute('aria-describedby'), null);

  // 2. Connect and open inline rename.
  harness.submitLogin('good-token');
  await flushMicrotasks();
  const devicesBody = harness.elements.get('#devices');
  const renameBtn = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename');
  renameBtn.onclick();

  const input = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename-input');
  const saveBtn = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename-save');
  assert.equal(input.getAttribute('aria-invalid'), null);
  assert.equal(input.getAttribute('aria-describedby'), null);

  // 3. HTTP error when clicking Save -> sets aria-invalid & aria-describedby, writes #message, moves focus back to .device-name-input.
  saveBtn.focus();
  saveBtn.onclick();
  await flushMicrotasks();

  assert.equal(harness.elements.get('#message').textContent, '设备名称包含不支持的控制字符。');
  assert.equal(input.getAttribute('aria-invalid'), 'true');
  assert.equal(input.getAttribute('aria-describedby'), 'message');
  assert.equal(harness.document.activeElement, input);
  assert.equal(harness.elements.get('#status').textContent, '');

  // 4. Editing input clears aria-invalid and aria-describedby.
  input.value = 'New Name';
  input.oninput();
  assert.equal(input.getAttribute('aria-invalid'), null);
  assert.equal(input.getAttribute('aria-describedby'), null);

  // 5. Network error on rename -> sets aria-invalid & aria-describedby and keeps focus on .device-name-input.
  renameMode = 'network-error';
  saveBtn.focus();
  saveBtn.onclick();
  await flushMicrotasks();

  assert.equal(harness.elements.get('#message').textContent, '连接失败，请刷新核对状态。');
  assert.equal(input.getAttribute('aria-invalid'), 'true');
  assert.equal(input.getAttribute('aria-describedby'), 'message');
  assert.equal(harness.document.activeElement, input);

  // 6. Cancel clears error state so re-opening rename starts clean.
  const cancelBtn = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename-cancel');
  cancelBtn.onclick();
  const renameBtnAgain = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename');
  renameBtnAgain.onclick();
  const inputAgain = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename-input');
  assert.equal(inputAgain.getAttribute('aria-invalid'), null);
  assert.equal(inputAgain.getAttribute('aria-describedby'), null);

  // 7. Trigger error again then logout -> re-login and open rename starts clean.
  const saveBtnAgain = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename-save');
  saveBtnAgain.onclick();
  await flushMicrotasks();
  assert.equal(inputAgain.getAttribute('aria-invalid'), 'true');

  harness.clickLogout();
  harness.submitLogin('good-token');
  await flushMicrotasks();
  const renameBtnAfterLogin = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename');
  renameBtnAfterLogin.onclick();
  const inputAfterLogin = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename-input');
  assert.equal(inputAfterLogin.getAttribute('aria-invalid'), null);
  assert.equal(inputAfterLogin.getAttribute('aria-describedby'), null);

  // 8. Succeeding clears error state cleanly.
  renameMode = 'ok';
  inputAfterLogin.value = 'Studio PC';
  inputAfterLogin.oninput();
  const saveBtnFinal = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename-save');
  saveBtnFinal.onclick();
  await flushMicrotasks();
  assert.equal(devicesBody.children[0].cells[0].children[0].children[0].textContent, 'Studio PC');
});

test('#status announces completion for device rename and remove without moving focus and clears on next action, error, or logout', async () => {
  const dev1 = 'windows-111111';
  const dev2 = 'android-222222';
  let devices = [
    { device_id: dev1, last_seen_ms: 1_766_230_215_860, enabled: 1, display_name: 'Laptop', platform: 'windows' },
    { device_id: dev2, last_seen_ms: 1_766_230_215_700, enabled: 1, display_name: 'Phone', platform: 'android' }
  ];
  let version = 1;
  let running = false;
  let failNextRefresh = false;

  const harness = createManageHarness({
    fetchImpl(url, init) {
      if (url === '/v1/input/dream/devices/rename') {
        const body = JSON.parse(init.body);
        const target = devices.find(d => d.device_id === body.device_id);
        if (target) target.display_name = body.display_name;
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('rename', { version, running, devices: devices.map(d => ({ ...d })) })));
      }
      if (url === '/v1/input/dream/devices/remove') {
        const body = JSON.parse(init.body);
        devices = devices.filter(d => d.device_id !== body.device_id);
        version++;
        return Promise.resolve(jsonResponse(makeSnapshot('remove', { version, running, devices: devices.map(d => ({ ...d })) })));
      }
      if (failNextRefresh) {
        failNextRefresh = false;
        return Promise.resolve(jsonResponse({ error: '服务暂时不可用' }, { status: 503, ok: false }));
      }
      return Promise.resolve(jsonResponse(makeSnapshot('get', { version, running, devices: devices.map(d => ({ ...d })) })));
    }
  });

  const statusEl = harness.elements.get('#status');
  const statusWrites = [];
  let statusVal = statusEl.textContent;
  Object.defineProperty(statusEl, 'textContent', {
    get() { return statusVal; },
    set(next) {
      statusVal = String(next);
      statusWrites.push(statusVal);
    },
    configurable: true
  });

  harness.submitLogin('good-token');
  await flushMicrotasks();
  assert.equal(statusEl.textContent, '');

  // 1. Rename device -> #status announces completion and focus moves to rename button (not #status/#message).
  const devicesBody = harness.elements.get('#devices');
  const renameBtn = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === dev1 && el.dataset.deviceAction === 'rename');
  renameBtn.onclick();
  const input = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === dev1 && el.dataset.deviceAction === 'rename-input');
  input.value = 'Main Laptop';
  input.oninput();
  const saveBtn = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === dev1 && el.dataset.deviceAction === 'rename-save');
  statusWrites.length = 0;
  saveBtn.onclick();
  await flushMicrotasks();

  assert.equal(statusEl.textContent, '已保存设备名称。');
  assert.deepEqual(statusWrites, ['正在保存设备名称…', '已保存设备名称。']);
  assert.notEqual(harness.document.activeElement, statusEl);
  assert.notEqual(harness.document.activeElement, harness.elements.get('#message'));
  assert.equal(harness.document.activeElement.dataset.deviceId, dev1);
  assert.equal(harness.document.activeElement.dataset.deviceAction, 'rename');

  // 2. Next non-silent action (refresh) clears completion status text.
  harness.clickRefresh();
  await flushMicrotasks();
  assert.equal(statusEl.textContent, '');

  // 3. Remove device -> #status announces completion and focus moves to remaining remove button.
  const removeBtn = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === dev1 && el.dataset.deviceAction === 'remove');
  removeBtn.onclick();
  const confirmBtn = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === dev1 && el.dataset.deviceAction === 'remove-confirm');
  statusWrites.length = 0;
  confirmBtn.onclick();
  await flushMicrotasks();

  assert.equal(statusEl.textContent, '已移除设备。');
  assert.deepEqual(statusWrites, ['正在移除设备…', '已移除设备。']);
  assert.notEqual(harness.document.activeElement, statusEl);
  assert.notEqual(harness.document.activeElement, harness.elements.get('#message'));
  assert.equal(harness.document.activeElement.dataset.deviceId, dev2);
  assert.equal(harness.document.activeElement.dataset.deviceAction, 'remove');

  // 4. Subsequent error clears completion status text.
  failNextRefresh = true;
  harness.clickRefresh();
  await flushMicrotasks();
  assert.equal(statusEl.textContent, '');
  assert.equal(harness.elements.get('#message').textContent, '服务暂时不可用');

  // 5. Remove remaining device then logout -> logout clears completion status text.
  const removeBtn2 = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === dev2 && el.dataset.deviceAction === 'remove');
  removeBtn2.onclick();
  const confirmBtn2 = devicesBody.querySelectorAll('[data-device-id]')
    .find(el => el.dataset.deviceId === dev2 && el.dataset.deviceAction === 'remove-confirm');
  confirmBtn2.onclick();
  await flushMicrotasks();
  assert.equal(statusEl.textContent, '已移除设备。');

  harness.clickLogout();
  assert.equal(statusEl.textContent, '');
});

test('failure banner displays diagnostic error, attempted_ms, and retry button while preserving last successful summary', async () => {
  const generatedMs = Date.parse('2026-12-29T15:58:00.000Z');
  const attemptedMs = Date.parse('2026-12-30T15:48:00.000Z');
  const retryAttemptMs = Date.parse('2026-12-30T16:00:00.000Z');
  let callIndex = 0;

  const harness = createManageHarness({
    fetchImpl(url) {
      callIndex++;
      if (callIndex === 1) {
        return Promise.resolve(jsonResponse(makeSnapshot('err', {
          version: 1,
          error: '模型调用失败：请求触发限流（HTTP 429），请稍后重试',
          summary: '近期频繁确认机杼、梦游。',
          generated_ms: generatedMs,
          attempted_ms: attemptedMs
        })));
      }
      if (url === '/v1/input/dream/run') {
        return Promise.resolve(jsonResponse(makeSnapshot('running', {
          version: 1,
          running: true,
          error: null,
          summary: '近期频繁确认机杼、梦游。',
          generated_ms: generatedMs,
          attempted_ms: retryAttemptMs
        }), { status: 202 }));
      }
      throw new Error('Unexpected fetch: ' + url);
    }
  });

  harness.submitLogin('good-token');
  await flushMicrotasks();

  assert.equal(harness.elements.get('#error-banner').hidden, false);
  assert.equal(harness.elements.get('#error-banner-text').textContent, '模型调用失败：请求触发限流（HTTP 429），请稍后重试');
  assert.match(harness.elements.get('#error-banner-time').textContent, /^最近尝试：/);
  assert.equal(harness.elements.get('#error-banner-time').hidden, false);
  assert.equal(harness.elements.get('#message').textContent, '');
  assert.equal(harness.elements.get('#summary').textContent, '近期频繁确认机杼、梦游。');
  assert.match(harness.elements.get('#date').textContent, /^上次成功：/);
  assert.equal(harness.elements.get('#attempt-date').hidden, true);

  // Clicking retry triggers POST /v1/input/dream/run, hides error banner, shows attempted_ms in summary, and moves focus.
  const retryBtn = harness.elements.get('#retry-run');
  retryBtn.focus();
  retryBtn.onclick();
  await flushMicrotasks();

  assert.equal(harness.elements.get('#error-banner').hidden, true);
  assert.equal(retryBtn.disabled, true);
  assert.equal(harness.elements.get('#attempt-date').hidden, false);
  assert.match(harness.elements.get('#attempt-date').textContent, /^最近尝试：/);
  assert.equal(harness.document.activeElement, harness.elements.get('#auto'));
});

test('collapsible removed_habits drawer persists across multiple removals and logout, disables restore while running, and restores keyboard focus', async () => {
  let habits = [
    { spelling: 'jizhu', text: '机杼', kind: 'pinyin', count: 14 },
    { spelling: 'ceshi', text: '测试', kind: 'pinyin', count: 6 },
    { spelling: 'debug', text: 'debug', kind: 'english', count: 4 }
  ];
  let removedHabits = [];
  let running = false;
  let version = 1;
  let clock = 1_767_100_000_000;

  const snapshot = label => makeSnapshot(label, {
    version,
    running,
    habits: habits.map(item => ({ ...item })),
    removed_habits: removedHabits.map(item => ({ ...item }))
  });

  const harness = createManageHarness({
    fetchImpl(url, init) {
      if (url === '/v1/input/dream/remove') {
        const body = JSON.parse(init.body);
        habits = habits.filter(item => item.spelling !== body.spelling || item.text !== body.text);
        clock += 60_000;
        removedHabits.unshift({ spelling: body.spelling, text: body.text, removed_ms: clock });
        version++;
        return Promise.resolve(jsonResponse(snapshot('remove')));
      }
      if (url === '/v1/input/dream/restore') {
        const body = JSON.parse(init.body);
        removedHabits = removedHabits.filter(item => item.spelling !== body.spelling || item.text !== body.text);
        habits.push({ spelling: body.spelling, text: body.text, kind: 'pinyin' });
        version++;
        return Promise.resolve(jsonResponse(snapshot('restore')));
      }
      if (url === '/v1/input/dream/run') {
        running = true;
        return Promise.resolve(jsonResponse(snapshot('run'), { status: 202 }));
      }
      return Promise.resolve(jsonResponse(snapshot('get')));
    }
  });

  harness.submitLogin('good-token');
  await flushMicrotasks();

  // Initially empty removed_habits hides the disclosure section.
  assert.equal(harness.elements.get('#removed-section').hidden, true);

  // Remove two words sequentially (overwriting single-item sessionStorage undo).
  harness.elements.get('#habits').querySelectorAll('button[data-habit-index]')[1].onclick();
  await flushMicrotasks();
  harness.elements.get('#habits').querySelectorAll('button[data-habit-index]')[1].onclick();
  await flushMicrotasks();

  assert.equal(harness.elements.get('#removed-section').hidden, false);
  assert.equal(harness.elements.get('#removed-heading-text').textContent, '已移除的强化词 (2)');
  assert.equal(harness.elements.get('#removed-toggle').getAttribute('aria-expanded'), 'false');
  assert.equal(harness.elements.get('#removed-panel').hidden, true);

  // Logout clears sessionStorage undo, then re-login still shows both removed words.
  harness.clickLogout();
  assert.equal(harness.elements.get('#removed-section').hidden, true);
  assert.equal(harness.storageMap.has('jizhu.dream.undo'), false);

  harness.submitLogin('good-token');
  await flushMicrotasks();
  assert.equal(harness.elements.get('#undo-banner').hidden, true);
  assert.equal(harness.elements.get('#removed-section').hidden, false);
  assert.equal(harness.elements.get('#removed-heading-text').textContent, '已移除的强化词 (2)');

  // Expand disclosure drawer.
  harness.elements.get('#removed-toggle').onclick();
  assert.equal(harness.elements.get('#removed-toggle').getAttribute('aria-expanded'), 'true');
  assert.equal(harness.elements.get('#removed-panel').hidden, false);
  assert.equal(harness.elements.get('#removed-arrow').textContent, '▾');
  assert.equal(harness.elements.get('#removed-habits').children.length, 2);
  assert.equal(harness.elements.get('#removed-habits').children[0].cells[1].children[0], 'debug');
  assert.equal(harness.elements.get('#removed-habits').children[1].cells[1].children[0], '测试');

  // While running, restore buttons in blocklist are disabled.
  harness.elements.get('#run').onclick();
  await flushMicrotasks();
  for (const btn of harness.elements.get('#removed-habits').querySelectorAll('button[data-removed-index]')) {
    assert.equal(btn.disabled, true);
  }

  // Finish running and refresh -> restore buttons re-enabled.
  running = false;
  harness.clickRefresh();
  await flushMicrotasks();
  const restoreButtons = harness.elements.get('#removed-habits').querySelectorAll('button[data-removed-index]');
  assert.equal(restoreButtons.length, 2);
  assert.equal(restoreButtons[0].disabled, false);

  // Restore first removed word -> focus moves to the next remaining restore button.
  restoreButtons[0].focus();
  restoreButtons[0].onclick();
  await flushMicrotasks();
  const remainingRestoreButtons = harness.elements.get('#removed-habits').querySelectorAll('button[data-removed-index]');
  assert.equal(remainingRestoreButtons.length, 1);
  assert.equal(harness.document.activeElement, remainingRestoreButtons[0]);
  assert.equal(remainingRestoreButtons[0].getAttribute('aria-label'), '恢复 测试');

  // Restore last removed word -> blocklist hides and focus moves to active habits button.
  remainingRestoreButtons[0].onclick();
  await flushMicrotasks();
  assert.equal(harness.elements.get('#removed-section').hidden, true);
  assert.equal(harness.document.activeElement, harness.elements.get('#habits').querySelectorAll('button[data-habit-index]')[0]);
});
