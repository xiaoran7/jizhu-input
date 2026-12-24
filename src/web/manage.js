const find = selector => document.querySelector(selector);
const login = find('#login');
const auto = find('#auto');
const run = find('#run');
const message = find('#message');
let token = '';

function connected(ready) {
  login.hidden = ready;
  for (const selector of ['nav', '#actions', '#dashboard']) find(selector).hidden = !ready;
}

function logout() {
  token = '';
  login.reset();
  message.textContent = '';
  connected(false);
  for (const selector of ['#summary', '#date', '#devices', '#habits']) find(selector).replaceChildren();
  find('#token').focus();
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
  for (const item of items) {
    const row = body.insertRow();
    for (const value of cells(item)) row.insertCell().append(value);
  }
}

function render(data) {
  connected(true);
  auto.checked = data.automatic;
  auto.disabled = !data.configured && !data.automatic;
  run.disabled = !data.configured || data.running;
  run.textContent = data.running ? '正在总结…' : '立即总结';
  find('#summary').textContent = data.summary || 'AI 会从近 30 天重复确认的中英文词中挑选强化词。';
  find('#date').textContent = data.generated_ms ? date(data.generated_ms) : '';
  message.textContent = data.configured ? data.error : '请在服务端设置 JIZHU_DREAM_URL 和 JIZHU_DREAM_MODEL。';
  rows('#habits', data.habits, 4, '总结后，强化词会在设备下次同步时生效。', word => {
    const remove = document.createElement('button');
    remove.textContent = '移除';
    remove.setAttribute('aria-label', '移除 ' + word.text);
    remove.onclick = () => request('/remove', { spelling: word.spelling, text: word.text });
    return [word.spelling, word.text, word.count, remove];
  });
  rows('#devices', data.devices, 3, '在手机或 Windows 中填写本站地址和令牌，开启选词同步或梦游。', device => {
    const toggle = document.createElement('input');
    toggle.type = 'checkbox';
    toggle.setAttribute('role', 'switch');
    toggle.setAttribute('aria-label', device.device_id + ' 接收强化词');
    toggle.checked = !!device.enabled;
    toggle.onchange = () => request('/settings', { device_id: device.device_id, enabled: toggle.checked }, toggle);
    return [deviceLabel(device.device_id), date(device.last_seen_ms), toggle];
  });
}

async function request(path = '', body, toggle) {
  const busy = path === '/run';
  document.body.inert = true;
  if (busy) run.textContent = '正在总结…';
  message.textContent = '';
  try {
    const response = await fetch('/v1/input/dream' + path, {
      method: body ? 'POST' : 'GET',
      headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
      body: JSON.stringify(body)
    });
    if (response.status === 401) {
      logout();
      message.textContent = '令牌无效，请重新输入。';
      return;
    }
    const data = await response.json();
    if (response.ok) render(data);
    else {
      if (toggle) toggle.checked = !toggle.checked;
      message.textContent = data.error;
    }
  } catch {
    if (toggle) toggle.checked = !toggle.checked;
    message.textContent = '连接失败，请刷新核对状态。';
  } finally {
    if (busy) run.textContent = '立即总结';
    document.body.inert = false;
  }
}

login.onsubmit = event => {
  event.preventDefault();
  token = find('#token').value.trim();
  login.reset();
  request();
};
auto.onchange = () => request('/settings', { enabled: auto.checked }, auto);
run.onclick = () => request('/run', {});
find('#refresh').onclick = () => request();
find('#logout').onclick = logout;
