# 机杼输入 Jizhu Input

机杼是面向 Android 和 Windows 的个人输入法。两端共用拼音方案，选词保存在本机。自建服务提供输入记录、统计和训练样本接口，供用户授权的 Osmat 等客户端访问。

## v0.8.2

- [librime](https://github.com/rime/librime) 负责组句、候选分页与本地个人词典。[简体拼音词库](https://github.com/rime/rime-pinyin-simp) 补充机杼、Osmat 等项目词。Android 原生库来自 [fcitx5-android/prebuilt](https://github.com/fcitx5-android/prebuilt)。
- 依赖在构建时由 Node 24 和 curl 下载并校验 SHA-256，缓存于 `.deps/`。固定版本、模块归属见 [架构](docs/ARCHITECTURE.md) 和 [上游许可](input-core/THIRD_PARTY_NOTICES.txt)。
- 服务记录设备发生时间、服务接收时间、应用、模型及版本。语音流式文本、最终文本、纠正和训练样本可通过 HTTP 读写。
- Android 和 Windows 使用 [Vosk](https://github.com/alphacep/vosk-api) 与[中文小模型](https://alphacephei.com/vosk/models) 离线听写。Windows 用 [nlohmann/json](https://github.com/nlohmann/json) 解析实时结果、事件与上传回执。
- 增加 /v1/osmat/manifest 和 /v1/osmat/overview，Osmat 可以通过用户授权的令牌读取能力清单、统计和模型/训练集元数据。

## 构建配置

- Android 版本名、Windows 语音客户端版本和服务端版本读取 [package.json](package.json)。Android 的 `versionCode` 在 `android-ime/app/build.gradle` 中管理。
- [依赖清单](input-core/dependencies.json) 指定下载源、Vosk 模型和 SDK 版本及文件校验值。切换下载镜像只需调整 `sources`。升级依赖时同步核对文件名、SHA-256 和上游许可。
- [英文词表](input-core/english.json) 与 [拼音补充词典](input-core/rime/jizhu.dict.yaml) 由两端共用，编辑后重新构建。个人词典和输入记录保存在设备上。

## 中英混输与选词

中文模式直接打字。输入 `hello` 后按空格得到带空格的英文，点词或按 Windows 数字键只提交单词。连续输入 `this is a test` 时，每次按空格确认一个英文单词。连写 `helloworld` 或 `HelloChina` 可保留原文。单独输入 `he` 首选"和"，刚选过英文单词时优先保留 `he`。连续两次为 `you` 选"有"后，下次开头输入 `you` 会把"有"排在英文前面。输入 `thank you` 时英文仍在首位。输入 `nihaohello` 可选"你好hello"，`helloZhongguo` 可选"hello中国"，`woaiAIzhushou` 可选"我爱AI助手"。常用英文词、大小写和拼音分段用于排序，生词、缩写和多义拼写仍可能排错。

Windows 组词时单独轻按左或右 Shift，松开就按原样写入整串字母。例如输入 `wdeshijie` 后轻按 Shift，得到 `wdeshijie`。按住 Shift 配合字母输入大写，回车也可保留原文。Android 可点"中"切换纯英文。

两端每页最多 9 个词。Windows 按 ↑ / ↓ 选词，空格确认，← / → 移动拼音光标，Delete 删除右边的字母。翻页可点箭头、在候选窗上滚动、按 PageUp / PageDown 或 `-` / `=`。Android 翻页和取消按钮固定在候选栏右侧。选中短词后可继续选下一段。光标停在末尾时退格撤回分段，移到中间时退格删除左侧字母。移动光标时保留当前分段的整页候选。

第一次输入也可以纠错。比如 `tuuceng` 首选"图层"，`nihaoshiijie` 首选"你好世界"。提示中的拼写是本次建议，按回车仍可保留原文。把相邻字母打反时，例如 `tucneg`，可选标有"纠错 tuceng"的"图层"。输入 `nihaos` 时选择"你好"，保留 `s` 继续拼下一段。直接按逗号或句号会把所选段、余下的首选词和标点一起写入。

确认"机杼"后再打 `jizhi`，可在"机制"旁选标有"纠错 jizhu"的"机杼"。分别确认过"你好"和"你好世界"后，再打 `nihao` 仍能看到"你好世界"和对应的补全提示。继续输入会重算，Windows 按 Esc、Android 点 × 清空本次组合。个人排序依据本机最近的确认选词。

## Android

需要 JDK 21、Android SDK 37、NDK 28.2.13676358 与 CMake 3.22.1。支持 Android 8.0 及以上的 ARM64 和 x86_64 设备。

```powershell
cd android-ime
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

打开"机杼输入"，点"启用键盘"进入系统设置。启用后返回，点"切换输入法"选择机杼。顶部绿点表示已选中。词库加载时可以先打字、退格或取消。加载完成后出现拼音候选。加载期间点空格会直接写入原文和空格。在"键盘试打"输入 `nihaoshijie`，按空格选浅金底的首词。横滑候选栏查看同页的词，点击分段选词。要改中间的字母，在空格键上左右滑动，看到拼音里的光标后松手，再退格或补字母。轻点 Shift 输入一个大写字母，长按锁定大写，再点解除。长按退格连续删除。组词时点"原文"直接写入字母，移动文本框光标会取消旧候选。

点"123"切到数字和符号，点"#+="查看第二页，点"ABC"回到字母键。切层保留当前拼音，点数字或符号会把首选词和按键内容一起写入。中文模式的两页符号可直接输入"（）：；？！"和引号、顿号、书名号等。选词结束后逗号和句号回到中文，数字后保留小数点。直接用标点确认当前英文词时用半角，例如 `test.`。密码和数字类字段走直接输入；网址和邮箱字段默认英文，点"英"可在当前输入框切回中文而不改全局中英文偏好；启用禁用个性化学习或未知文本变体的文本框使用无用户词典方案（`jizhu_private`），保持中文拼音和离线听写，工具栏显示无痕状态，不读写本机个人词典和选词历史、不读改稿历史也不上传。

### 听写与改稿

在设置页点"允许使用麦克风"。进入普通文本框，点键盘上方的"听写"，看到"正在听…"后开始说话。点"说完了"或录满 90 秒后，点草稿中的文字定位光标，用键盘改字。点"确认上屏"才写入应用。切换输入框或点"取消"会丢弃这次听写。

"常用改法"会调出本机同一应用中确认过的相近句子，点"还原原文"可以撤销。麦克风音频在内存中处理，流式预览只在当前键盘显示。确认后记录最终识别文本、改稿、发生时间和模型版本。当前学习方式为纠错候选排序，训练接口生成带权文本对，声学模型采用随包版本。

### 同步

"同步拼音选词"和"同步听写和纠错"默认关闭。点开关旁的问号查看同步内容。保存后，新确认的对应记录进入当前地址的待传队列。远程使用 HTTPS，模拟器可执行 `adb reverse tcp:4393 tcp:4393` 后填 `http://127.0.0.1:4393`。修改地址会清空令牌。旧版 NDJSON 留在设备私有目录。

断网、超时、HTTP 408、429 或 5xx 时，进程内依次等待 2、6、30、120 秒，之后每 120 秒再试。进程退出后，下一次打开设置或启动键盘时从本机 SQLite 恢复。鉴权失败、冲突或回执异常会暂停自动补传，修正后点"保存设置"重试。关闭某类同步并保存后，该类记录留在原地址的队列中。

## Windows

Windows x64 需要 Node 24、MSYS2 UCRT64 的 g++、curl.exe、tar.exe 和 PowerShell。一次构建会生成输入法 DLL 和同目录下的 `voice/` 语音程序。

```powershell
powershell -ExecutionPolicy Bypass -File .\windows-tsf\build.ps1 -Test
```

启用机杼后，在明确提供普通输入范围的文本框按 **Ctrl+Alt+J**，等候选窗出现 "正在听…" 再说话。按 Enter 停止，左右移动光标、用拼音改稿，再按 Enter 上屏。Esc 或切换输入框取消本次听写。输入范围缺失、未知或含敏感类型时，拼音和听写都交还宿主处理。[Windows 安装与验收](windows-tsf/README.md)

默认记录留在本机。为宿主应用配置 `JIZHU_VOICE_SERVER` 和 `JIZHU_API_TOKEN` 后，新确认的听写自动同步，失败后按原地址补传。也可以在终端使用同一语音程序。[语音设置与补传](windows-voice/README.md)

```powershell
.\windows-tsf\build\voice\jizhu-voice.exe --microphone
```

## 启动

需要 Node.js 24 或更新版本。

```powershell
npm test
npm run check
npm start
```

默认监听 `127.0.0.1:4393`。可以通过 `JIZHU_HOST`、`JIZHU_PORT` 和 `JIZHU_DATA_DIR` 修改。对外监听必须设置 `JIZHU_API_TOKEN`。启用令牌后除健康检查外，每个请求都需携带 `Authorization: Bearer <令牌>`。反向代理到回环地址时也要配置令牌，TLS 在代理端终止。

## API

所有 `POST` 接口均要求请求头包含 `Content-Type: application/json`（可带 `charset=utf-8` 等参数），否则返回 `415`。

### 健康检查

```http
GET /health
```

### 写入输入事件

```http
POST /v1/input/events
Content-Type: application/json

{
  "event_type": "candidate_accepted",
  "device_id": "android-01",
  "app_id": "com.example.editor",
  "language": "zh-CN",
  "occurred_at": "2026-12-20T12:30:15.220Z",
  "timezone": "America/Los_Angeles",
  "model_id": "librime",
  "model_version": "default",
  "payload": {
    "input": "jizhu",
    "candidate": "机杼"
  }
}
```

客户端应为每个事件生成稳定的 `event_id`。相同 `event_id` 和相同内容重复提交时，服务端返回 `200` 并复用原事件。相同 `event_id` 提交不同内容时返回 `409`。

### 查询输入事件

```http
GET /v1/input/events?from=2026-12-01T00:00:00.000Z&to=2026-12-21T00:00:00.000Z&device_id=android-01&limit=50
```

### 创建语音会话

```http
POST /v1/input/voice-sessions
Content-Type: application/json

{
  "session_id": "voice-01",
  "device_id": "android-01",
  "app_id": "com.example.editor",
  "language": "zh-CN",
  "started_at": "2026-12-20T12:30:15.220Z",
  "model_id": "paraformer-zh-streaming",
  "model_version": "2026.12.20.1"
}
```

### 写入语音事件

```http
POST /v1/input/voice-sessions/voice-01/events
Content-Type: application/json

{
  "event_type": "user_correction",
  "occurred_at": "2026-12-20T12:30:20.220Z",
  "streaming_text": "今天下午开会记得带资料",
  "final_text": "今天下午开会，记得带资料。",
  "corrected_text": "今天下午开会，记得带项目资料。"
}
```

### 查询语音会话

```http
GET /v1/input/voice-sessions/voice-01
GET /v1/input/voice-sessions/voice-01/events?limit=200
```

### 生成训练样本

```http
POST /v1/input/training/samples
Content-Type: application/json

{
  "dataset_version": "voice-corrections-2026-12-v1",
  "as_of": "2026-12-20T13:00:00.000Z",
  "half_life_days": 45
}
```

同一版本固定截止时间和半衰期。重复生成时可省略这两个参数，迟到的纠错按发生时间补入。参数变更或旧样本缺少权重元数据时，请使用新版本。

### 查询训练样本

```http
GET /v1/input/training/samples?dataset_version=voice-corrections-2026-12-v1&limit=200
```

### 读取选词训练样本

```http
GET /v1/input/training/selections?from=2026-12-01&to=2026-12-21&limit=200
```

返回时间范围内最近的已确认拼音、混输或预测选词，按发生时间倒序，默认 200 条、上限 1000。以 `to` 为权重基准，半衰期 45 天。这是包含原文的只读查询，沿用事件接口的访问控制。语音数据集继续使用 `training/samples`。

### 查询统计

```http
GET /v1/input/statistics?from=2026-12-01T00:00:00.000Z&to=2026-12-21T00:00:00.000Z
```

`daily` 和 `voice_daily` 按 UTC 日期汇总。后者提供每日会话数、最终识别次数和纠错次数。跨日会话在每天按当天出现的会话 ID 去重。

## Osmat

Osmat 接入协议见 docs/OSMAT_INTEGRATION.md。机杼服务不会自动向 Osmat 推送原始输入。

## 目录

```text
src/db.js          SQLite schema and repositories
src/server.js      Local HTTP API
src/time-weight.js Time-weight calculation
schemas/           JSON event contracts
test/              Node test runner tests
docs/              Architecture and brand notes
```

## 许可证

机杼源码采用 MIT，维护者为 Tanner。第三方库与词典沿用上游许可。
