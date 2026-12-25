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

function createElement(tag, id = '') {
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
    isConnected: true,
    parentNode: null,
    children,
    onclick: null,
    onchange: null,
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
        if (node && typeof node === 'object') node.parentNode = element;
        children.push(node);
      }
    },
    replaceChildren(...nodes) {
      for (const child of children) {
        if (child && typeof child === 'object') child.parentNode = null;
      }
      children.length = 0;
      element.textContent = '';
      element.append(...nodes);
    },
    insertRow() {
      const row = createElement('tr');
      row.cells = [];
      row.insertCell = () => {
        const cell = createElement('td');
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
        if (selector.startsWith('#') && current.id === selector.slice(1)) return current;
        current = current.parentNode;
      }
      return null;
    },
    reset() {
      if (element.id === 'login' && element._tokenInput) {
        element._tokenInput.value = '';
      }
    },
    focus() {
      element.focused = true;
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

  const elements = new Map([
    ['#login', createElement('form', 'login')],
    ['#token', createElement('input', 'token')],
    ['#connect', createElement('button', 'connect')],
    ['nav', createElement('nav')],
    ['#refresh', createElement('button', 'refresh')],
    ['#logout', createElement('button', 'logout')],
    ['#actions', createElement('div', 'actions')],
    ['#auto', createElement('input', 'auto')],
    ['#run', createElement('button', 'run')],
    ['#message', createElement('p', 'message')],
    ['#status', createElement('p', 'status')],
    ['#dashboard', createElement('div', 'dashboard')],
    ['#summary', createElement('span', 'summary')],
    ['#date', createElement('time', 'date')],
    ['#undo-banner', createElement('div', 'undo-banner')],
    ['#undo-text', createElement('span', 'undo-text')],
    ['#undo-btn', createElement('button', 'undo-btn')],
    ['#habits', createElement('tbody', 'habits')],
    ['#devices', createElement('tbody', 'devices')]
  ]);

  elements.get('#login')._tokenInput = elements.get('#token');
  elements.get('nav').hidden = true;
  elements.get('#actions').hidden = true;
  elements.get('#dashboard').hidden = true;
  elements.get('#status').hidden = true;
  elements.get('#undo-banner').hidden = true;

  const document = {
    querySelector(selector) {
      const el = elements.get(selector);
      if (!el) throw new Error('Unknown selector: ' + selector);
      return el;
    },
    createElement(tag) {
      return createElement(tag);
    }
  };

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
    String,
    Error,
    console
  };

  vm.runInNewContext(MANAGE_JS, context, { filename: 'src/web/manage.js' });

  return {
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
  assert.equal(harness.elements.get('#undo-banner').hidden, true);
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

  // 1. Login fails with 401 -> #connect must be re-enabled and aria-busy cleared.
  harness.submitLogin('bad-token');
  await flushMicrotasks();

  const connectBtn = harness.elements.get('#connect');
  assert.equal(harness.elements.get('#login').hidden, false);
  assert.equal(harness.elements.get('#message').textContent, '令牌无效，请重新输入。');
  assert.equal(connectBtn.disabled, false);
  assert.equal(connectBtn.getAttribute('aria-busy'), null);

  // 2. Connect succeeds, start refresh, then logout while refresh is in flight -> #refresh must be reset.
  harness.submitLogin('good-token');
  await flushMicrotasks();
  harness.clickRefresh();
  const refreshBtn = harness.elements.get('#refresh');
  assert.equal(refreshBtn.disabled, true);
  assert.equal(refreshBtn.getAttribute('aria-busy'), 'true');

  harness.clickLogout();
  assert.equal(refreshBtn.disabled, false);
  assert.equal(refreshBtn.getAttribute('aria-busy'), null);

  pendingRefresh.resolve(jsonResponse(makeSnapshot('B')));
  await flushMicrotasks();
  assert.equal(harness.elements.get('#login').hidden, false);
});
