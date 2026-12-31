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
const errorBanner = find('#error-banner');
const errorBannerText = find('#error-banner-text');
const errorBannerTime = find('#error-banner-time');
const retryRun = find('#retry-run');
const attemptDate = find('#attempt-date');
const removedSection = find('#removed-section');
const removedToggle = find('#removed-toggle');
const removedArrow = find('#removed-arrow');
const removedHeadingText = find('#removed-heading-text');
const removedPanel = find('#removed-panel');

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
let completedStatusText = '';
let sessionEpoch = 0;
let requestSeq = 0;
let minReadSeq = 0;
let activeMutations = 0;
let editingDeviceId = null;
let editingDeviceValue = '';
let editingDeviceError = false;
let confirmRemoveDeviceId = null;
let removedExpanded = false;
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
  for (const control of [connect, refresh, auto, undoBtn, retryRun]) {
    control.disabled = false;
    control.removeAttribute('aria-busy');
  }
}

function connected(ready) {
  login.hidden = ready;
  for (const selector of ['nav', '#actions', '#dashboard']) find(selector).hidden = !ready;
}

function setFieldError(input, invalid, errorId = 'message') {
  if (!input) return;
  if (invalid) {
    input.setAttribute('aria-invalid', 'true');
    input.setAttribute('aria-describedby', errorId);
  } else {
    input.removeAttribute('aria-invalid');
    input.removeAttribute('aria-describedby');
  }
}

function canFocus(element) {
  return !!element && element.isConnected && !element.disabled && !element.closest('[hidden]');
}

function captureFocus() {
  const active = document.activeElement;
  if (!active || active === document.body || active === document.documentElement) return null;
  if (active.dataset?.deviceId !== undefined) {
    const deviceId = active.dataset.deviceId;
    const index = lastData?.devices ? lastData.devices.findIndex(item => item.device_id === deviceId) : -1;
    return {
      type: 'device',
      deviceId,
      action: active.dataset.deviceAction || 'switch',
      index
    };
  }
  if (active.dataset?.habitIndex !== undefined) return { type: 'habit', index: Number(active.dataset.habitIndex) };
  if (active.dataset?.removedIndex !== undefined) return { type: 'removed', index: Number(active.dataset.removedIndex) };
  if (active.id) return { type: 'id', id: active.id };
  return null;
}

function findDeviceControl(deviceId, action) {
  const devicesEl = find('#devices');
  if (action === 'switch') {
    return [...devicesEl.querySelectorAll('input[role="switch"]')]
      .find(input => input.dataset.deviceId === deviceId) || null;
  }
  const controls = [...devicesEl.querySelectorAll('[data-device-id]')];
  return controls.find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === action)
    || controls.find(el => el.dataset.deviceId === deviceId && el.dataset.deviceAction === 'rename')
    || [...devicesEl.querySelectorAll('input[role="switch"]')].find(input => input.dataset.deviceId === deviceId)
    || null;
}

function restoreFocus(target, force = false) {
  const active = document.activeElement;
  if (!force && active && active !== document.body && active !== document.documentElement && canFocus(active)) return;
  let candidate = null;
  if (target?.type === 'device') {
    candidate = findDeviceControl(target.deviceId, target.action || 'switch');
    if (!canFocus(candidate)) {
      const devicesEl = find('#devices');
      const remaining = [...devicesEl.querySelectorAll('[data-device-id]')]
        .filter(el => el.dataset.deviceAction === 'remove');
      if (remaining.length && Number.isInteger(target.index) && target.index >= 0) {
        candidate = remaining[Math.min(target.index, remaining.length - 1)];
      } else {
        candidate = find('#devices-heading');
      }
    }
    if (!canFocus(candidate)) candidate = find('#devices-heading');
  } else if (target?.type === 'habit') {
    const buttons = [...find('#habits').querySelectorAll('button[data-habit-index]')];
    candidate = buttons.length ? buttons[Math.min(target.index, buttons.length - 1)] : find('#habits-heading');
    if (!canFocus(candidate)) candidate = find('#habits-heading');
  } else if (target?.type === 'removed') {
    const buttons = [...find('#removed-habits').querySelectorAll('button[data-removed-index]')];
    if (buttons.length) {
      candidate = buttons[Math.min(target.index, buttons.length - 1)];
    } else {
      const habitButtons = [...find('#habits').querySelectorAll('button[data-habit-index]')];
      candidate = habitButtons.length ? habitButtons[0] : find('#habits-heading');
    }
    if (!canFocus(candidate)) {
      candidate = canFocus(removedToggle) ? removedToggle : find('#habits-heading');
    }
  } else if (target?.type === 'id') {
    candidate = find('#' + target.id);
    if ((target.id === 'run' || target.id === 'retry-run') && !canFocus(candidate)) {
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
  retryRun.disabled = !configured || running;
  retryRun.setAttribute('aria-busy', running ? 'true' : 'false');
}

function syncRemovedToggle() {
  removedToggle.setAttribute('aria-expanded', String(removedExpanded));
  removedPanel.hidden = !removedExpanded;
  removedArrow.textContent = removedExpanded ? '▾' : '▸';
}

function updateStatus() {
  const text = activeStatusText
    || completedStatusText
    || (lastData?.running ? '正在后台总结强化词，页面可继续浏览，完成后将自动更新…' : '');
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
    if (!token || pollInFlight || activeMutations > 0 || editingDeviceId) return;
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
  completedStatusText = '';
  editingDeviceId = null;
  editingDeviceValue = '';
  editingDeviceError = false;
  confirmRemoveDeviceId = null;
  removedExpanded = false;
  removeSession(TOKEN_KEY);
  clearPendingUndo();
  resetPersistentControls();
  login.reset();
  setFieldError(tokenInput, false);
  message.textContent = '';
  errorBanner.hidden = true;
  errorBannerText.textContent = '';
  errorBannerTime.textContent = '';
  errorBannerTime.hidden = true;
  attemptDate.textContent = '';
  attemptDate.hidden = true;
  removedSection.hidden = true;
  syncRemovedToggle();
  updateStatus();
  syncRunButton(null);
  connected(false);
  for (const selector of ['#summary', '#date', '#devices', '#habits', '#removed-habits']) find(selector).replaceChildren();
  tokenInput.focus();
}

function date(ms) {
  return new Date(ms).toLocaleString('sv-SE', { dateStyle: 'short', timeStyle: 'short' });
}

function resolveDevicePlatform(device) {
  const stored = typeof device?.platform === 'string' ? device.platform.trim().toLowerCase() : '';
  if (stored === 'windows') return 'windows';
  if (stored === 'android') return 'android';
  if (stored) return 'generic';
  const id = String(device?.device_id ?? '');
  if (/^windows-/i.test(id)) return 'windows';
  if (/^android-|^[\da-f]{8}-[\da-f]{4}-[\da-f]{4}-[\da-f]{4}-[\da-f]{12}$/i.test(id)) return 'android';
  return 'generic';
}

function formatDefaultDeviceName(device) {
  const platform = resolveDevicePlatform(device);
  const id = String(device?.device_id ?? '');
  const cleaned = id.replace(/^(windows|android)-/i, '').replace(/[{}]/g, '');
  const suffix = cleaned.slice(-6);
  const prefix = platform === 'windows' ? 'Windows' : platform === 'android' ? 'Android' : '设备';
  return suffix ? prefix + ' · ' + suffix : id;
}

function formatDeviceName(device) {
  if (typeof device?.display_name === 'string' && device.display_name.trim()) {
    return device.display_name.trim();
  }
  return formatDefaultDeviceName(device);
}

function platformIconSvg(platform) {
  const shape = platform === 'windows'
    ? '<rect x="1" y="3" width="22" height="15" rx="2"/><path d="M12 18v4m-5 0h10"/>'
    : platform === 'android'
      ? '<rect x="6" y="1" width="12" height="22" rx="2"/><path d="M11 20h2"/>'
      : '<rect x="3" y="4" width="18" height="16" rx="2"/><path d="M8 10h8M8 14h5"/>';
  return '<svg aria-hidden="true" data-platform="' + platform + '" viewBox="0 0 24 24">' + shape + '</svg>';
}

function deviceLabel(device, isEditing, onSubmitRename, onCancelRename) {
  const platform = resolveDevicePlatform(device);
  const displayName = formatDeviceName(device);
  const label = document.createElement('span');
  label.className = 'device';
  label.title = device.device_id;
  label.innerHTML = platformIconSvg(platform);
  if (isEditing) {
    const form = document.createElement('form');
    form.className = 'device-rename-form';
    const input = document.createElement('input');
    input.type = 'text';
    input.className = 'device-name-input';
    input.value = editingDeviceValue;
    input.setAttribute('maxlength', '64');
    input.setAttribute('placeholder', '留空恢复默认名称');
    input.setAttribute('aria-label', '设备名称（' + displayName + '）');
    input.dataset.deviceId = device.device_id;
    input.dataset.deviceAction = 'rename-input';
    setFieldError(input, editingDeviceError);
    input.oninput = () => {
      editingDeviceValue = input.value;
      if (editingDeviceError) {
        editingDeviceError = false;
        setFieldError(input, false);
      }
    };
    input.onkeydown = event => {
      if (event.key === 'Escape' && !event.isComposing) {
        event.preventDefault?.();
        onCancelRename();
      }
    };
    form.onsubmit = event => {
      event.preventDefault();
      onSubmitRename();
    };
    form.append(input);
    label.append(form);
    return label;
  }
  const text = document.createElement('span');
  text.className = 'device-text';
  text.textContent = displayName;
  label.append(text);
  return label;
}

function rows(selector, items, columns, empty, cells, labels = null) {
  const body = find(selector);
  body.replaceChildren();
  if (!items.length) {
    const row = body.insertRow();
    const cell = row.insertCell();
    if (labels) {
      row.setAttribute('role', 'row');
      cell.setAttribute('role', 'cell');
    }
    cell.colSpan = columns;
    cell.textContent = empty;
  }
  items.forEach((item, index) => {
    const row = body.insertRow();
    if (labels) row.setAttribute('role', 'row');
    const values = cells(item, index);
    for (let cellIndex = 0; cellIndex < values.length; cellIndex++) {
      const cell = row.insertCell();
      if (labels) {
        cell.setAttribute('role', 'cell');
        if (labels[cellIndex]) cell.setAttribute('data-label', labels[cellIndex]);
      }
      cell.append(values[cellIndex]);
    }
  });
}

function render(data) {
  lastData = data;
  writeSession(TOKEN_KEY, token);
  connected(true);
  auto.checked = data.automatic;
  auto.disabled = !data.configured && !data.automatic;
  syncRunButton(data);
  const hasError = typeof data.error === 'string' && data.error.trim().length > 0;
  errorBanner.hidden = !hasError;
  errorBannerText.textContent = hasError ? data.error : '';
  if (hasError && data.attempted_ms) {
    errorBannerTime.textContent = '最近尝试：' + date(data.attempted_ms);
    errorBannerTime.hidden = false;
  } else {
    errorBannerTime.textContent = '';
    errorBannerTime.hidden = true;
  }
  find('#summary').textContent = data.summary || 'AI 会从近 30 天重复确认的中英文词中挑选强化词。';
  find('#date').textContent = data.generated_ms ? '上次成功：' + date(data.generated_ms) : '';
  const showAttemptInSummary = !hasError && Boolean(data.attempted_ms) && (!data.generated_ms || data.attempted_ms > data.generated_ms);
  attemptDate.hidden = !showAttemptInSummary;
  attemptDate.textContent = showAttemptInSummary ? '最近尝试：' + date(data.attempted_ms) : '';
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
  const removedHabits = Array.isArray(data.removed_habits) ? data.removed_habits : [];
  removedSection.hidden = removedHabits.length === 0;
  removedHeadingText.textContent = `已移除的强化词 (${removedHabits.length})`;
  syncRemovedToggle();
  rows('#removed-habits', removedHabits, 4, '暂无已移除的强化词。', (word, index) => {
    const restoreBtn = document.createElement('button');
    restoreBtn.type = 'button';
    restoreBtn.textContent = '恢复';
    restoreBtn.dataset.removedIndex = String(index);
    restoreBtn.disabled = Boolean(data.running);
    restoreBtn.setAttribute('aria-label', '恢复 ' + word.text);
    restoreBtn.onclick = () => request('/restore', { spelling: word.spelling, text: word.text }, {
      control: restoreBtn,
      statusText: '正在恢复强化词…'
    });
    return [word.spelling, word.text, word.removed_ms ? date(word.removed_ms) : '—', restoreBtn];
  });
  renderUndoBanner(data);
  if (editingDeviceId && !data.devices.some(device => device.device_id === editingDeviceId)) {
    editingDeviceId = null;
    editingDeviceValue = '';
    editingDeviceError = false;
  }
  if (confirmRemoveDeviceId && !data.devices.some(device => device.device_id === confirmRemoveDeviceId)) {
    confirmRemoveDeviceId = null;
  }
  rows('#devices', data.devices, 4, '在手机或 Windows 中填写本站地址和令牌，开启选词同步或梦游。', device => {
    const displayName = formatDeviceName(device);
    const isEditing = editingDeviceId === device.device_id;
    const isConfirmingRemove = confirmRemoveDeviceId === device.device_id;

    const submitRename = () => {
      const control = findDeviceControl(device.device_id, 'rename-save');
      if (control.disabled) return;
      editingDeviceError = false;
      setFieldError(findDeviceControl(device.device_id, 'rename-input'), false);
      const trimmed = editingDeviceValue.trim();
      request('/devices/rename', { device_id: device.device_id, display_name: trimmed || null }, {
        control,
        statusText: '正在保存设备名称…',
        successStatusText: '已保存设备名称。',
        onSuccess() {
          editingDeviceId = null;
          editingDeviceValue = '';
          editingDeviceError = false;
        },
        onError() {
          if (editingDeviceId !== device.device_id) return;
          editingDeviceError = true;
          setFieldError(findDeviceControl(device.device_id, 'rename-input'), true);
        },
        focusAfterSuccess: { type: 'device', deviceId: device.device_id, action: 'rename' },
        focusAfterError: { type: 'device', deviceId: device.device_id, action: 'rename-input' }
      });
    };

    const cancelRename = () => {
      editingDeviceId = null;
      editingDeviceValue = '';
      editingDeviceError = false;
      render(lastData);
      restoreFocus({ type: 'device', deviceId: device.device_id, action: 'rename' }, true);
    };

    const toggle = document.createElement('input');
    toggle.type = 'checkbox';
    toggle.dataset.deviceId = device.device_id;
    toggle.dataset.deviceAction = 'switch';
    toggle.setAttribute('role', 'switch');
    toggle.setAttribute('aria-label', displayName + ' 接收强化词');
    toggle.checked = !!device.enabled;
    toggle.onchange = () => request('/settings', { device_id: device.device_id, enabled: toggle.checked }, {
      control: toggle,
      toggle,
      statusText: '正在保存设备设置…'
    });

    const actions = document.createElement('div');
    actions.className = 'device-actions';
    if (isEditing) {
      const saveBtn = document.createElement('button');
      saveBtn.type = 'button';
      saveBtn.textContent = '保存';
      saveBtn.dataset.deviceId = device.device_id;
      saveBtn.dataset.deviceAction = 'rename-save';
      saveBtn.setAttribute('aria-label', '保存 ' + displayName + ' 名称');
      saveBtn.onclick = submitRename;

      const cancelBtn = document.createElement('button');
      cancelBtn.type = 'button';
      cancelBtn.textContent = '取消';
      cancelBtn.dataset.deviceId = device.device_id;
      cancelBtn.dataset.deviceAction = 'rename-cancel';
      cancelBtn.setAttribute('aria-label', '取消重命名 ' + displayName);
      cancelBtn.onclick = cancelRename;
      actions.append(saveBtn, cancelBtn);
    } else if (isConfirmingRemove) {
      const warning = document.createElement('small');
      warning.textContent = '移除不撤销访问权限，重连后将默认接收强化词。';
      const confirmBtn = document.createElement('button');
      confirmBtn.type = 'button';
      confirmBtn.className = 'danger';
      confirmBtn.textContent = '确认移除';
      confirmBtn.dataset.deviceId = device.device_id;
      confirmBtn.dataset.deviceAction = 'remove-confirm';
      confirmBtn.setAttribute('aria-label', '确认移除设备 ' + displayName + '。' + warning.textContent);
      confirmBtn.onclick = () => request('/devices/remove', { device_id: device.device_id }, {
        control: confirmBtn,
        statusText: '正在移除设备…',
        successStatusText: '已移除设备。',
        onSuccess() {
          confirmRemoveDeviceId = null;
        }
      });

      const cancelBtn = document.createElement('button');
      cancelBtn.type = 'button';
      cancelBtn.textContent = '取消';
      cancelBtn.dataset.deviceId = device.device_id;
      cancelBtn.dataset.deviceAction = 'remove-cancel';
      cancelBtn.setAttribute('aria-label', '取消移除设备 ' + displayName);
      cancelBtn.onclick = () => {
        confirmRemoveDeviceId = null;
        render(lastData);
        restoreFocus({ type: 'device', deviceId: device.device_id, action: 'remove' }, true);
      };
      actions.append(warning, confirmBtn, cancelBtn);
    } else {
      const renameBtn = document.createElement('button');
      renameBtn.type = 'button';
      renameBtn.textContent = '重命名';
      renameBtn.dataset.deviceId = device.device_id;
      renameBtn.dataset.deviceAction = 'rename';
      renameBtn.setAttribute('aria-label', '重命名 ' + displayName);
      renameBtn.onclick = () => {
        abortInFlightReads();
        confirmRemoveDeviceId = null;
        editingDeviceId = device.device_id;
        editingDeviceValue = typeof device.display_name === 'string' ? device.display_name : '';
        editingDeviceError = false;
        render(lastData);
        restoreFocus({ type: 'device', deviceId: device.device_id, action: 'rename-input' }, true);
      };

      const removeBtn = document.createElement('button');
      removeBtn.type = 'button';
      removeBtn.textContent = '移除';
      removeBtn.dataset.deviceId = device.device_id;
      removeBtn.dataset.deviceAction = 'remove';
      removeBtn.setAttribute('aria-label', '移除设备 ' + displayName);
      removeBtn.onclick = () => {
        editingDeviceId = null;
        editingDeviceValue = '';
        editingDeviceError = false;
        confirmRemoveDeviceId = device.device_id;
        render(lastData);
        restoreFocus({ type: 'device', deviceId: device.device_id, action: 'remove-confirm' }, true);
      };
      actions.append(renameBtn, removeBtn);
    }

    return [
      deviceLabel(device, isEditing, submitRename, cancelRename),
      date(device.last_seen_ms),
      toggle,
      actions
    ];
  }, ['设备', '最近联系', '接收强化词', '操作']);
  if (data.running) startPolling();
  else stopPolling();
  updateStatus();
  return data.configured
    ? ''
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
  const {
    control = null,
    toggle = null,
    statusText = '',
    successStatusText = '',
    silent = false,
    removedWord = null,
    restored = false,
    onSuccess = null,
    onError = null,
    focusAfterSuccess = null,
    focusAfterError = null
  } = options;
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
    completedStatusText = '';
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
      setFieldError(tokenInput, true);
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
      if (!silent && successStatusText) completedStatusText = successStatusText;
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
        if (onSuccess) onSuccess();
        if (focusAfterSuccess) {
          nextFocus = focusAfterSuccess;
          forceFocus = true;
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
      if (!silent) completedStatusText = '';
      if (toggle) toggle.checked = !toggle.checked;
      if (onError) onError();
      if (focusAfterError) {
        nextFocus = focusAfterError;
        forceFocus = true;
      }
      nextMessage = formatError(response, data);
    }
  } catch {
    if (epoch !== sessionEpoch) return;
    if (!isMutation && (signal?.aborted || seq < minReadSeq)) {
      ignoredRead = true;
      return;
    }
    if (!silent) completedStatusText = '';
    if (toggle) toggle.checked = !toggle.checked;
    if (onError) onError();
    if (focusAfterError) {
      nextFocus = focusAfterError;
      forceFocus = true;
    }
    nextMessage = '连接失败，请刷新核对状态。';
  } finally {
    if (epoch === sessionEpoch) {
      if (isMutation) activeMutations = Math.max(0, activeMutations - 1);
      if (control) {
        control.removeAttribute('aria-busy');
        if (control === run || control === retryRun) syncRunButton(lastData);
        else if (control === auto) auto.disabled = lastData ? (!lastData.configured && !lastData.automatic) : false;
        else if (control === undoBtn) undoBtn.disabled = Boolean(lastData?.running);
        else if (control.isConnected) {
          control.disabled = (control.closest('#habits') || control.closest('#removed-habits')) ? Boolean(lastData?.running) : false;
        }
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

tokenInput.oninput = () => setFieldError(tokenInput, false);
login.onsubmit = event => {
  event.preventDefault();
  setFieldError(tokenInput, false);
  advanceSessionEpoch();
  stopPolling();
  lastData = null;
  activeRequests = 0;
  activeStatusText = '';
  completedStatusText = '';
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
retryRun.onclick = () => request('/run', {}, { control: retryRun, statusText: '正在启动总结…' });
removedToggle.onclick = () => {
  removedExpanded = !removedExpanded;
  syncRemovedToggle();
};
refresh.onclick = () => request('', undefined, { control: refresh, statusText: '正在刷新…' });
undoBtn.onclick = () => {
  if (!pendingUndo) return;
  request('/restore', pendingUndo, { control: undoBtn, statusText: '正在恢复强化词…', restored: true });
};
find('#logout').onclick = logout;

if (token) {
  request('', undefined, { control: connect, statusText: '正在恢复会话…' });
}
