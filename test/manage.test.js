import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';

const manageSource = fs.readFileSync(path.resolve('src/web/manage.js'), 'utf8');

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

async function flushMicrotasks(turns = 6) {
  for (let i = 0; i < turns; i += 1) {
    await Promise.resolve();
  }
}

function createManageHarness(fetchImpl) {
  const attributesMap = new WeakMap();

  class StubElement {
    constructor(tagName, id = '') {
      this.tagName = tagName.toUpperCase();
      this.id = id;
      this.hidden = false;
      this.disabled = false;
      this.checked = false;
      this.value = '';
      this.textContent = '';
      this.className = '';
      this.title = '';
      this.innerHTML = '';
      this.type = '';
      this.colSpan = 1;
      this.dataset = {};
      this.children = [];
      this.parent = null;
      this.isConnected = true;
      this.onclick = null;
      this.onchange = null;
      this.oninput = null;
      this.onsubmit = null;
      attributesMap.set(this, new Map());
    }

    setAttribute(name, value) {
      attributesMap.get(this).set(name, String(value));
    }

    getAttribute(name) {
      return attributesMap.get(this).get(name) ?? null;
    }

    removeAttribute(name) {
      attributesMap.get(this).delete(name);
    }

    append(...nodes) {
      for (const node of nodes) {
        if (node instanceof StubElement) {
          node.parent = this;
          this.children.push(node);
        } else {
          this.textContent += String(node);
        }
      }
    }

    replaceChildren(...nodes) {
      for (const child of this.children) child.parent = null;
      this.children = [];
      this.textContent = '';
      this.append(...nodes);
    }

    insertRow() {
      const row = new StubElement('tr');
      row.parent = this;
      this.children.push(row);
      return row;
    }

    insertCell() {
      const cell = new StubElement('td');
      cell.parent = this;
      this.children.push(cell);
      return cell;
    }

    reset() {
      if (this.id === 'login') elements.token.value = '';
    }

    focus() {
      document.activeElement = this;
    }

    closest(selector) {
      if (selector !== '[hidden]') return null;
      let cur = this;
      while (cur) {
        if (cur.hidden) return cur;
        cur = cur.parent;
      }
      return null;
    }

    querySelectorAll(selector) {
      const matches = [];
      const visit = node => {
        for (const child of node.children) {
          if (selector === 'input[role="switch"]' && child.tagName === 'INPUT' && child.getAttribute('role') === 'switch') {
            matches.push(child);
          } else if (selector === 'button[data-habit-index]' && child.tagName === 'BUTTON' && child.dataset.habitIndex !== undefined) {
            matches.push(child);
          }
          visit(child);
        }
      };
      visit(this);
      return matches;
    }
  }

  const elements = {
    body: new StubElement('body'),
    documentElement: new StubElement('html'),
    login: new StubElement('form', 'login'),
    token: new StubElement('input', 'token'),
    nav: new StubElement('nav'),
    actions: new StubElement('div', 'actions'),
    dashboard: new StubElement('main', 'dashboard'),
    auto: new StubElement('input', 'auto'),
    run: new StubElement('button', 'run'),
    refresh: new StubElement('button', 'refresh'),
    logout: new StubElement('button', 'logout'),
    message: new StubElement('p', 'message'),
    summary: new StubElement('p', 'summary'),
    date: new StubElement('span', 'date'),
    devices: new StubElement('tbody', 'devices'),
    habits: new StubElement('tbody', 'habits'),
    habitsHeading: new StubElement('h2', 'habits-heading'),
    devicesHeading: new StubElement('h2', 'devices-heading')
  };

  elements.token.parent = elements.login;
  elements.nav.hidden = true;
  elements.actions.hidden = true;
  elements.dashboard.hidden = true;
  elements.auto.parent = elements.actions;
  elements.run.parent = elements.actions;
  elements.refresh.parent = elements.nav;
  elements.logout.parent = elements.nav;
  elements.summary.parent = elements.dashboard;
  elements.date.parent = elements.dashboard;
  elements.devices.parent = elements.dashboard;
  elements.habits.parent = elements.dashboard;
  elements.habitsHeading.parent = elements.dashboard;
  elements.devicesHeading.parent = elements.dashboard;
  elements.run.textContent = '立即总结';

  const selectorMap = {
    '#login': elements.login,
    '#token': elements.token,
    nav: elements.nav,
    '#actions': elements.actions,
    '#dashboard': elements.dashboard,
    '#auto': elements.auto,
    '#run': elements.run,
    '#refresh': elements.refresh,
    '#logout': elements.logout,
    '#message': elements.message,
    '#summary': elements.summary,
    '#date': elements.date,
    '#devices': elements.devices,
    '#habits': elements.habits,
    '#habits-heading': elements.habitsHeading,
    '#devices-heading': elements.devicesHeading
  };

  const document = {
    body: elements.body,
    documentElement: elements.documentElement,
    activeElement: elements.token,
    querySelector: selector => selectorMap[selector] ?? null,
    createElement: tag => new StubElement(tag)
  };

  const context = vm.createContext({
    document,
    fetch: fetchImpl,
    AbortController,
    Date,
    Number,
    String
  });
  vm.runInContext(manageSource, context, { filename: 'src/web/manage.js' });

  return {
    document,
    elements,
    submitLogin(tokenValue) {
      elements.token.value = tokenValue;
      elements.login.onsubmit({ preventDefault() {} });
    }
  };
}

function dashboardPayload(summary, extra = {}) {
  return {
    configured: true,
    automatic: true,
    running: false,
    summary,
    generated_ms: 1700000000000,
    habits: [{ spelling: 'jizhu', text: '机杼', count: 5 }],
    devices: [{ device_id: 'windows-123456', last_seen_ms: 1700000000000, enabled: true }],
    ...extra
  };
}

test('manage.js ignores stale 200 response headers resolved after logout during in-flight request', async () => {
  const calls = [];
  const harness = createManageHarness((url, options) => {
    const req = deferred();
    calls.push({ url, options, req });
    return req.promise;
  });

  // Initial login succeeds
  harness.submitLogin('token-session-a');
  assert.equal(calls.length, 1);
  calls[0].req.resolve({
    status: 200,
    ok: true,
    json: async () => dashboardPayload('Session A initial')
  });
  await flushMicrotasks();
  assert.equal(harness.elements.login.hidden, true);
  assert.equal(harness.elements.summary.textContent, 'Session A initial');

  // Start a slow dashboard refresh request
  harness.elements.refresh.focus();
  harness.elements.refresh.onclick();
  assert.equal(calls.length, 2);
  assert.equal(harness.elements.dashboard.getAttribute('aria-busy'), 'true');
  assert.equal(calls[1].options.signal.aborted, false);

  // User clicks logout while the refresh request is still in flight
  harness.elements.logout.onclick();
  assert.equal(calls[1].options.signal.aborted, true);
  assert.equal(harness.elements.login.hidden, false);
  assert.equal(harness.elements.dashboard.hidden, true);
  assert.equal(harness.elements.dashboard.getAttribute('aria-busy'), null);
  assert.equal(harness.elements.summary.textContent, '');
  assert.equal(harness.elements.message.textContent, '');
  assert.equal(harness.document.activeElement, harness.elements.token);

  // Stale 200 response resolves anyway (ignoring AbortSignal)
  calls[1].req.resolve({
    status: 200,
    ok: true,
    json: async () => dashboardPayload('Session A stale summary')
  });
  await flushMicrotasks();

  // Logged-out UI, focus, and status must remain untouched
  assert.equal(harness.elements.login.hidden, false);
  assert.equal(harness.elements.dashboard.hidden, true);
  assert.equal(harness.elements.summary.textContent, '');
  assert.equal(harness.elements.habits.children.length, 0);
  assert.equal(harness.elements.devices.children.length, 0);
  assert.equal(harness.elements.message.textContent, '');
  assert.equal(harness.document.activeElement, harness.elements.token);
});

test('manage.js ignores stale response.json() body resolved after logout', async () => {
  const calls = [];
  const harness = createManageHarness((url, options) => {
    const req = deferred();
    calls.push({ url, options, req });
    return req.promise;
  });

  // Initial login
  harness.submitLogin('token-session-a');
  calls[0].req.resolve({
    status: 200,
    ok: true,
    json: async () => dashboardPayload('Session A initial')
  });
  await flushMicrotasks();

  // Start refresh whose headers resolve immediately, but body JSON is slow
  const slowJson = deferred();
  harness.elements.refresh.focus();
  harness.elements.refresh.onclick();
  calls[1].req.resolve({
    status: 200,
    ok: true,
    json: () => slowJson.promise
  });
  await flushMicrotasks();

  // Logout after headers resolved, while awaiting response.json()
  harness.elements.logout.onclick();
  assert.equal(harness.elements.login.hidden, false);
  assert.equal(harness.document.activeElement, harness.elements.token);

  // Now release the stale JSON body
  slowJson.resolve(dashboardPayload('Session A late body'));
  await flushMicrotasks();

  assert.equal(harness.elements.login.hidden, false);
  assert.equal(harness.elements.dashboard.hidden, true);
  assert.equal(harness.elements.summary.textContent, '');
  assert.equal(harness.elements.message.textContent, '');
  assert.equal(harness.document.activeElement, harness.elements.token);
});

test('manage.js ignores stale request rejection after logout without overwriting status or focus', async () => {
  const calls = [];
  const harness = createManageHarness((url, options) => {
    const req = deferred();
    calls.push({ url, options, req });
    return req.promise;
  });

  harness.submitLogin('token-session-a');
  calls[0].req.resolve({
    status: 200,
    ok: true,
    json: async () => dashboardPayload('Session A initial')
  });
  await flushMicrotasks();

  // Start /run request
  harness.elements.run.focus();
  harness.elements.run.onclick();
  assert.equal(harness.elements.run.textContent, '正在总结…');

  // Logout while /run is pending
  harness.elements.logout.onclick();
  assert.equal(harness.elements.run.textContent, '立即总结');
  assert.equal(harness.elements.login.hidden, false);

  // Stale request rejects (e.g. AbortError or network error)
  calls[1].req.reject(new Error('Aborted'));
  await flushMicrotasks();

  assert.equal(harness.elements.login.hidden, false);
  assert.equal(harness.elements.message.textContent, '');
  assert.equal(harness.document.activeElement, harness.elements.token);
});

test('manage.js allows immediate re-login after logout and keeps new session isolated from stale request', async () => {
  const calls = [];
  const harness = createManageHarness((url, options) => {
    const req = deferred();
    calls.push({ url, options, req });
    return req.promise;
  });

  // Login as session A
  harness.submitLogin('token-a');
  calls[0].req.resolve({
    status: 200,
    ok: true,
    json: async () => dashboardPayload('Session A')
  });
  await flushMicrotasks();

  // Trigger slow refresh in session A, then logout
  harness.elements.refresh.onclick();
  assert.equal(calls.length, 2);
  harness.elements.logout.onclick();

  // Immediately login as session B before session A's refresh settles
  harness.submitLogin('token-b');
  assert.equal(calls.length, 3);
  assert.equal(calls[2].options.headers.authorization, 'Bearer token-b');
  assert.equal(harness.elements.login.getAttribute('aria-busy'), 'true');

  // Session A's stale request resolves while session B login is still pending
  calls[1].req.resolve({
    status: 200,
    ok: true,
    json: async () => dashboardPayload('Session A stale')
  });
  await flushMicrotasks();

  // Session A must not render or clear session B's busy state
  assert.equal(harness.elements.login.hidden, false);
  assert.equal(harness.elements.login.getAttribute('aria-busy'), 'true');
  assert.equal(harness.elements.summary.textContent, '');

  // Session B's login resolves cleanly
  calls[2].req.resolve({
    status: 200,
    ok: true,
    json: async () => dashboardPayload('Session B')
  });
  await flushMicrotasks();

  assert.equal(harness.elements.login.hidden, true);
  assert.equal(harness.elements.login.getAttribute('aria-busy'), null);
  assert.equal(harness.elements.summary.textContent, 'Session B');
  assert.equal(harness.document.activeElement, harness.elements.refresh);
});

test('manage.js preserves 401 token error ARIA attributes, focus, and status message', async () => {
  const calls = [];
  const harness = createManageHarness((url, options) => {
    const req = deferred();
    calls.push({ url, options, req });
    return req.promise;
  });

  harness.submitLogin('bad-token');
  calls[0].req.resolve({
    status: 401,
    ok: false,
    json: async () => ({ error: 'unauthorized' })
  });
  await flushMicrotasks();

  assert.equal(harness.elements.login.hidden, false);
  assert.equal(harness.elements.login.getAttribute('aria-busy'), null);
  assert.equal(harness.elements.token.getAttribute('aria-invalid'), 'true');
  assert.equal(harness.elements.token.getAttribute('aria-describedby'), 'message');
  assert.equal(harness.document.activeElement, harness.elements.token);
  assert.equal(harness.elements.message.textContent, '令牌无效，请重新输入。');
});
