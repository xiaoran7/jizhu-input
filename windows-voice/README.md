# 机杼 Windows 语音

在 [Windows TSF](../windows-tsf/README.md) 中按 **Ctrl+Alt+J** 即可听写。默认使用 Windows 录音设备，本机 Vosk 识别，Enter 停止后可用拼音改稿。确认上屏后记录原文、改稿、发生时间、宿主进程名和模型版本。音频和中间预览只在内存里处理。

## 同步与补传

本节的地址与令牌只控制听写。文字选词和梦游使用独立的 `JIZHU_INPUT_SERVER`、`JIZHU_INPUT_TOKEN` 和三个开关，见 [Windows 文字配置](../windows-tsf/README.md#自建站选词和梦游)。只配置文字时听写保存在本机。

默认只保存到 `%LOCALAPPDATA%\Jizhu\Input\voice-events.ndjson`。同步时，在要运行的程序环境中设置以下变量。

| 变量 | 用途 |
| --- | --- |
| `JIZHU_VOICE_SERVER` | 自建服务的基地址，可包含路径前缀。远程使用 HTTPS，本机调试可用 `http://127.0.0.1:4393` |
| `JIZHU_API_TOKEN` | 对应服务的 Bearer 令牌，保存在进程环境里 |
| `JIZHU_VOICE_MODEL` | 自定义 Vosk 中文模型目录，终端可用 `--model` 指定 |
| `JIZHU_VOICE_MODEL_ID` | 自定义模型的公开标识，默认 `vosk-custom` |
| `JIZHU_VOICE_MODEL_VERSION` | 自定义模型的版本，留空时省略该字段 |
| `JIZHU_VOICE_IDLE_MS` | TSF 常驻语音进程的空闲释放时间（毫秒），默认 `180000`（3 分钟） |

TSF 从宿主应用继承环境变量。修改配置后重新启动该应用。环境令牌只随匹配 `JIZHU_VOICE_SERVER` 的请求发送。在终端单独指定 `--server` 时，如需认证请同时指定 `--token`，或在进程环境中配对设置地址和令牌。

首次确认听写时，机杼在账本目录生成随机设备标识 `voice-device.id`。以后确认的听写复用此标识。旧记录补传时沿用原设备标识。自定义模型只记录上表所列标识和版本，模型目录留在本机。

每次确认后，语音程序先追加本地记录，再补传当前地址下所有待确认的会话。TSF 以 `--tsf-worker` 常驻进程复用已加载的 Vosk 模型，空闲 3 分钟自动释放模型并退出；确认写盘后以独立后台 `--sync --background` 进程执行补传，不阻塞下一次听写或 DLL 卸载。每条可同步记录带有 `sync_server`。仅本机保存的记录以及 0.7.0 缺少目标地址的历史记录保留在本机。

- 遇到断网、超时、HTTP 408、429 或 5xx，TSF 后台补传进程依次等待 2、6、30 和 120 秒重试。终端模式和手动 `--sync` 依次等待 2 和 6 秒。
- 鉴权失败、内容冲突或回执不匹配时保留原记录。修复后，下次向相同地址确认听写时自动补传。也可用下方的 `--sync` 立即处理积压记录。
- 重试复用原会话、事件 ID 和发生时间。整段会话收到匹配回执后才把 ID 追加到 `voice-uploaded.ids`。同步进度按服务地址以原子方式记录在 `voice-sync-offsets.json` 以便增量扫描；若该文件缺失、损坏或账本被截断，程序会自动从文件头回退重扫并依据 `voice-uploaded.ids` 去重。备份或迁移时请一起保留 `voice-events.ndjson` 和 `voice-uploaded.ids`。
- 多个 TSF 宿主和终端同时补传时，按账本目录共用 `voice-upload.lock`。等待者取得锁后重新读取回执，跳过已经完成的会话。退避期间释放锁。请求已送达但进程在写回执前退出时，下一轮仍会用原 ID 重发。

TSF 构建后可从仓库根目录运行

```powershell
.\windows-tsf\build\voice\jizhu-voice.exe --sync
```

## 文字后台进程

TSF 启用文字同步或梦游后，通过 `jizhu-voice.exe --input-worker` 复用 WinHTTP、HTTPS 校验和回执检查。该进程只读文字配置，监测本地选词账本大小与时间戳变化，收到匹配的 `event_id` 才追加到 `input-uploaded.ids`。补传只处理采集时标注了当前 `sync_server` 且当前仍授权的语种，并按服务地址与当前拼音/英文同步开关组合在 `input-sync-offsets.json` 原子记录连续字节偏移、文件身份（卷序列号、文件索引、创建时间）以及基于已扫描字节维护的文件头与偏移边界 SHA-256 摘要以便增量扫描；提交检查点前会复核当前文件身份与边界字节，若开关变化、偏移文件损坏、文件身份或边界内容不一致（含上传期间原地重写）、非换行边界或账本截断重写，程序会拒绝推进或回退检查点并由下一轮从文件头按 `input-uploaded.ids` 去重重扫。网络失败后约 30 秒重试，新记录或下次激活也会触发检查。旧的纯本地记录留在本机。

梦游词表只经当前宿主的专用管道传回。接受非负整数版本和最多 32 条习惯，每条拼写为 1–64 个小写字母，中文限 1–16 个汉字，英文限 2–32 个字母。宿主只读已到达的消息，网络请求与上传回执都由子进程等待。TSF 停用后关闭管道，子进程检查最后一批选词后退出。

## 独立运行

仅构建语音程序时使用 Windows PowerShell、Node 24、MSYS2 UCRT64 的 g++、curl.exe 和 tar.exe。

```powershell
powershell -ExecutionPolicy Bypass -File .\windows-voice\build.ps1 -Test
.\windows-voice\build\jizhu-voice.exe --microphone
```

按 Enter 停止，按 Esc 取消。停止后直接回车保留原文，或输入修正文本后回车。终端输出 `[partial]` 预览和一行最终 JSON。同步失败时进程返回非零退出码，原记录可继续补传。

也可以指定 16 kHz、单声道、16 位 PCM 的 WAV 文件。

```powershell
.\windows-voice\build\jizhu-voice.exe --wav .\sample.wav --edit '今天下午开会，请记得带上资料。'
```

`-Test` 用中文 SAPI 生成测试录音。也可以传 `-TestWav .\sample.wav`。TSF 隔离测试为子进程设置 `JIZHU_VOICE_WAV`，让同一套识别和改稿流程从 WAV 读取声音。日常使用麦克风时将该变量留空。

并发回归使用临时回环 HTTP 服务。第一个 `--sync` 的会话请求到达后，服务延迟返回并启动第二个 `--sync`。测试核对请求总数等于一次创建会话加每条事件各一次，本机完成回执只有一行。临时服务只用于本机验证，生产鉴权、反向代理和外网中断恢复需独立验收。
