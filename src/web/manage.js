const find = selector => document.querySelector(selector);
const login = find('#login');
const tokenInput = find('#token');
const connect = find('#connect');
const refresh = find('#refresh');
const auto = find('#auto');
const run = find('#run');
const message = find('#message');
const status = find('#status');
const undoLive = find('#undo-live');
const undoBanner = find('#undo-banner');
const undoText = find('#undo-text');
const undoBtn = find('#undo-btn');

const TOKEN_KEY = 'jizhu.dream.token';
const UNDO_KEY = 'jizhu.dream.undo';
const POLL_INTERVAL_MS = 2000;

function readSession(key) {
  try {
    return window.sessionStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeSession(key, value) {
  try {
    window.sessionStorage.setItem(key, value);
  } catch {
    // Ignore storage errors in restricted contexts.
  }
}

function removeSession(key) {
  try {
    window.sessionStorage.removeItem(key);
  } catch {
    // Ignore storage errors in restricted contexts.
  }
}

function parseStoredUndo(raw) {
  if (!raw) return null;
  try {
    const item = JSON.parse(raw);
    if (typeof item?.spelling === 'string' && typeof item?.text === 'string') return item;
  } catch {
    // Ignore malformed session data.
  }
  return null;
}

let token = readSession(TOKEN_KEY) || '';
let pendingUndo = parseStoredUndo(readSession(UNDO_KEY));
let lastData = null;
let pollTimer = null;
let pollInFlight = false;
let activeRequests = 0;
let activeStatusText = '';
let sessionEpoch = 0;
let requestSeq = 0;
let minReadSeq = 0;
let activeMutations = 0;
let sessionController = typeof AbortController === 'function' ? new AbortController() : null;
let readController = typeof AbortController === 'function' ? new AbortController() : null;

function abortInFlightReads() {
  if (readController) {
    readController.abort();
    readController = new AbortController();
  }
}

function advanceSessionEpoch() {
  sessionEpoch++;
  if (sessionController) {
    sessionController.abort();
    sessionController = new AbortController();
  }
  abortInFlightReads();
  pollInFlight = false;
  activeMutations = 0;
  minReadSeq = ++requestSeq;
}

function isStaleVersion(data) {
  return Boolean(
    lastData &&
    Number.isInteger(lastData.version) &&
    Number.isInteger(data?.version) &&
    data.version < lastData.version
  );
}

function resetPersistentControls() {
  for (const control of [connect, refresh, auto, undoBtn]) {
    control.disabled = false;
    control.removeAttribute('aria-busy');
  }
}

function connected(ready) {
  login.hidden = ready;
  for (const selector of ['nav', '#actions', '#dashboard']) find(selector).hidden = !ready;
}

function setTokenError(invalid) {
  if (invalid) {
    tokenInput.setAttribute('aria-invalid', 'true');
    tokenInput.setAttribute('aria-describedby', 'message');
  } else {
    tokenInput.removeAttribute('aria-invalid');
    tokenInput.removeAttribute('aria-describedby');
  }
}

function canFocus(element) {
  return !!element && element.isConnected && !element.disabled && !element.closest('[hidden]');
}

function captureFocus() {
  const active = document.activeElement;
  if (!active || active === document.body || active === document.documentElement) return null;
  if (active.dataset?.deviceId !== undefined) return { type: 'device', deviceId: active.dataset.deviceId };
  if (active.dataset?.habitIndex !== undefined) return { type: 'habit', index: Number(active.dataset.habitIndex) };
  if (active.id) return { type: 'id', id: active.id };
  return null;
}

function restoreFocus(target, force = false) {
  const active = document.activeElement;
  if (!force && active && active !== document.body && active !== document.documentElement && canFocus(active)) return;
  let candidate = null;
  if (target?.type === 'device') {
    candidate = [...find('#devices').querySelectorAll('input[role="switch"]')]
      .find(input => input.dataset.deviceId === target.deviceId) || find('#devices-heading');
    if (!canFocus(candidate)) candidate = find('#devices-heading');
  } else if (target?.type === 'habit') {
    const buttons = [...find('#habits').querySelectorAll('button[data-habit-index]')];
    candidate = buttons.length ? buttons[Math.min(target.index, buttons.length - 1)] : find('#habits-heading');
    if (!canFocus(candidate)) candidate = find('#habits-heading');
  } else if (target?.type === 'id') {
    candidate = find('#' + target.id);
    if (target.id === 'run' && !canFocus(candidate)) {
      candidate = canFocus(auto) ? auto : refresh;
    } else if (target.id === 'undo-btn' && !canFocus(candidate)) {
      const buttons = [...find('#habits').querySelectorAll('button[data-habit-index]')];
      candidate = buttons.length ? buttons[0] : find('#habits-heading');
      if (!canFocus(candidate)) candidate = find('#habits-heading');
    }
  }
  if (!canFocus(candidate)) {
    candidate = login.hidden ? refresh : tokenInput;
  }
  if (canFocus(candidate)) candidate.focus();
}

function syncRunButton(data) {
  const running = Boolean(data?.running);
  const configured = Boolean(data?.configured);
  run.disabled = !configured || running;
  run.textContent = running ? '正在总结…' : '立即总结';
  run.setAttribute('aria-busy', running ? 'true' : 'false');
}

function updateStatus() {
  const text = activeStatusText || (lastData?.running ? '正在后台总结强化词，页面可继续浏览，完成后将自动更新…' : '');
  if (status.textContent !== text) status.textContent = text;
}

function stopPolling() {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

function startPolling() {
  if (pollTimer !== null) return;
  pollTimer = setInterval(() => {
    if (!token || pollInFlight || activeMutations > 0) return;
    const pollEpoch = sessionEpoch;
    pollInFlight = true;
    request('', undefined, { silent: true }).finally(() => {
      if (pollEpoch === sessionEpoch) pollInFlight = false;
    });
  }, POLL_INTERVAL_MS);
}

function clearPendingUndo() {
  pendingUndo = null;
  removeSession(UNDO_KEY);
  undoText.textContent = '';
  if (undoLive && undoLive.textContent !== '') undoLive.textContent = '';
  undoBanner.hidden = true;
}

function renderUndoBanner(data) {
  if (pendingUndo && data.habits.some(word => word.spelling === pendingUndo.spelling && word.text === pendingUndo.text)) {
    clearPendingUndo();
    return;
  }
  if (!pendingUndo) {
    undoText.textContent = '';
    if (undoLive && undoLive.textContent !== '') undoLive.textContent = '';
    undoBanner.hidden = true;
    return;
  }
  const text = `已移除「${pendingUndo.text}」（${pendingUndo.spelling}）`;
  undoText.textContent = text;
  if (undoLive && undoLive.textContent !== text) undoLive.textContent = text;
  undoBtn.disabled = Boolean(data.running);
  undoBanner.hidden = false;
}

function logout() {
  advanceSessionEpoch();
  stopPolling();
  token = '';
  lastData = null;
  activeRequests = 0;
  activeStatusText = '';
  removeSession(TOKEN_KEY);
  clearPendingUndo();
  resetPersistentControls();
  login.reset();
  setTokenError(false);
  message.textContent = '';
  updateStatus();
  syncRunButton(null);
  connected(false);
  for (const selector of ['#summary', '#date', '#devices', '#habits']) find(selector).replaceChildren();
  tokenInput.focus();
}

function date(ms) {
  return new Date(ms).toLocaleString('sv-SE', { dateStyle: 'short', timeStyle: 'short' });
}

function deviceLabel(id) {
  const windows = /^windows-/i.test(id);
  const android = /^android-|^[\da-f]{8}-[\da-f-]{27}$/i.test(id);
  const label = document.createElement('span');
  label.className = 'device';
  label.title = id;
  const shape = windows
    ? '<rect x="1" y="3" width="22" height="15" rx="2"/><path d="M12 18v4m-5 0h10"/>'
    : '<rect x="6" y="1" width="12" height="22" rx="2"/><path d="M11 20h2"/>';
  label.innerHTML = '<svg aria-hidden="true" viewBox="0 0 24 24">' + shape + '</svg>';
  const name = windows ? 'Windows' : android ? 'Android' : '';
  const suffix = id.replace(/^(windows|android)-/i, '').replace(/[{}]/g, '').slice(-6);
  label.append(name ? name + ' · ' + suffix : id);
  return label;
}

function rows(selector, items, columns, empty, cells) {
  const body = find(selector);
  body.replaceChildren();
  if (!items.length) {
    const cell = body.insertRow().insertCell();
    cell.colSpan = columns;
    cell.textContent = empty;
  }
  items.forEach((item, index) => {
    const row = body.insertRow();
    for (const value of cells(item, index)) row.insertCell().append(value);
  });
}

function render(data) {
  lastData = data;
  writeSession(TOKEN_KEY, token);
  connected(true);
  auto.checked = data.automatic;
  auto.disabled = !data.configured && !data.automatic;
  syncRunButton(data);
  find('#summary').textContent = data.summary || 'AI 会从近 30 天重复确认的中英文词中挑选强化词。';
  find('#date').textContent = data.generated_ms ? date(data.generated_ms) : '';
  rows('#habits', data.habits, 4, '总结后，强化词会在设备下次同步时生效。', (word, index) => {
    const remove = document.createElement('button');
    remove.type = 'button';
    remove.textContent = '移除';
    remove.dataset.habitIndex = String(index);
    remove.disabled = Boolean(data.running);
    remove.setAttribute('aria-label', '移除 ' + word.text);
    remove.onclick = () => request('/remove', { spelling: word.spelling, text: word.text }, {
      control: remove,
      statusText: '正在移除强化词…',
      removedWord: word
    });
    return [word.spelling, word.text, word.count ?? '—', remove];
  });
  renderUndoBanner(data);
  rows('#devices', data.devices, 3, '在手机或 Windows 中填写本站地址和令牌，开启选词同步或梦游。', device => {
    const toggle = document.createElement('input');
    toggle.type = 'checkbox';
    toggle.dataset.deviceId = device.device_id;
    toggle.setAttribute('role', 'switch');
    toggle.setAttribute('aria-label', device.device_id + ' 接收强化词');
    toggle.checked = !!device.enabled;
    toggle.onchange = () => request('/settings', { device_id: device.device_id, enabled: toggle.checked }, {
      control: toggle,
      toggle,
      statusText: '正在保存设备设置…'
    });
    return [deviceLabel(device.device_id), date(device.last_seen_ms), toggle];
  });
  if (data.running) startPolling();
  else stopPolling();
  updateStatus();
  return data.configured
    ? (data.error || '')
    : '服务端尚未配置梦游模型，请在服务端完成模型地址与模型名称配置后重启服务。';
}

function formatError(response, data) {
  if (data?.code === 'auth_not_configured') {
    return data.error || '服务端尚未配置访问令牌，请在服务端完成访问令牌配置并重启机杼服务。';
  }
  if (typeof data?.error === 'string' && data.error.trim()) return data.error;
  if (!response.ok) return `服务响应异常（HTTP ${response.status}），请稍后重试或检查反向代理配置。`;
  return '服务返回了无法解析的响应，请刷新核对状态。';
}

async function request(path = '', body, options = {}) {
  const { control = null, toggle = null, statusText = '', silent = false, removedWord = null, restored = false } = options;
  const isMutation = body !== undefined;
  const epoch = sessionEpoch;
  const wasDisconnected = !login.hidden;
  const focusTarget = silent ? null : captureFocus();
  let nextFocus = focusTarget;
  let forceFocus = false;
  let nextMessage = null;
  let ignoredRead = false;
  if (isMutation) {
    abortInFlightReads();
    activeMutations++;
  }
  const seq = ++requestSeq;
  const signal = isMutation ? sessionController?.signal : readController?.signal;
  if (control) {
    control.disabled = true;
    control.setAttribute('aria-busy', 'true');
  }
  if (!silent) {
    message.textContent = '';
    activeRequests++;
    if (statusText) activeStatusText = statusText;
    updateStatus();
  }
  try {
    const headers = { authorization: 'Bearer ' + token };
    const init = { method: isMutation ? 'POST' : 'GET', headers };
    if (signal) init.signal = signal;
    if (isMutation) {
      headers['content-type'] = 'application/json';
      init.body = JSON.stringify(body);
    }
    const response = await fetch('/v1/input/dream' + path, init);
    if (epoch !== sessionEpoch) return;
    if (response.status === 401) {
      logout();
      setTokenError(true);
      tokenInput.focus();
      message.textContent = '令牌无效，请重新输入。';
      return;
    }
    if (!isMutation && (signal?.aborted || seq < minReadSeq)) {
      ignoredRead = true;
      return;
    }
    const contentType = response.headers.get('content-type') || '';
    const isJson = contentType.split(';', 1)[0].trim().toLowerCase() === 'application/json';
    let data = null;
    if (isJson) {
      try {
        data = await response.json();
      } catch {
        data = null;
      }
    }
    if (epoch !== sessionEpoch) return;
    if (!isMutation && (signal?.aborted || seq < minReadSeq)) {
      ignoredRead = true;
      return;
    }
    if (response.ok && data) {
      if (isMutation) {
        minReadSeq = ++requestSeq;
        if (removedWord) {
          pendingUndo = {
            spelling: removedWord.spelling,
            text: removedWord.text,
            kind: removedWord.kind,
            count: removedWord.count
          };
          writeSession(UNDO_KEY, JSON.stringify(pendingUndo));
        } else if (restored) {
          clearPendingUndo();
        }
        if (isStaleVersion(data)) {
          renderUndoBanner(lastData);
        } else {
          nextMessage = render(data);
        }
      } else {
        if (isStaleVersion(data)) {
          ignoredRead = true;
          return;
        }
        minReadSeq = Math.max(minReadSeq, seq);
        if (silent) {
          const pollFocus = captureFocus();
          nextMessage = render(data);
          if (pollFocus) restoreFocus(pollFocus);
        } else {
          nextMessage = render(data);
          if (wasDisconnected) {
            nextFocus = { type: 'id', id: 'refresh' };
            forceFocus = true;
          }
        }
      }
    } else {
      if (toggle) toggle.checked = !toggle.checked;
      nextMessage = formatError(response, data);
    }
  } catch {
    if (epoch !== sessionEpoch) return;
    if (!isMutation && (signal?.aborted || seq < minReadSeq)) {
      ignoredRead = true;
      return;
    }
    if (toggle) toggle.checked = !toggle.checked;
    nextMessage = '连接失败，请刷新核对状态。';
  } finally {
    if (epoch === sessionEpoch) {
      if (isMutation) activeMutations = Math.max(0, activeMutations - 1);
      if (control) {
        control.removeAttribute('aria-busy');
        if (control === run) syncRunButton(lastData);
        else if (control === auto) auto.disabled = lastData ? (!lastData.configured && !lastData.automatic) : false;
        else if (control === undoBtn) undoBtn.disabled = Boolean(lastData?.running);
        else if (control.isConnected) control.disabled = control.closest('#habits') ? Boolean(lastData?.running) : false;
      }
      if (!silent) {
        activeRequests = Math.max(0, activeRequests - 1);
        if (activeRequests === 0) activeStatusText = '';
        updateStatus();
        if (!ignoredRead) restoreFocus(nextFocus, forceFocus);
      }
      if (nextMessage !== null) message.textContent = nextMessage;
    }
  }
}

tokenInput.oninput = () => setTokenError(false);
login.onsubmit = event => {
  event.preventDefault();
  setTokenError(false);
  advanceSessionEpoch();
  stopPolling();
  lastData = null;
  activeRequests = 0;
  activeStatusText = '';
  resetPersistentControls();
  token = tokenInput.value.trim();
  login.reset();
  request('', undefined, { control: connect, statusText: '正在连接…' });
};
auto.onchange = () => request('/settings', { enabled: auto.checked }, {
  control: auto,
  toggle: auto,
  statusText: '正在保存自动总结设置…'
});
run.onclick = () => request('/run', {}, { control: run, statusText: '正在启动总结…' });
refresh.onclick = () => request('', undefined, { control: refresh, statusText: '正在刷新…' });
undoBtn.onclick = () => {
  if (!pendingUndo) return;
  request('/restore', pendingUndo, { control: undoBtn, statusText: '正在恢复强化词…', restored: true });
};
find('#logout').onclick = logout;

if (token) {
  request('', undefined, { control: connect, statusText: '正在恢复会话…' });
}
