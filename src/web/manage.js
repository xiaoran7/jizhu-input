const find = selector => document.querySelector(selector);
const login = find('#login');
const tokenInput = find('#token');
const dashboard = find('#dashboard');
const auto = find('#auto');
const run = find('#run');
const message = find('#message');
let token = '';
let pending = false;
let sessionGeneration = 0;
let activeController = null;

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
  } else if (target?.type === 'habit') {
    const buttons = [...find('#habits').querySelectorAll('button[data-habit-index]')];
    candidate = buttons.length ? buttons[Math.min(target.index, buttons.length - 1)] : find('#habits-heading');
  } else if (target?.type === 'id') {
    candidate = find('#' + target.id);
    if (target.id === 'run' && !canFocus(candidate)) {
      candidate = canFocus(auto) ? auto : find('#refresh');
    }
  }
  if (!canFocus(candidate)) {
    candidate = login.hidden ? find('#refresh') : tokenInput;
  }
  if (canFocus(candidate)) candidate.focus();
}

function logout() {
  sessionGeneration += 1;
  if (activeController) {
    activeController.abort();
    activeController = null;
  }
  pending = false;
  login.removeAttribute('aria-busy');
  dashboard.removeAttribute('aria-busy');
  run.textContent = '立即总结';
  token = '';
  login.reset();
  setTokenError(false);
  message.textContent = '';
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

function render(data, removed = null) {
  connected(true);
  auto.checked = data.automatic;
  auto.disabled = !data.configured && !data.automatic;
  run.disabled = !data.configured || data.running;
  run.textContent = data.running ? '正在总结…' : '立即总结';
  find('#summary').textContent = data.summary || 'AI 会从近 30 天重复确认的中英文词中挑选强化词。';
  find('#date').textContent = data.generated_ms ? date(data.generated_ms) : '';
  rows('#habits', data.habits, 4, '总结后，强化词会在设备下次同步时生效。', (word, index) => {
    const remove = document.createElement('button');
    remove.textContent = '移除';
    remove.dataset.habitIndex = String(index);
    remove.setAttribute('aria-label', '移除 ' + word.text);
    remove.onclick = () => request('/remove', { spelling: word.spelling, text: word.text });
    return [word.spelling, word.text, word.count, remove];
  });
  rows('#devices', data.devices, 3, '在手机或 Windows 中填写本站地址和令牌，开启选词同步或梦游。', device => {
    const toggle = document.createElement('input');
    toggle.type = 'checkbox';
    toggle.dataset.deviceId = device.device_id;
    toggle.setAttribute('role', 'switch');
    toggle.setAttribute('aria-label', device.device_id + ' 接收强化词');
    toggle.checked = !!device.enabled;
    toggle.onchange = () => request('/settings', { device_id: device.device_id, enabled: toggle.checked }, toggle);
    return [deviceLabel(device.device_id), date(device.last_seen_ms), toggle];
  });
  if (removed) return '已移除强化词 ' + removed.text + '。';
  return data.configured ? (data.error || '') : '请在服务端设置 JIZHU_DREAM_URL 和 JIZHU_DREAM_MODEL。';
}

async function request(path = '', body, toggle) {
  if (pending) {
    if (toggle) toggle.checked = !toggle.checked;
    return;
  }
  const reqGen = sessionGeneration;
  const controller = typeof AbortController === 'function' ? new AbortController() : null;
  const wasDisconnected = !login.hidden;
  const focusTarget = captureFocus();
  const busy = path === '/run';
  const section = login.hidden ? dashboard : login;
  pending = true;
  activeController = controller;
  section.setAttribute('aria-busy', 'true');
  if (busy) run.textContent = '正在总结…';
  message.textContent = '';
  let statusMessage = '';
  let nextFocus = focusTarget;
  let forceFocus = false;
  let rendered = false;
  try {
    const options = {
      method: body ? 'POST' : 'GET',
      headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
      body: JSON.stringify(body)
    };
    if (controller) options.signal = controller.signal;
    const response = await fetch('/v1/input/dream' + path, options);
    if (reqGen !== sessionGeneration) return;
    if (response.status === 401) {
      logout();
      setTokenError(true);
      tokenInput.focus();
      message.textContent = '令牌无效，请重新输入。';
      return;
    }
    const data = await response.json();
    if (reqGen !== sessionGeneration) return;
    if (response.ok) {
      rendered = true;
      statusMessage = render(data, path === '/remove' ? body : null);
      if (wasDisconnected) {
        nextFocus = { type: 'id', id: 'refresh' };
        forceFocus = true;
      }
    } else {
      if (toggle) toggle.checked = !toggle.checked;
      statusMessage = data.error || (toggle ? '开关更新失败，已恢复原状态。' : '操作失败，请重试。');
    }
  } catch {
    if (reqGen !== sessionGeneration) return;
    if (toggle) toggle.checked = !toggle.checked;
    statusMessage = '连接失败，请刷新核对状态。';
  } finally {
    if (reqGen !== sessionGeneration) return;
    if (activeController === controller) activeController = null;
    if (busy && !rendered) run.textContent = '立即总结';
    section.removeAttribute('aria-busy');
    pending = false;
    restoreFocus(nextFocus, forceFocus);
    message.textContent = statusMessage;
  }
}

tokenInput.oninput = () => setTokenError(false);
login.onsubmit = event => {
  event.preventDefault();
  setTokenError(false);
  token = tokenInput.value.trim();
  login.reset();
  request();
};
auto.onchange = () => request('/settings', { enabled: auto.checked }, auto);
run.onclick = () => request('/run', {});
find('#refresh').onclick = () => request();
find('#logout').onclick = logout;
