# Changelog

## [Unreleased]

- 修复 Windows TSF 使用 `Ctrl+Alt+J` 启动语音听写前按下纯 `Alt` 修饰键误清空中文智能引号配对状态的问题：在 `windows-tsf/src/dictation_state.h` 新增可移植纯函数 `isCtrlOrAltVirtualKey` 与 `modifierKeydownPreservesQuotes`，在 `windows-tsf/src/jizhu_tsf.cpp` 的 `key_session` 中拆分 `alt` 与 `win` 修饰键状态并委托该辅助函数决定 `keep_quotes`，使纯 `Ctrl` 与纯 `Alt` 按下（无论 `Ctrl` 先于 `Alt` 或 `Alt` 先于 `Ctrl`）均在清空活跃组词的同时保留智能引号配对以供 `Dictation::start` 捕获，同时保持 `Ctrl+V` 保留、`Win` 键（`VK_LWIN`/`VK_RWIN`）与其他非修饰键快捷键清空以及失焦重置的既有语义；同步在 `windows-tsf/test/dictation_state_test.cpp` 补充纯 `Ctrl`/`Alt` 双顺序、`Ctrl+V`、`Win` 键与非修饰键快捷键单元测试。
- 修复 Windows TSF 听写期间宿主短暂持有文档锁（`TF_E_SYNCHRONOUS`）导致活跃录音被取消、未上屏草稿丢失或在 `OnTestKeyDown` 提前弹出上屏失败重试提示的问题：在 `windows-tsf/src/dictation_state.h` 新增可移植 `EditSessionStatus`、`VoiceKeyAction`/`resolveVoiceKeyAction` 与 `PreservedKeyAction`/`resolvePreservedKeyAction` 判定辅助函数，在 `windows-tsf/src/jizhu_tsf.cpp` 保持 `TF_ES_SYNC` 同步编辑会话契约与 `input_allowed` 校验不变，令 `JizhuInputProcessor::voice_key` 优先识别 `TF_E_SYNCHRONOUS`（`OnTestKeyDown` 期间保持 `*eaten = TRUE` 且不调用 `dictation_->cancel()`/`dictation_->failed()`，`OnKeyDown` 非提交键保持听写会话与草稿，提交键通过 `dictation_->failed()` 保留草稿并提示按 Enter 重试），令 `JizhuInputProcessor::OnPreservedKey` 在 `TF_E_SYNCHRONOUS` 时保持活跃听写与组词状态不变，同时维持 `S_FALSE` 等真实失败的取消/重试语义；同步在 `windows-tsf/test/dictation_state_test.cpp` 与 `windows-tsf/test/composer_test.cpp` 补充回归测试。
- 修复共享核心 `Composer::mixed()` 在混输品牌词（如 `OpenAIde`、`OpenAIjiekou`、`ChatGPTde`、`ChatGPTshuo`、`yongOpenAI`、`wodeOpenAI`、`yongOpenAIde`、`yongChatGPTde`）时被连续大写段扫描提前截断或被短前缀抢占的问题：在 `input-core/composer.h` 中将 `englishWords` 前后缀匹配与 `embeddedEnglishWords` 匹配移至连续大写段回退循环之前，并在前后缀匹配中跳过另一侧同属 `englishWords` 的短英文复合词（如 `ToAPI`、`APITo`）以保持原文直出，同时保留 `ToPDF`、`HttpURL`、`PDFTest` 与既有大写缩写混输行为；在 `input-core/prepare.mjs`（`renderEnglishHeader`）中对 `embeddedEnglishWords` 按长度降序稳定排序（等长词保留 `input-core/english.json` 原序），确保 `openai`/`chatgpt`/`javascript`/`testing`/`coding` 优先于 `open`/`chat`/`java`/`test`/`code`，并同步更新 `test/input-core.test.js`、`input-core/test/prediction_test.cpp` 与 `input-core/test/composer_test.cpp` 单元测试。
- 修复 Windows TSF 听写改稿（`Phase::editing`）在中文模式开启 Caps Lock 时标点仍走中文规则或缺失半角 ASCII 映射的问题：在 `windows-tsf/src/dictation_state.h` 新增可移植虚拟键常量 `dictation_vk` 与纯函数 `mapDictationEditKey`（支持 `shift`、`capsPassthrough`、`numpad` 与 `afterDigit`，覆盖 `VK_OEM_COMMA`、`VK_OEM_PERIOD`、`VK_OEM_1`、`VK_OEM_7`、带 Shift 的 `VK_OEM_MINUS`/`VK_OEM_2` 与数字键 `'0'`-`'9'`，小键盘键忽略 Shift，并防止 `VK_OEM_1`/`VK_OEM_7` 回退到原始 `wchar_t(key)` 转换）；在 `windows-tsf/src/dictation.cpp` 的 `Dictation::press` 将 `ascii_letter` 扩展为 `caps_passthrough`（`caps && !editor_.englishMode() && !editor_.composing()`）并同时约束 `editor_.press(key)` 与中文句号分支，保留活跃组词期间路由、不调用 `editor_.reset(key)` 以维持听写弹窗、`hostQuotes_` 引号配对及数字后小数点同步，同时在 `windows-tsf/test/dictation_state_test.cpp` 与 `windows-tsf/test/composer_test.cpp` 补充回归测试。
- Android 设置页（`MainActivity`）为同步配置补充返回拦截、令牌清晰度控件与异步忙碌态：在 `SetupState` 新增纯 Java `BackGuard`、`SaveVerification` 及 `SyncForm` 令牌清空提示与可见性状态，`MainActivity` 在 API 33+ 仅于 `syncForm.isDirty(...)` 为真时通过 `getOnBackInvokedDispatcher()` 注册 `OnBackInvokedCallback`（干净态及 `onDestroy()` 时注销以保留系统预测性返回）、在 API 26–32 覆写 `onBackPressed()` 复用同一守卫，未保存返回时弹出三操作 `AlertDialog`（"保存并退出"校验有效后保存退出，无效则停留在当前页并聚焦错误字段、"放弃更改"与"继续编辑"）；当 `shouldClearTokenOnAddressChange()` 因源站变更清空预载令牌时在令牌框下方展示内联安全提示并在用户编辑令牌或保存后清除；令牌框旁新增不小于 `ImeLayout.MIN_TOUCH_TARGET_DP` 的显示/隐藏切换按钮（切换时保持光标选区、`IME_FLAG_NO_PERSONALIZED_LEARNING` 与 `setSaveEnabled(false)`，更新无障碍描述且不暴露明文，`onPause()` 与保存后自动恢复掩码）；将保存按钮提升为成员字段并在 `verifyConnection()` 运行期间禁用显示 "正在验证…"，在对应代数回调完成或用户编辑任意表单项后恢复（用户编辑时同步隐藏并重置旧的验证中或历史保存反馈，防止迟到回调覆写新状态）；`UploadRetry.reconfigure(Runnable)`、`DreamHabits.Refresh.isFetching()` 与 `JizhuEventReporter.ManualRetryTracker` 跨上传与梦游拉取追踪 `retryNow()` 进度并通过 `SyncStatus.manualRetrying` 发布，`renderSyncHealth()` 在重试完成前禁用重试按钮并显示 "正在重试…"，同步在 `SetupStateTest`、`UploadRetryTest` 与 `SyncHealthTest` 补充纯 JVM 单元测试。
- 修复 Android 输入法中文模式空闲态下软键盘退格与回车未同步数字后小数点状态（`afterDigit`）导致句号键卡在半角 `.` 或删回数字后停留在 `。` 的问题：在 `SelectionTracker` 暴露 `KEY_BACKSPACE_MAX`、新增 `hasPending()`、纯 Java 静态辅助方法 `endsWithDigit()` 与基于 `previousGraphemeStart()` 的 `hasDigitBeforeLastGrapheme()` 以及包内私有状态机 `DecimalPeriodState`；在 `JizhuInputMethodService` 新增 `canReadIdleChineseContext()`（排除 `directOnly`、密码与 `noLearning` 敏感字段及非中文/非空闲态），通过 `DecimalPeriodState` 统一管理 `commit()`、`updateAfterDigitOnPassthrough()`、`enter()`/`sendEnterKey()`、无选区空闲软退格 `backspace()` 与 `onUpdateSelection()` 自编辑回调——在允许读取上下文的中文空闲软退格路径按删除后位置双向同步 `afterDigit`（如 `1，→1` 恢复 `.`、`12→1` 保持 `.`、`1→空` 恢复 `。`，并支持连续/长按退格与删选区后收敛），在读取返回 `null` 或直输/敏感字段时保守清零且不增加上下文读取；同步在 `SelectionTrackerTest` 补充 `DecimalPeriodState` 状态迁移与读取不可用/禁止读取回归测试。
- 优化服务端输入事件写入吞吐：在 `src/server.js`（`POST /v1/input/events`）完成 `await readJson(request)` 后使用同步 `BEGIN IMMEDIATE` / `COMMIT` / `ROLLBACK` 事务合并 `insertInputEvent` 与受守卫的 `dream.contact(result.device_id)` 写入（保留幂等重复事件触发 `dream.contact` 及 `device_id.length > 256` 跳过语义，并维持 `src/db.js` 在 WAL 模式下的默认 `PRAGMA synchronous = FULL` 持久性），在 `test/db.test.js` 与 `test/server.test.js` 补充 WAL/默认 `FULL` 同步模式与事务原子性、幂等重试、409 回滚及超长设备标识跳过回归测试。
- 修复 Windows TSF 听写改稿（`Phase::editing`）期间删字或移动光标后中文智能引号配对失步、以及上屏后引号配对状态被清空的问题：在 `windows-tsf/src/dictation_state.h` 新增 `QuoteParity` 与纯函数 `applyQuoteParity`（与 `Editor::finishCommit` 一致按左右中文双/单引号扫描前缀），在 `windows-tsf/src/engine.h` 的 `Editor` 暴露 `quoteParity()` 与 `setQuoteParity(bool, bool)` 访问器（保持 `Editor::punctuation` 与 `Editor::reset` 既有行为不变），并在 `windows-tsf/src/dictation.h` 与 `windows-tsf/src/dictation.cpp` 缓存启动听写前的宿主引号状态 `hostQuotes_`：`Dictation::start` 通过 `editor_.reset(0, true)` 捕获宿主引号状态，`Dictation::press` 在委托 `editor_.press(key)` 前按 `draft_[0..cursor_)` 与 `hostQuotes_` 同步配对，`Dictation::inserted` 在发送 `commit` 前按完整草稿写入上屏后引号状态并调用 `editor_.reset(0, true)`，`Dictation::finishUtterance` 在未上屏取消时恢复 `hostQuotes_` 而在保存完成或上屏后错误收尾时保留已提交配对，同时在 `windows-tsf/test/dictation_state_test.cpp` 补充单元测试。
- 修复 Windows TSF 中文组词期间开启 Caps Lock 后下一次按键、轻按 Shift 上屏或点击候选词误清空当前组词/待重试文本的问题：在 `windows-tsf/src/jizhu_tsf.cpp` 的 `key_session` 中为 Caps Lock 直通判定补充 `!editor_->composing()` 守卫（与 `windows-tsf/src/dictation.cpp` 保持一致），并在光标选区移动触发 `editor_->reset()` 后若仍处于中文模式且 Caps Lock 开启则返回 `S_FALSE` 以免开启新中文组词；同步更新 `windows-tsf/test/composer_test.cpp` 中 Caps Lock 空闲直通、选区移动重置、放行选词、失败重试与候选窗点击回归测试，真实通过 `SetKeyboardState` 切换并恢复 `state[VK_CAPITAL]`。
- 修复共享核心 `Composer::mixed()` 在首字母大写的拼音混输缩写词（如 `WodePDF`、`WodeAI`、`WoIOS`、`WodeAPIjiekou`、`NiHaoSDK`）中被首个单字母大写截断并回退为纯拉丁文本的问题：将单次 `raw_.find_first_of(capitals)` 检查改为循环扫描 `raw_` 中全部连续大写片段，跳过 `length < 2` 或 `length >= raw_.size()` 的片段并继续向后扫描，对每个满足条件的片段保留 `english(lower.substr(0, pos)) || english(lower.substr(end))` 守卫以维持 TitleCase 英文词（`Apple`、`Opened`）、英文 CamelCase 词（`ToPDF`、`OpenAI`、`HttpURL`、`PDFTest`）、未知首字母大写词（`Tanner`）与全大写缩写（`PDF`）的原文直出；同步在 `input-core/test/composer_test.cpp` 为 `FakeRimeState`、`fakeSetInput` 与 `fakeGetContext` 增加探测会话翻译支持并补充混合缩写与对照回归测试。
- 修复共享核心在中文模式下输入含大写字母的拼音（如 `Nihao`、`Zhongguo`、`Xiexie`）时触发历史记录误纠错的问题：`Composer::rankChinese` 仅在 `!noLearning_ && !upper` 时调用 `history.predict(raw_)`（与 `spellings_.correction` 的 `upper` 守卫保持一致），`History::predict` 入口同步拒绝包含 `abcdefghijklmnopqrstuvwxyz'` 之外字符的输入（与 `History::remember` 过滤规则一致），消除首字母大写 4 字母及以上拼音的误 "2 纠错" 提示，保留原文在首位并维持原生 Rime 候选序号与 `select_candidate` 词典学习调用，同时在 `input-core/test/composer_test.cpp` 与 `input-core/test/prediction_test.cpp` 补充回归测试。
- 修复 Android 符号/表情面板打开时使用外接物理键盘打字、切换语言或按 Escape 无法自动关闭面板的问题：在 `HardwareKeyRouter` 新增 `ActionType.DISMISS_PANEL`、`Action.dismissPanel()`、`Context.showingPanel` 与静态判定 `shouldDismissPanel(ActionType)`（对 `DISMISS_PANEL` 及所有活跃输入/编辑/重置/语音/切语动作返回 `true`，对 `PASS_THROUGH`/`CONSUME` 返回 `false`），`shouldRequestShowWindow()` 对 `DISMISS_PANEL` 返回 `false`，并在 `onKeyDown()` 中于快捷键修饰键检查之后、`directOnly`/`rimeBlocked` 放行之前拦截空闲态且面板打开时的 `KEYCODE_ESCAPE` 返回 `DISMISS_PANEL` 并消费对应抬键（保持 `Ctrl`/`Alt`/`Meta`+`Escape` 放行）；`JizhuInputMethodService` 将 `showingPanel` 传入 `hardwareKeyContext()`，抽取 `dismissPanel()` 复用面板关闭逻辑，并在 `dispatchHardwareAction()` 执行 `DISMISS_PANEL` 或任意 `shouldDismissPanel()` 动作前清除 `showingPanel`（对独立 `PUNCTUATION` 等不调用 `refresh()` 的路径补充刷新以立即恢复候选栏或工具栏），同步扩展 `HardwareKeyRouterTest` 单元测试。
- 修复 Android 物理键盘在输入法窗口被手动收起后继续打字、切换中英文或提交失败时候选栏保持隐藏的问题：在 `HardwareKeyRouter` 新增纯 Java 判定方法 `shouldRequestShowWindow(ActionType, boolean, boolean, boolean, boolean)` 与一次性 `pendingHardwareWindowReopen` 状态（`requestWindowReopenIfNeeded(...)`、`clearPendingHardwareWindowReopen()`），当窗口隐藏且非直输字段时在 `SWITCH_LANGUAGE` 或 `STEP`/`PRESS_SPACE`/`PUNCTUATION`/`FLUSH_RAW`/`BACKSPACE`/`ENTER` 留有活跃组词或失败待重试文本（`pending`）时触发单次 `requestShowSelf(0)`（避免在关闭 "显示虚拟键盘" 时因隐式请求被 `super.onShowInputRequested` 拒绝，同时阻止快速连击重复入队）；`onShowInputRequested(...)` 在消费 `pendingHardwareWindowReopen` 时忽略 AOSP `ImeVisibilityStateComputer` 转换来的 `InputMethod.SHOW_EXPLICIT`，保持 `softKeyboardRequested == false` 仅弹出紧凑候选条，随后用户主动触发展开仍正常置位 `softKeyboardRequested` 展开软键盘；`JizhuInputMethodService.dispatchHardwareAction()` 统一接入 `requestWindowReopenIfNeeded(...)` 替代仅在已显示窗口内生效的 `updateInputViewShown()`，并在 `onStartInputView()`、`reset()` 与 `clearSoftKeyboardRequest()` 清理待处理标记，同步在 `HardwareKeyRouterTest` 补充完整纯 Java 单元测试（含物理键盘收起→键入拼音仅出候选条→用户主动展开软键盘流程）。
- Android 离线听写（`Dictation.java`）新增包内私有 `AudioFocusSession` 与 `AudioFocusClient` 辅助封装：在 `AudioRecord` 初始化完成且未取消后、调用 `mic.startRecording()` 前请求 `AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE` 音频焦点（搭配 `USAGE_ASSISTANT` 与 `CONTENT_TYPE_SPEECH` 语音属性，并在 `AUDIOFOCUS_LOSS` / `AUDIOFOCUS_LOSS_TRANSIENT` 回调时停止听写），区分用户 `cancel()` 与启动期失焦（后者在跳过录音并单次放弃焦点后发出终态失败回调 `FailureReason.MICROPHONE_UNAVAILABLE`，避免 `JizhuInputMethodService` 停留在准备态阻塞再次开始），在 `finally` 释放麦克风后始终单次放弃已获焦点并捕获 `RuntimeException` 避免掩盖识别结果或麦克风释放；当 `AudioManager` 不可用或请求被拒绝时记录警告并按尽力而为继续录音、跳过放弃调用，并在 `DictationTest` 补充纯 Java 焦点获取、启动期同步失焦与取消区分、异常释放、拒绝跳过、放弃异常容错与失焦停止单元测试。
- 修复共享核心 `Composer::suggestEnglish()` 在英文模式下漏推 11 个 3 字母及以上漏撇号英文缩约词（`dont`、`thats`、`lets`、`cant`、`ill`、`hell`、`shell`、`shed`、`its`、`were`、`well`）的问题：在步骤 1 优先前缀补全之后、步骤 2 常用词表（`commonFirst`）扫描之前，对不含撇号且长度不少于 3 的输入执行 `offerPriority(true, true)` 补充漏撇号缩约词并在满页时提前返回（确保 `ill` 在常用词填满 9 槽前即可推出 `i'll`），并简化步骤 3 对命中前 90% `tailFirst` 词表的处理仅置位 `exactKnown` 跳过重复缩约词检查；同时保持原始输入位于第 1 候选、步骤 1 优先前缀补全位于缩约词之前、合法非缩约英文词不误出 "2 纠错" 以及带撇号个人习惯词受 `setNoLearning(true)` 约束，并在 `input-core/test/prediction_test.cpp` 补充全量缩约词、大小写变体与无痕模式回归测试。
- 修复共享核心 `Composer::suggestEnglish()` 在英文模式下对 `tailFirst`（词频 5,000 之后）合法词误出 "2 纠错" 提示的问题：在步骤 3 优先纠错前恢复 `englishByFirst` 前 90% 字节范围内的有界整词精确匹配检查，消除 `patch`、`laser`、`valve`、`sends`、`receives`、`appreciated`、`staring`、`boot`、`shoe` 等合法词的误纠错，同时对命中前 90% 尾词表的输入仍保留漏输撇号的优先缩约词纠错（如 `isnt`、`didnt`、`havent`、`wouldnt` → `isn't`、`didn't`、`haven't`、`wouldn't`），并维持 `commonFirst`/`tailFirst` 前缀排序（如 `patch` → `patches`）、尾段高频误拼纠错（如 `teh` → `the`）及大小写/个人习惯词行为，在 `input-core/test/prediction_test.cpp` 补充回归测试。
- 共享核心 `input-core` 构建期预索引英文词表以消除每次英文按键的空格分词与整桶线性扫描：`input-core/prepare.mjs`（`renderEnglishHeader`）将 23,420 个日常英文词打包为按 2,048 字节分块的 `constexpr` 词池（`englishWordPool` 与紧凑的 `EnglishWordEntry` 偏移/长度表），生成按首字母分层的字典序常用/尾词前缀索引（`englishCommonPrefixIndex`/`englishTailPrefixIndex`）、与原有字节偏移规则完全等价的前 90% 尾词词频阈值（`englishTailTop90Cutoff`），以及按词频排序的首字母/尾字母分长度索引表（`englishFirstByLengthIndex`/`englishLastByLengthIndex`）；`Composer::suggestEnglish()` 将前缀匹配与 `inTailTop90()` 改为 `std::lower_bound` 二分查找并按原词频重排前缀命中项，步骤 5 单编辑纠错改为在 `[lower.size() - 1, lower.size() + 1]` 钳制长度范围内按词频多路归并扫描并保留撇号与空切片守卫；同步更新 `test/input-core.test.js` 与 `input-core/test/prediction_test.cpp` 校验索引完整性与候选列表完全等价。
- Windows 听写新增麦克风隐私权限检测与系统设置直达恢复：在 `windows-voice/microphone_consent.h` 新增可移植 C++20 权限策略评估器，`windows-voice/microphone.cpp` 在调用 `waveInOpen` 前通过 `RegGetValueW`（链接 `-ladvapi32`）仅依据适用于未打包桌面应用的设备级与 `NonPackaged` 麦克风隐私项判定明确拒绝并抛出 `ErrorCode::permission_denied`（商店/应用层 `userConsent` 与组策略 `LetAppsAccessMicrophone` 等跨版本不确定组合保留系统 `waveInOpen` 结果，仅在 `waveInOpen` 失败后作为辅助诊断），缺失或无法读取时保守放行并保留其余设备打开/启动失败的 `ErrorCode::microphone_unavailable` 语义；在 `windows-voice/dictation_error.h`、`windows-tsf/src/dictation_state.h` 与 `windows-tsf/src/dictation.cpp` 引入 `ErrorAction` 区分重试、打开隐私设置与仅关闭，收到 `permission_denied` 时显示 "未获得麦克风权限，请在系统隐私设置中开启" 与 "Enter 打开隐私设置    Esc 关闭"，按 Enter 后先安全收起弹窗再经 `ShellExecuteW`（链接 `-lshell32`）打开 `ms-settings:privacy-microphone`（受限宿主拉起失败时不崩溃也不进入重试循环），并新增 `windows-tsf/test/microphone_consent_test.cpp` 与扩展 `dictation_protocol_test.cpp`、`dictation_state_test.cpp` 单元测试（同步接入 `windows-voice/build.ps1` 与 `windows-tsf/build.ps1`）。
- Android 事件上报器（`JizhuEventReporter`）新增按当前 `Settings` 实例隔离的内存待传计数辅助类 `PendingCounter`，在不改动 `SCHEMA_VERSION = 4` 与 SQLite 表结构的前提下，将 `sendNext()` 每次上传完成后的全表 `COUNT(*)` 查询改为内存递减（未初始化时回填一次 `countPending()` 并种入缓存），并在同一短临界区内将 `storage` 与 `uploads` 队列的本地 SQLite 变更/查询（`store()` 插入、`sendNext()` 判空、`UPDATE` 后递减/回填以及 `refreshSyncStatus()` 与异常分支对账）与对应计数更新原子串行化（网络请求与 `configure()` 切换配置重置均在 DB 锁外）；`countPendingOrNull()` 与 `PendingCounter.reconcile()` 区分 `SQLiteException` 失败（`null`）与真实零值，取数失败时仅对当前展示回退为 `0` 并使缓存失效而非种入假零，确保恢复后下一次上传重读真实剩余条数；同时在 `SyncHealthTest` 补充 `PendingCounter` 单元测试、多事件批量排空回归测试（验证回退计数最多触发一次）、覆盖 `UPDATE`/`refreshSyncStatus`、`INSERT`/`reconcile`、空队列判空/插入与配置重置的确定性跨队列交错测试以及 `COUNT(*)` 异常后恢复回归测试。
- Android 输入法移除后台梦游拉取失败时的全局 `Toast` 弹窗，改为分级退避并在设置页同步健康横幅展示：`DreamHabits.fetch` 复用 `UploadRetry.transientStatus` 区分瞬时故障（网络异常、408/429/5xx）、认证失败（401/403）与非瞬时请求或响应格式异常（其他 4xx、超长或非法 JSON）并保留 HTTP 状态码；`DreamHabits.Refresh` 将固定 1 分钟重试冷却改为 1/5/15/60 分钟阶梯退避并在永久错误时暂停自动拉取（失败时保留既有习惯快照，成功、保存设置或手动重试时重置状态并保持主线程约束）；`JizhuEventReporter` 统一追踪事件上传与梦游拉取健康状态（纯梦游模式下不再折叠为 `DISABLED`），`MainActivity.renderSyncHealth` 按仅上传、仅梦游或双通道失败展示带 HTTP 状态码的中文提示与重试按钮，`retryNow()` 与保存设置同步清理梦游退避/暂停态并立即触发刷新，补充 `DreamHabitsTest` 与 `SyncHealthTest` 单元测试。
- 抽取检查脚本公共遍历与暂存读取辅助模块 `scripts/check-shared.mjs`（统一 `EXCLUDED_DIRS` 8 个排除目录、`parseArgs`、`isExcludedPath`、`walkDirectory` 与 `readStagedBlob`），重构 `scripts/check-hygiene.mjs` 与 `scripts/check-syntax.mjs` 复用公共实现以消除重复并补齐 `check-syntax.mjs` 对 `data`、`coverage` 目录的排除，同时在 `test/check-scripts.test.js` 补充 `--root` 与 `--staged` 模式回归测试。
- Android 物理键盘活跃（`isHardwareKeyboardActive()`）时在候选栏（`CandidateStrip`）为第 1–9 个可选候选词显示样式化数字前缀（`1`–`9`），并为原文回退项（`state.input()`）省略数字前缀、附加紧凑回车提示（`↵`）；新增纯 Java 格式化辅助类 `CandidateLabel` 与 `ImePalette.secondaryTextColorFor()`（在 `LIGHT`/`DARK` 色板的 `gold`、`rose` 与标准候选底色上均满足 WCAG 2.1 AA 对比度），通过 `SpannableString`（`RelativeSizeSpan` 与 `ForegroundColorSpan`）弱化快捷键前缀视觉权重，无物理键盘时与非组词按钮（听写、重试、错误提示）保持纯文本不变，为候选与原文按钮设置明确无障碍 `contentDescription` 并在复用/隐藏按钮池时重置，补充 `CandidateLabelTest` 并扩展 `ImePaletteTest` 单元测试。
- Android 输入法将中文分词符按钮（"分词 ’"）从拼音预览栏右侧移至候选栏起始位置（`CandidateStrip`），宽度由 `ImeLayout.APOSTROPHE_KEY_WIDTH_DP`（56dp）定义、高度随候选栏拉满（竖屏 48dp 满足最小触控目标、横屏 40dp）并补充无障碍描述 `"插入分词符"`，与候选栏末端的取消按钮（"×"）由候选滚动条横向分隔以防止误触清空组词，同时保持既有预览栏与候选栏高度及横屏总高预算不变，并更新 `ImeLayoutTest` 回归断言。
- Android 输入法将回车键标签、图标模式与分发动作收拢至纯 Java 策略 `InputPolicy.resolveEnterAction()`（新增 `EnterKind` 与 `EnterAction`）：按待重试文本（"重试"）、活跃组词（"原文"）、活跃听写草稿（"确认"）优先解析 IME 覆盖态；无覆盖态时将空 `EditorInfo`、`IME_FLAG_NO_ENTER_ACTION`、`IME_ACTION_NONE` 以及带 `TYPE_TEXT_FLAG_MULTI_LINE`/`TYPE_TEXT_FLAG_IME_MULTI_LINE` 的多行文本 `IME_ACTION_UNSPECIFIED` 统一解析为换行图标并直接发送 `KeyEvent.KEYCODE_ENTER` 与 `selection.onEnter()`，避免 `sendDefaultEditorAction(true)` 吞掉多行换行及跳过选区同步导致误取消听写；补齐 `EditorInfo.IME_ACTION_PREVIOUS` 映射为 "上一项" 并执行编辑器动作，单行文本与数字类 `IME_ACTION_UNSPECIFIED` 保留 `sendDefaultEditorAction(true)` 与 `KEYCODE_ENTER` 回退；`JizhuInputMethodService` 同步驱动主键盘与数字键盘回车键并复用统一分发路径，补充 `InputPolicyTest` 单元测试。
- 共享核心 `Composer::add()` 在合并重复候选时对 `"personal"` 历史提权同样保留原生 Rime 候选序号（与 `"pinyin"` 梦游强化词一致），并在 `Composer::select()` 选中 `native < 0` 且拼写匹配当前输入的 `"personal"`/`"pinyin"` 提权候选时惰性扫描 Rime 实时候选表（上限 128 项）回填原生序号以经由 `select_candidate` 触发词典学习与部分分段组词；未命中时回退至原有直出与清理路径，保持 `selection().kind`、首页刷新开销、`completion`/`correction`/`mixed`/`english` 非原生路径及 `noLearning_` 无痕策略不变，并在 `input-core/test/composer_test.cpp` 补充首页、深页、部分分段、词表外截断及无痕回归测试。
- Windows TSF 将 `VK_CAPITAL` 加入 `is_passthrough_key` 与 `preserves_quotes`，正常输入期间按下 Caps Lock 直接放行而不重置编辑器状态，保留当前中英文组词、候选高亮、待重试上屏文本、成对中文引号及数字后小数点状态（同时保持 Shift+CapsLock 取消轻按切语、听写期间放行以及中文模式下大写锁定开启后按字母直出大写 ASCII 的既有行为），并在 `windows-tsf/test/composer_test.cpp` 补充真实 `VK_CAPITAL` 按键回归测试。
- 修复梦游管理页状态实时区域在空闲时被隐藏导致屏幕阅读器漏报的问题：`src/web/index.html` 移除 `#status` 的 `hidden` 属性，移除 `#undo-banner` 上的 `role="status"` 与 `aria-live="polite"` 以避免将交互控件 `#undo-btn` 包裹在实时区域内，并在 `<main>` 内紧邻 `#status` 新增 `.sr-only` 的 `#undo-live` 礼貌实时区域；`src/web/manage.css` 将 `#status:empty` 纳入 `.sr-only` 视觉隐藏规则以保持空闲布局不变；`src/web/manage.js` 不再切换 `#status.hidden`，对 `#status` 与 `#undo-live` 仅在文本变化时写入以防后台 2 秒轮询重复播报，并在恢复与退出登录时清空 `#undo-live`，同时在 `test/manage.test.js` 补充相应回归测试。
- 重构 Android 输入法 `KeyTouch` 长按状态机：抽取包内私有抽象基类 `HoldKeyState` 统一管理 `active`、`armed` 与 `generation` 生命周期及按下、位移容差取消、代数校验、抬起与取消转换，`RepeatKeyState`、`ShiftKeyState` 与 `HintedKeyState` 继承复用且保持全部包内类签名与边界行为不变，并在 `KeyTouchTest` 补充长按超时后 `ShiftKeyState` 保持 `generation` 不变而 `HintedKeyState` 递增 `generation` 的断言。
- Android 输入法底行控制栏移除与顶部工具栏重复的梦游入口键（`dreamKey`，保留顶部工具栏 `✦` 梦游设置按钮及 `openSettings(true)` 流程），在空格键右侧新增独立句号键（`period`，直输与非直输模式均随逗号键显示，中文标点模式提交 `。`、英文模式及数字后提交 `.`），移除逗号键上的句号长按上标使其成为单一标点键；同时重平衡 `ImeLayout` 底行权重（非直输总权重 `10.0f`、直输总权重 `8.7f`，`SPACE_KEY_WEIGHT = 3.0f`、`PERIOD_KEY_WEIGHT = 1.0f`），在 360dp 竖屏将空格键宽度由 75.7dp 拓宽至 97.2dp 且所有底行按键宽度不低于 31.6dp，并同步更新 `ImeLayoutTest` 单元测试。
- 扩展 `.github/workflows/ci.yml` 中的 `android-ci` 作业（显示名更新为 `Android Build, Test & Lint`，保持作业 ID `android-ci` 与 `ci-gate` 门禁不变）：新增基于 `runner.os` 与 `android-ime/app/build.gradle` 哈希的 Android NDK `28.2.13676358` 与 CMake `3.22.1` 缓存，将 Gradle 验证命令扩展为 `./gradlew testDebugUnitTest assembleDebug lintDebug --no-daemon` 以覆盖 C++17 JNI 编译、Debug APK 打包与严格模式 Android Lint，并在失败时通过固定完整提交 SHA 的 `actions/upload-artifact` 上传 HTML/XML Lint 报告；同步修复 21 处既有 Android Lint `NewApi` 问题（`JizhuEventReporter.readBoundedBody()` 改用兼容 API 26 的 `new String(out.toByteArray(), StandardCharsets.UTF_8)`、`WindowInsetsHelper` 为已受 SDK 守卫保护的 `Api28`/`Api30` 内部类补充 `@TargetApi` 注解、将 API 27+ 的 `android:windowLightNavigationBar` 移至 `values-v27/themes.xml` 与 `values-night-v27/themes.xml`），并同步更新 `AGENTS.md` 中的 Android 本地验证命令。
- 为 `.github/workflows/ci.yml` 的 `cpp-linux-ci` 作业与 `AGENTS.md` Linux C++20 本地验证命令启用 `-Wall -Wextra -Werror`，并在 `windows-tsf/build.ps1` 全部 `g++` 命令及 `windows-voice/build.ps1` 补充 `-Werror`；同步修复 `windows-tsf/src/engine.cpp`、`windows-tsf/src/popup.cpp`、`input-core/test/prediction_test.cpp` 与 `windows-tsf/test/composer_test.cpp` 中的 17 处编译告警（将 `GetProcAddress` 返回的 `FARPROC` 经 `void*` 转换以消除 `-Wcast-function-type`，零初始化 `GUITHREADINFO` 与 `MONITORINFO` 后再设置 `cbSize` 以消除 `-Wmissing-field-initializers`，并标记 `prediction_test.cpp` 未使用的 `main` 参数以消除 `-Wunused-parameter`）。
- SQLite 为 `input_events` 新增 `device_id` 前置复合索引 `idx_input_events_device_type_occurred_id`（`(device_id, event_type, occurred_at_ms, event_id)`，置于前以确保无 `ANALYZE` 统计时优先命中联合筛选）与 `idx_input_events_device_occurred_id`（`(device_id, occurred_at_ms, event_id)`），消除 `listInputEvents`（`GET /v1/input/events`）按 `device_id` 及 `event_type` + `device_id` 查询时的跨设备扫描与排序临时 B-tree，同时保持既有 API 契约、排序及汇总/覆盖索引查询计划不变，并在 `test/db.test.js` 补充索引幂等、`EXPLAIN QUERY PLAN` 与同毫秒排序截断回归测试。
- 引入跨平台结构化听写错误码与内联恢复操作：Windows 语音工作进程（`windows-voice/dictation_error.h`、`jizhu_voice.cpp`、`microphone.cpp`、`voice_log.cpp`）在 `fatal` 与 `error` 回包中输出类型化错误码（涵盖模型加载、麦克风不可用、录音读取、存储读写、同步配置、空识别与解码失败），Windows TSF 保持对旧版无错误码回包的向后兼容，移除 `voice` 目录等内部路径表述并取消 4 秒自动消失，在录音/识别/启动失败态显示 "Enter 重试    Esc 关闭" 供按 Enter 立即重试，而在文字已上屏后的记录保存失败态仅显示 "Esc 关闭" 且不接受 Enter 重启录音（按 Esc、失焦或正常按键立即退出）；Android 离线听写（`Dictation.java`、`DictationState.java`、`JizhuInputMethodService.java`、`MainActivity.java`）将无参失败回调改为类型化 `FailureReason` 分类，在候选条内联展示对应中文提示与 "重试"/"去授权"（打开或复用 `MainActivity` 请求 `RECORD_AUDIO`，在权限被永久拒绝时改跳应用详情设置）及 "关闭" 按钮以替代短暂 Toast，并在点击关闭、切框或任意按键时自动收起，同时补充 `dictation_protocol_test.cpp`、`DictationTest`、`DictationStateTest` 与 `windows-voice/verify.mjs` 回归用例。
- Android 输入法为数字、小数、带符号数字、PIN 密码、电话和日期时间字段新增独立 4 行数字键盘（`numericRows`）：在 `InputPolicy` 新增 `NumericVariant` 枚举、`numericVariant(int)` 分类器（`isNumericClass(int)` 委托其判定并保持所有非文本类 `Mode.DIRECT_ONLY` 与 `noLearning` 策略）及纯 Java `LayerState` 状态机（数字字段经 `ABC` 切到字母层后再点 `123` 恢复专用数字键盘并清除 `symbols`，`uiMode`-only 深浅色切换重启时保留已切出的字母层状态，非数字字段保持字母/符号切换），在 `ImeLayout` 新增纯 Java 数字键盘几何常量与宽度/高度计算辅助方法（360dp 竖屏单键均不小于 48dp、横屏维持 65% 总高上限）；`JizhuInputMethodService` 按变体渲染 3×3 数字区与第 4 行 `0`、一键小数点 `.`/负号 `-`/电话符号（`+`、`*`、`#`、`-`）/日期时间分隔符（`/`、`-`、`:`）及纯净 PIN 键盘（隐藏按键预览），并在操作列提供连删退格、同步 `enterLabel()` 的回车键与 `符`/`ABC` 切层入口，所有按键背景与矢量图标（含 `ic_wave`、`ic_backspace`、`ic_enter`）均接入 `ui.palette.*` 色板着色以适配深浅色模式并在隐藏、切换、重建或脱离窗口时通过 `numericRowResetters` 清理按压与连删状态，补充 `InputPolicyTest`（含 `PHONE`/`NUMBER` 等数字→`ABC`→`123` 往返及 `uiMode` 主题切换层保留测试）与 `ImeLayoutTest` 单元测试。
- Android 设置页新增麦克风永久拒绝引导与同步健康状态：`MainActivity` 持久化麦克风权限申请记录并覆写 `onRequestPermissionsResult` 与 `onNewIntent`，在权限被系统拦截时切换为一键打开应用权限设置（`Settings.ACTION_APPLICATION_DETAILS_SETTINGS`）并高亮提示（`JizhuInputMethodService.startVoice()` 缺少权限时附带恢复标记），授权返回后自动隐藏按钮；同步表单引入 `SetupState` 区分预载令牌与本次输入/粘贴令牌（仅在规范化源站变化时清空预载令牌，编辑 URL 不再误清刚粘贴的令牌）并跨全部四个同步开关及地址/令牌字段展示未保存提示；`JizhuEventReporter` 校验非回环 HTTPS 远端服务的非空令牌（与 `windows-tsf/configure.ps1` 一致），保存后异步调用无副作用的认证端点 `GET /v1/osmat/manifest` 并校验 JSON 响应类型、长度上限与协议字段，在页内反馈验证通过、HTTP 401/403 认证失败、非机杼响应或离线保存状态，并在 `sendNext()` 遇 HTTP 401/403/400 等非瞬时错误暂停上传时通过 `SyncStatus` 与主线程监听展示暂停原因、待上传条数与手动重试入口；在 `ImePalette`（及 `ImePaletteTest` 的 WCAG 2.1 AA 对比度校验）中补齐深浅色状态色板（`statusSuccess`/`statusWarn`/`statusWarnBg`/`statusError`/`statusErrorBg`）并将 `MainActivity` 状态横幅与提示统一迁移至 `ui.palette.*`，补充 `SetupStateTest` 与 `SyncHealthTest` 单元测试。
- 新增零依赖 `.githooks/pre-commit` 钩子与 `npm run hooks:install`（`git config core.hooksPath .githooks`），以动态扫描脚本 `scripts/check-syntax.mjs`（`npm run check`）替代 `package.json` 中硬编码的文件路径，新增文本与 Markdown 卫生检查脚本 `scripts/check-hygiene.mjs`（`npm run check:hygiene`，校验 UTF-8、非 `.bat` 纯 LF 换行与 Markdown 半角双引号）并接入 `.github/workflows/ci.yml`；新增根 `.editorconfig`，为 `windows-tsf/build.ps1` 全部 `g++` 命令及 `android-ime/app/src/main/cpp/CMakeLists.txt` 启用 `-Wall -Wextra`，同步更新 `AGENTS.md` 并补充检查脚本单元测试。
- Android 输入法新增纯 Java `ImePalette`（`LIGHT`/`DARK` 双套 WCAG 2.1 AA 对比度色板，按 `Configuration.UI_MODE_NIGHT_MASK` 自动解析并响应运行时深浅色切换重建输入视图；在 `res/xml/method.xml` 声明 `android:configChanges="uiMode"` 并在 `JizhuInputMethodService` 仅对 `uiMode`-only 配置变更跳过重置以在 API 26–37 保留普通 Rime 组词与听写草稿，同时不弱化切框与策略变更重置），统一经 `Ui` 传递至软键盘、候选栏、按键预览弹窗、符号面板与设置页 `MainActivity`，提升键面标点提示（`#596273`）与 `中/英` 未激活字样（`#474f5e`）对比度并对全部矢量图标按当前色板着色；将 `WindowInsetsHelper.applyLightNavigationBar` 泛化为 `applyNavigationBarAppearance` 以在 API 26–37 同步设置或清除浅色导航栏外观，补充 `values-night/themes.xml` 与 `values-night/colors.xml` 夜间资源，并新增 `ImePaletteTest`（含 `method.xml` 契约与组词态切换主题回归测试）及扩展 `DictationStateTest`、`WindowInsetsHelperTest` 纯 JVM 单元测试。
- 修复梦游管理页（`src/web/index.html`、`src/web/manage.css`、`src/web/manage.js`）的键盘焦点丢失与状态消息无障碍问题：在局部忙碌态与异步轮询架构上补充按元素 ID、设备 `data-device-id` 与强化词行索引的焦点捕获/恢复（覆盖登录成功、表格重建、末行移除回退至前一行或 `#habits-heading`、撤销恢复回退、`#run` 禁用回退以及 401 登录失败时为 `#token` 设置 `aria-invalid="true"` 和 `aria-describedby="message"` 并在输入/重提/退出时清除）；以独立 `h2:focus-visible` 规则补充标题焦点轮廓（保持原 `input:focus-visible, button:focus-visible` 规则不变），并以 `.sr-only` 视觉隐藏样式替代 `#message:empty { display: none }` 以保持 `role="status"` 实时区域常驻无障碍树并在焦点恢复后再写入状态/错误文本；为表格列头补充 `scope="col"` 并将空操作列头改为 `<span class="sr-only">操作</span>`，在 `test/manage.test.js` 补充焦点恢复与 401 ARIA 回归测试。
- 共享核心 `Composer::suggestEnglish()` 基于 `habits_`（受 `noLearning_` 约束）、`englishCompletions` 与 `englishCommonByFirst`/`englishByFirst` 分层精确匹配状态跳过后续英文纠错通道，消除合法英文词（含大小写与常见缩约词）误出 "2 纠错" 提示，同时保留前缀补全、混合大小写个人习惯词与拼写错误纠错，并补充 `input-core/test/prediction_test.cpp` 与 `windows-tsf/test/composer_test.cpp` 回归测试。
- 扩展 `.github/workflows/ci.yml` 增加基于路径过滤的原生 CI 作业与统一门禁 `ci-gate`：新增 `changes` 作业在 `pull_request` 上按改动路径按需触发 `android-ci`（JDK 21 + Node 24 运行 `android-ime/gradlew testDebugUnitTest`）、`cpp-linux-ci`（`g++ -std=c++20` 自动发现并编译运行 `input-core/test/*_test.cpp` 与 `windows-tsf/test/` 下除 `composer_test.cpp` 外的全部便携 C++20 单元测试）与 `windows-native-ci`（`windows-latest` + MinGW-w64 运行 `windows-tsf/build.ps1 -Test` 与 `windows-voice/build.ps1 -Test`），`node-ci` 在 `package.json` 定义 `check:hygiene` 时自动执行 `npm run check:hygiene`，推送 `main` 或修改 `.github/workflows/ci.yml` 时全量执行并保留 `.deps/` 与 Gradle 缓存、只读权限、并发取消与仅 GitHub 官方 Action 完整提交 SHA 固定；补充可执行 Unix `android-ime/gradlew` 脚本与确定性 16 kHz 单声道 16-bit PCM 语音测试样本 `windows-voice/test/fixture.wav`，并在 `AGENTS.md` 同步补充 Android 与 Linux C++20 本地验证命令。
- 服务端 SQLite 与统计查询优化：为 `voice_events` 新增修正文本部分索引 `idx_voice_events_corrected_occurred` 并将训练样本增量生成改写为 `NOT EXISTS` 反连接（#50）；收拢 `src/db.js` 统计与汇总 SQL 片段及辅助函数，移除重复拼接（#61）。
- 自建管理页与 Dream 服务升级：梦游总结改为异步后台执行（HTTP 202）并新增事务级强化词恢复接口 `POST /v1/input/dream/restore`，移除全页 `inert` 锁定改为局部忙碌态、撤销横幅、`sessionStorage` 会话保持及基于 `AbortController`/版本号的乱序快照隔离（#64）；加深开关轨道与令牌边框对比度以满足 WCAG 2.2 SC 1.4.11 并补充高对比度 forced-colors 适配（#66）。
- 共享输入核心 `input-core`：`englishCase()` 要求至少两个大写字母且无小写字母才触发全大写输出，修复 `I'` 等缩约词误大写（#54）；构建期生成按首字母索引的常用词分层表 `englishCommonByFirst` 并在 `Composer` 中执行词频分层前缀排序（#57）。
- Android 输入法：为 `voice_events` 增加部分索引 `idx_events_voice`（schema v3→v4，#51）；空格横滑前先结算待定上标按键避免双指连打错序（#55）；新增外接物理键盘路由 `HardwareKeyRouter`、软键盘折叠与显式唤起支持（#58）；补齐上标键位偏移取消、触屏点击与无障碍 `performClick()` 语义统一及候选栏交互优化（#59）。
- Windows TSF 与语音：`voice_log` 启用文字账本连续字节偏移检查点并在并发原地重写时按已扫描边界摘要回退重扫（#52）；抽出 `dictation_state.h` 保护听写 `saving`/`error` 阶段轮询与展示（#53）；通过线程级鼠标钩子与选区追踪在 Shift 按住期间发生鼠标点击或选区变化时取消轻按切语（#56）；合并 `runTsfWorker` 管道指令读取循环（#62）；候选窗支持浅色、深色与系统高对比度主题切换（#68）；光标移动后重置过时组词并重新校验按键可接受状态（#69）。
- README 新增英文项目简介、平台与离线输入能力说明及构建入口索引，保留现有中文操作说明、架构和第三方署名。
- 新增 `.github/workflows/ci.yml` Node 24 GitHub Actions 工作流（在 `pull_request` 与 `main` 分支 `push` 时运行 `node-ci` 作业，固定 Action 完整提交 SHA、配置只读 `contents: read` 权限与并发取消策略）；扩展 `package.json` 中的 `npm run check` 以检查 `src/`、`test/`、`input-core/prepare.mjs` 和 `windows-voice/verify.mjs` 下的全部 `.js`/`.mjs` 文件，并在 `AGENTS.md` 补充本地 Node 24 验证命令（`npm run check` 与 `npm test`）。
- Android 输入法新增包内私有 `WindowInsetsHelper`，按运行时 SDK 级别分流窗口边距与系统栏外观：`MainActivity` 在 API 30+ 通过 `WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime()` 读取四边边距（避免 Android 15+ 强制 edge-to-edge 下横屏侧边挖孔遮挡设置页内容），`JizhuInputMethodService` 在 API 30+ 改用 `WindowInsetsController.setSystemBarsAppearance`（视图未挂载时回退至 IME 窗口控制器或一次性挂载监听）替代无条件 `setSystemUiVisibility`，所有 `getSystemWindowInset*()` 与旧系统栏着色调用均收敛至对应旧版 API 分支并移出 `values/themes.xml` 中已废弃的 `android:statusBarColor`/`android:navigationBarColor`，同时补充 `WindowInsetsHelperTest` 单元测试。
- Windows 语音新增 `--tsf-worker <app>` 常驻工作进程模式与 `--sync --background` 独立后台补传：单个宿主应用内复用已加载的 `VoskModel`，每次听写仅创建轻量 `VoskRecognizer` 并以带会话 ID 的行协议（`start`/`stop`/`cancel`/`commit`/`shutdown`）交互，过滤过期会话回包；取消、失焦或空识别等可恢复错误保持进程热态，空闲 3 分钟（可用 `JIZHU_VOICE_IDLE_MS` 配置）自动释放模型并退出，检测到进程退出或断管时自动重建一次，确认写盘后以非继承管道的独立后台进程执行 2/6/30/120 秒退避补传以确保不阻塞后续听写与 TSF DLL 卸载；在 `windows-voice/verify.mjs` 补充冷/热启动耗时对比与热复用、取消重开、空识别恢复及空闲释放测试。
- SQLite 新增按 UTC 自然日增量维护的聚合表（`input_daily_rollups`、`input_daily_devices`、`input_daily_apps`、`voice_daily_rollups`、`voice_daily_sessions`、`input_model_daily_rollups`、`voice_model_daily_rollups`）、`AFTER INSERT` 触发器与迁移标记表 `rollup_meta`：由数据库触发器在原始表写入时原子更新日汇总（兼容旧版本回滚写入并跳过幂等重复或冲突请求），启动打开既有数据库时在首次迁移或检测到汇总与原始表行数漂移时原子重建；`getStatistics` 与 `getOsmatOverview` 将非负时间窗口拆分为整日汇总与至多两段原始表边界切片（跨日去重、精确匹配率加权合并及 `NULL` 模型版本分组保持等价），无完整自然日或起始时间为负时回退至原始表覆盖索引查询，并在 `docs/ARCHITECTURE.md` 明确升级、回滚与备份恢复契约，补充等价性、排序截断、旧库迁移、回滚写入重升级及漂移自愈回归测试。
- Android 输入法新增纯 Java 听写状态辅助类 `DictationState`，在 `onCreateInputView()` 重建输入视图前快照当前听写草稿文本与经边界钳制的选区位置并在新建 `EditText` 后恢复，同时在 `refresh()` 中统一同步 `draft` 可见性/可编辑态与 `keys` 可见性；`onStartInput()` 仅在同一带有效字段标识（`fieldId` 非 `0`/`View.NO_ID` 或 `fieldName` 非空）的 `FieldKey` 非直输重启（`restarting && !policy.directOnly() && sameField`）时保留活跃听写（跨字段、空字段或无字段标识重启时保守清空草稿，避免误提交到其他输入框），策略不变且有听写会话时保留组词，策略变化（如普通模式切入无痕模式）时快照草稿并调用 `reset()`/`clearRime()` 同步 Rime 学习策略且保留草稿与选区，`onFinishInputView(false)` 仅停止活跃录音以防后台继续采集音频并保留未确认的听写草稿，补充 `DictationStateTest` 单元测试。
- Android 输入法为键盘、拼音预览栏、候选栏、工具栏、符号面板与按键预览弹窗引入有界 `dp` 字号计算（`ImeLayout.boundedTextSizeDp`、`autoSizeMaxTextSizeDp` 与 `autoSizeMinTextSizeDp`），在系统字体缩放 `1.00x` 至 `2.00x` 范围内允许有余量时适度放大（上限 `1.20x`）并按容器高度 `0.65x` 封顶以防中英文字形裁切，统一关闭 `includeFontPadding`，并为固定边界的字母/符号/控制键、工具栏文字按钮、符号面板按键与翻页/取消/分词按钮启用原生 API 26+ 均匀自动缩放（`setAutoSizeTextTypeUniformWithConfiguration`，下限 `10dp`）；`WRAP_CONTENT` 候选词条、滚动预览栏与按键上标提示保持有界 `dp` 字号，设置页 `MainActivity` 保留系统默认 `sp` 字体缩放，并补充 `ImeLayoutTest` 纯 JVM 单元测试。
- 在 `windows-tsf/test/composer_test.cpp` 补充 Windows TSF 组词期间重复 Shift 按下（`flags & (1L << 30)`）回归测试，覆盖 `OnTestKeyDown` 无副作用、`OnKeyDown` 清除 `shift_tap_` 后松键保持候选窗不误提交原文、后续单次轻按 Shift 正常上屏以及 `VK_LSHIFT` 重复触发后继续输入大写字母。
- Windows 语音同步在 `deliverPending` 中为每个服务地址维护原子落盘的连续字节偏移检查点 `voice-sync-offsets.json`（以二进制模式按字节校验并定位，遇到截断、非换行边界或偏移文件损坏时自动回退至文件头，遇到格式错误、被拒、鉴权失败、重试或未写完尾行时停在问题行之前），并在完整 JSON 解析前通过轻量 `session_id` GUID 提取与透明哈希查询跳过已上传记录；在 `windows-voice/verify.mjs` 补充检查点推进、多服务隔离、截断/损坏回退、坏行钉住回归测试与 5000 行种子账本同步基准。

- Windows 候选窗将换行提示宽度纳入卡片初始宽度计算（受 `limit` 上限约束）并将提示文本绘制矩形限制在卡片内边距范围内，避免窄屏或高 DPI 下补全与纠错提示溢出圆角边框并在位图边缘截断，同时补充 `popup_layout_test.cpp` 单元测试并接入 `windows-tsf/build.ps1 -Test`。
- SQLite 为输入事件与语音事件增加覆盖表达式索引及时间列前置的按模型部分覆盖索引，清理前缀冗余的 `idx_input_events_occurred_at` 与 `idx_voice_events_occurred_at` 单列索引，改写统计与 Osmat 概览查询以消除回表、重复 JSON 解析、逐行 `strftime` 与 `daily_input` 分组临时 B-tree（负时间戳保留原有 `strftime` 回退），并补充索引、查询计划与边界等价回归测试。
- Windows 听写仅对无修饰键的功能键、锁定键（CapsLock/NumLock/ScrollLock）、媒体与浏览器键、截屏/暂停/打印/休眠键及左右 Ctrl/Alt 放行而不取消当前会话（带修饰键的组合如 `Ctrl+F5`、`Alt+F4` 立即取消听写）；改稿阶段支持 `` ` ``、`~`、`{`、`|`、`}` 以及大写锁定下直接输入 ASCII 字母（保留未按 Shift 的 `【`、`、`、`】` 与导航删除键）；语音模型加载期间按 Enter 作为安全空操作不再提前发送 `stop` 导致误报麦克风或模型错误。
- Windows TSF `Runtime` 加载时缓存 `app_id`、`device_id` 和 `model_version`，将个人历史恢复延迟至首次组词按键并仅逆向解析尾部最近 200 条记录，按账本 `mtime`/`size`（单次 `GetFileAttributesExW`）增量同步跨进程更新并按版本号在同进程多 `Editor` 间同步；选词账本写入改为有界内存缓冲，按 16 条/8 KiB 阈值、候选窗空闲定时器、`Deactivate()` 或 `Runtime` 析构单次刷盘，写入失败时保留待刷批次重试（超出 64 KiB 硬上限时淘汰最旧整行），`Deactivate()` 刷盘后释放 `Runtime` 避免 `rime.dll` 常驻锁文件。
- Android 输入法将输入策略拆分为三级字段模式（`CHINESE_DEFAULT`、`LATIN_DEFAULT_SWITCHABLE`、`DIRECT_ONLY`）与独立的无痕学习标记（`noLearning`）：无痕浏览、联系人姓名和邮寄地址等普通文本框恢复中文拼音与离线听写，网址和邮箱字段默认英文并支持仅在当前字段切回中文而不改全局偏好，密码与数字类字段保持直接输入并隐藏中英/听写按钮，未知/未来文本变体保守启用 `noLearning`；无痕模式同时在底层切换至 `enable_user_dict: false` 的 `jizhu_private` 方案（含探测会话，加载失败时保守阻断并在上层回退为直出与工具栏异常提示）并跳过 `Composer::history.predict()`，Java 层跳过 `Rime.remember()`、改稿历史查询及 `selection.db` 持久化，工具栏区分直接输入、中英文与无痕状态，并补充 JUnit 4 与 `input-core` 单元测试。
- 修复 `Composer::move` 重开已确认分段前提前将 Rime 光标重置到末尾导致 `segmentCaret_` 被覆写、光标绘制错位及段首退格误删字母的问题，并补充回归测试接入 Windows 构建校验。
- Windows 候选窗处理 `WM_LBUTTONDBLCLK` 避免连点翻页或选词漏响应，重绘后按当前鼠标位置重算悬停高亮并维持 `TME_LEAVE` 追踪，同时通过 `WM_SETCURSOR` 在可点击目标上显示手型光标。
- 共享核心 `Composer` 记录首页提权的候选文本，翻页调用 `Composer::fill` 时跳过已提权的 Rime 原生候选并保持绝对候选序号与 `view().next` 翻页判断准确，避免首页提权词在后续页重复出现，并补充 `input-core/test/composer_test.cpp` 回归测试。
- 共享核心 `looksEnglish` 支持识别含单个内部撇号的英文缩约词与所有格后缀（`s`、`re`、`ve`、`ll`、`d` 及 `n` 后的 `t`），要求整词或长度不少于 2 的词干命中英文词表或满足 `looksEnglish` 英文特征，避免误判带分词撇号的中文简拼与完整拼音词（如 `wo'm`、`shi'd`、`xi's`、`wen't`、`an'd`、`xi'an`、`fang'an`）；在 `input-core/english.json` 补充 `doesn't`、`wouldn't`、`he's`、`they've` 等 25 个常用英文缩约词并补充单元测试。
- Android 离线听写缓存已加载的 Vosk 语音模型以复用跨次听写与重说会话，并在听写空闲 3 分钟自动释放、输入法销毁（`onDestroy`）及系统内存紧张（`onTrimMemory`）时在单线程工作队列上顺序释放原生模型，补充无原生依赖的单元测试。
- Android 软键盘将分词撇号键移至底行句号右侧（仅在中文字母模式显示，权重 `1.0f`，空格键权重 `3.0f`；在英文、符号页及直接输入字段隐藏并将 `1.0f` 权重释放给空格键至 `4.0f`，保持底行总权重 `10.1f`），第三行仅保留 Shift（`1.5f`）、`zxcvbnm` 与退格（`1.5f`），固定 9 键与 `10.0f` 总权重，消除中英文切换时的横向跳动并恢复标准 QWERTY 错位对齐。
- Android 软键盘字母、符号、标点、回车、切换键、Shift 与非横滑态空格改为 `ACTION_DOWN` 即时分发并在抬手或取消前维持按压态（组词态未滑动空格及其他按键按下时自动结算并取消 Shift 长按计时以避免双指连打倒置），采用自定义按键子类在按下阶段统一触发 `KEYBOARD_TAP` 触觉与点击音效并保留 TalkBack `performClick()` 路径，隐藏按键层时自动清理活跃按键与可复用无焦点预览弹窗（密码输入自动跳过），退格改用容忍轻微位移的连删状态机，并补充纯 Java 单元测试覆盖首行负坐标、小窗边界与空格/Shift 连打状态机。
- 修复 HTTP 只读时间范围查询（`from`/`to`）未显式解析整数毫秒时间戳字符串的问题：在保持 ISO 8601 兼容的同时正确解析整数毫秒值（含 `0`、负值与大毫秒时间戳），将空字符串或纯空白视为未提供，并拒绝非安全整数、越界毫秒值及非法日期字符串（返回 HTTP 400）。

## [0.9.1] - 2026-12-24

- Android 与 Windows 新增独立英文模式，支持大小写、补全和纠错，空格保留英文原文。共享词表包含 23,916 个去重词条，扩展数据来源及许可见 [第三方声明](input-core/THIRD_PARTY_NOTICES.txt)。
- Android 调整双语键盘、长按上标和分类符号面板。无痕模式跳过梦游强化词。Windows 支持空闲时轻按 Shift 切换中英文。
- 两端可分别授权拼音、英文选词同步和梦游词表拉取。自建管理页支持设备开关、手动与每日总结及移除强化词。服务端通过环境变量接入模型，提供 systemd 和 Nginx 部署模板。

## [0.8.2] - 2026-12-23

- 英文上下文跳过中英混输拆分并将含元音的非完整拼音串保留为英文首候选，混输命中时始终在第二位保留原文；收紧 `Composer::mixed` 对首字母大写前缀、1-2 字母词缀（如 `re-`、`de-`、`-er`）及双写辅音 `-ing` 后缀（如 `chatting`、`letting`）的拦截，并扩展 `englishCompound` 支持 `compoundSuffixes` 前缀匹配（如 `AICode`、`AIModel`）。
- 修复 `listVoiceEvents` 在同毫秒、同 `event_type` 条件下依赖 SQLite `rowid` 插入顺序的问题，改为按 `event_id ASC` 决胜，确保断网补传顺序不同时返回一致序列。
- 严格校验 `occurred_at`/`occurred_at_ms`、`started_at`/`started_at_ms`、`as_of`/`as_of_ms` 成对时间字段一致性，并在训练样本生成中要求 `half_life_days` 为有限正数，冲突或非法类型返回 HTTP 400 且不写入数据库。
- Windows TSF `key_session()` 放行音量、媒体、锁定（NumLock/ScrollLock）、截屏、暂停、打印、休眠、浏览器和启动器等非输入按键，透传时不重置编辑器，保持当前拼音组词弹窗、成对中文引号及数字后小数点状态。
- Android 退格在无选区空闲态统一发送 `KeyEvent.KEYCODE_DEL`，语音听写草稿改用 `BreakIterator.getCharacterInstance()` 按字素簇删除，避免拆分多码点 Emoji 与组合变音符号，并移除未使用的单码点退格跟踪。
- 共享核心 `Spellings::correction` 零词频连按兜底增加 `!looksEnglish` 守卫，避免未收录的 7 字母以上双写英文词被误判为首选纠错；`Composer::refresh` 在决定英文原文直出前先校验纠错结果，无法翻译时清除首选标记，且在英文特征词被词典纠错覆盖时仍保留原文作为次选。
- 修复语音会话在乱序补传 `session_completed` 事件时 `voice_sessions.ended_at_ms` 被较早时间戳倒退覆盖的问题，改用 `MAX(COALESCE(ended_at_ms, ?), ?)` 保持单调不减，并将 `insertVoiceEvent` 中的事件追加与会话状态更新纳入同一事务。
- 未配置令牌的本机服务增加 Host、Origin、Sec-Fetch-Site 和代理转发头校验，所有 POST 写入接口强制要求 `application/json` 媒体类型（非 JSON 返回 415），防范跨站请求伪造和 DNS 重绑定。
- SQLite 增加输入事件、语音会话、语音事件和训练样本复合索引，清理冗余的 idx_input_events_type 索引，并拆分训练样本筛选查询以命中索引。
- 共享核心构建时按字典序排序英文词表、上下文短词和自适应词以支持二分查找，单独生成保留原顺序的 `embeddedEnglishWords` 维持混输优先级。`Composer::refresh` 复用单次 `fullSyllables` 检查，消除 `Spellings::correction` 循环内临时字符串和 `History::predict` 的 `std::map` 堆分配，并补充回归测试接入 Windows 构建校验。
- 修复已确认分段后光标停在未确认前缀开头时按退格误删上一段末尾字母的问题。
- 将高频中文冲突词 `name`、`like`、`pinyin` 移至上下文词表，中文语境默认首选中文并保留英文在第二位，英文语境或包含大写时仍首选英文；`api`、`demo`、`open` 等日常英文词保留在英文词表中。完整拼音短语仅跳过小写混输拆分并保留显式大写混输，混输命中后保留 `mixed` 统计分类且仅对高置信非混输历史提权，历史中文偏好扩展到所有完整拼音串。
- Windows 修复上档数字行符号（如 `%`、`@`）后误触发半角小数点的问题，并在引号内输入数字、连字符、符号或 `Ctrl+V` 粘贴时保留成对引号状态。
- Windows TSF `Editor::reset()` 增加 `Editor::idle()` 短路（含 `Composer::englishContext()` 检查），空置按键透传时跳过冗余的组合清空与候选窗重绘，同时保留 `OnTestKeyDown` 对组词态的收起、英文上下文清空及数字/引号状态更新。
- Windows 听写改稿期间按 Esc 仅取消当前拼音组词并保持弹窗位置与引号状态，上下方向键、Tab、翻页键不再清空草稿，同时放行功能键和系统键。支持输入 `@#%&*`、`-`、`/`、`=` 及小键盘运算符，数字后按句号输出小数点，并将草稿光标改为独立琥珀色竖线绘制（支持尾随空格测量）。
- Windows 候选窗改为无宿主置顶工具窗（`WS_EX_TOPMOST` / `HWND_TOPMOST`），移除创建后的 `GWLP_HWNDPARENT` 修改并仅在首次显示或状态切换时置顶；优先按焦点窗口 DPI 缩放，仅在无焦点窗口且线程为 Per-Monitor Aware 时按引用计数安全调用 `shcore.dll` 查询显示器 DPI（96 DPI 兜底）；接受 `GetTextExt` 裁剪矩形时锁定宿主显示器与 `GetScreenExt` 范围，无插入点时依次回退到当前组词锚点、局部 `GetScreenExt`、窗口内起始鼠标位置与窗口边界。
- Android 跟踪提交、语音确认上屏、回车换行和退格删除后的选区变化，支持多码元 Emoji 与无效退格，对未知基线保守重置并限制待匹配队列上限与过期时间，避免延迟或合并的选区回调误清拼音组词。
- Android 键盘按键增加 1dp 暖灰描边、按底色明暗区分按下波纹，区分单次大写与大写锁定视觉状态，横屏键盘避开刘海屏与系统栏左右安全区；Windows 候选窗悬停序号改用深琥珀强调色以提升对比度。
- Android 输入法将竖屏候选栏与工具栏及设置页按钮触控高度补齐至 48dp，保留翻页与取消按钮在候选栏右侧并维持候选词条宽度。横屏按屏幕高度自适应调整顶栏与按键高度以守住 65% 高度上限，空格横滑改用缓存的系统 touch slop 并在越过阈值时立即触发首步、纵向松手保留容差，拼音预览栏拆分正文滚动区与右侧提示并在布局更新时跟随光标。
- Android 软键盘复用字母与符号按键行、候选词按钮池和工具栏视图，单次大写切回与输入刷新不再重建视图，复用候选按钮时重置按压波纹状态。
- 两端共用英文词表、依赖下载源和语音模型配置。Android 版本名和 Windows 语音请求的客户端版本从 package.json 读取。
- Windows 听写按本机用户目录生成随机设备标识。自定义模型支持独立标识和版本，记录中省略模型路径。环境令牌仅发往配对的服务地址。
- 扩展本地密钥、录音、词典和输入账本的 Git 忽略规则。服务鉴权测试每次生成临时令牌。

- Windows 组词时单按左或右 Shift 可原样上屏，保留大小写和已分段的完整拼音。按住 Shift 可继续输入大写和符号。写入失败可重试，松键时切走文档会取消旧组合。
- Windows 和 Android 中文模式单独输入标点时使用中文符号。Windows 补齐成对引号、省略号和破折号，Android 两页符号的键面与上屏内容同步。保留英文连打时的半角标点和数字后的小数点。

- 排序版本 4 支持英文连写和 `you`、`can` 的中文偏好排序，短词与长词补全可以同页显示。补充"小红书"。修复分段中移动光标导致候选截短、翻回首页和中间退格撤销整段的问题。
- Windows 保留移动光标或误按功能键前选中的候选。临时拿不到同步锁时保留待写文字，恢复后可带标点重试，成功只记一次。
- Android 修复加载词库期间首串漏字，切换选区时清空旧候选。数字与符号分两页等高显示，切层保留拼音和中英文标点状态。回车随组词显示"原文"或"重试"，退格按选区位置删除。

- 排序版本 3 支持拼音中间夹英文、连续大写缩写、英文缩约词和短词上下文。首次输入 `tucneg` 可选"图层"，保留正常拼音首选和大小写原文。
- Windows 修复接斜杠、括号、@ 或 0 时丢字、Shift 点击误加符号和触控板轻触翻页。按下后拖出可取消，候选窗跟随 TSF 插入点，同框更换选区时收起。
- 两端选词带标点可一次提交整句，写入失败后继续输入会先重试上一词。Android 支持空格横滑修改拼音，松开退格键时取消排队的连删。

- 排序版本 2 使用随包词典和本机确认记录识别多打的字母，支持连按纠错和常用词相邻字母互换。保留下一段拼音的起始字母，修复连续输入分隔符时的意外提交。
- Windows 候选窗跟随 TSF 插入点和宿主窗口，失焦收起。支持悬停、滚轮、方向键跨页选词、拼音中间修改、小键盘、标点连同选词提交。
- Android 固定右侧翻页和取消按钮，支持单次大写、长按大写锁定、长按退格和中英文逗号句号切换。

- Windows 候选窗支持不抢焦点的箭头翻页和点击选词。两端按绝对序号选取 Rime 候选，支持跨页分段、退格和末页选择。修复 Windows 在同一宿主停用再激活后首次绘制可能崩溃的问题。
- 共享核心增加英文及连续中英混输候选、大小写原文、个人词排序、前缀补全和单字母纠错。两端从本机确认记录恢复偏好。Android 拒绝未知输入类型的个性化，修复重试上屏漏记选词。
- 选词事件增加来源、对应拼写和排序版本。统计和 Osmat 概览增加分类计数，新增带时间权重的只读选词样本查询。

- Windows 候选窗分行显示拼音与候选词，增加行末光标、单独的翻页指示、浅金首词和柔和圆角阴影。窄屏按词换行，听写正文与操作提示分层显示。
- Windows 隔离宿主增加 `wdwdad` 翻页、焦点、取消清空和选词失败重试回归。构建支持 `-OutputDirectory`，可在日常应用占用 DLL 时独立生成整套文件。

## [0.8.1] - 2026-12-21

- Android 选词和听写同步在断网、超时、HTTP 408、429、5xx 后自动退避，最长间隔 120 秒。保存配置后按新地址和授权重查队列。增加可控时钟回归测试。
- Windows 同一账本的语音补传在文件锁内重读回执、发送并写回，增加双进程并发请求计数测试。
- TSF 在范围缺失、无法读取、含未知值或敏感项时拒绝拼音和听写。隔离宿主增加异常属性和输入中途失去范围的回归测试。
- Android 设置页增加品牌插画、键盘状态和分组设置，优化软键盘、听写工具栏与首选词。Windows 候选窗使用暖白底、首选词高亮和按屏幕缩放的字体。Android 版本为 9 / 0.8.1。

## [0.8.0] - 2026-12-21

- Windows TSF 增加 Ctrl+Alt+J 听写。候选窗显示实时识别，Enter 停止、拼音改稿、Enter 上屏，Esc 或切换输入框取消。写入失败保留草稿。
- Windows 听写按授权地址补传，校验会话和每个事件的回执。网络中断后复用原 ID、发生时间和模型版本，支持 `--sync` 立即补传。
- 修复 Windows 语音源码尾部和换行损坏、遗漏 Vosk 中间结果、干净构建缺少运行库及测试依赖本机录音的问题。
- 两端共用一份校验过的中文模型压缩包。Android 构建版本同步至 8 / 0.8.0。

## [0.7.0] - 2026-12-21

- 增加 jizhu-input.osmat.v1 接入协议、能力清单和时间范围概览。
- Osmat 概览提供输入统计、语音统计、模型版本和训练集参数，不包含原始文本或音频。
- 增加独立 Windows 语音入口，支持 WAV 和默认麦克风的 Vosk 流式识别、人工纠正、取消和服务端上传。
- Windows 语音上传前追加本地事件账本，上传失败时保留会话、识别和纠正数据。
- Android 版本同步到 7 / 0.7.0，继续提供 ARM64 和 x86_64 APK。
- 忽略 Windows 语音构建输出和本地模型目录，避免发布产物进入源码提交。

## [0.6.0] - 2026-12-21

- Android 6 / 0.6.0 接入 Vosk 中文离线流式听写，支持录音预览、拼音改稿、重说、取消和确认上屏。
- 以应用和识别原文查找本机纠错记录，按时间衰减推荐常用改法，支持还原。
- 听写和拼音独立控制同步，语音会话按原 ID 补传。服务增加按天的语音统计，同毫秒事件按识别、纠错、结束顺序返回。
- Android 目标 API 升至 37，明确排除应用数据的系统备份与迁移。

## [0.5.0] - 2026-12-21

- Android 5 / 0.5.0 和 Windows x64 接入共享 librime 组合器、简体拼音词库和个人词典，支持分段选词、翻页和退格。
- Windows 增加候选窗口、输入范围检查、上屏重试与隔离 DLL 测试。两端本地事件只记录已成功提交的选词。
- Android 使用 SQLite 记录选词，默认关闭同步。队列按目标地址隔离，收到对应事件 ID 才确认。
- 服务加入访问令牌、JSON 语义幂等比较、训练时间截止及权重参数复用，保留旧样本查询。

## [0.4.0] - 2026-12-21

- 增加可编译的 Windows TSF 原型和 COM 注册入口。
- 增加 Windows 本地拼音组合与 UTF-8 输入事件账本。
- 增加 MinGW 构建脚本和当前用户注册说明。

## [0.3.0] - 2026-12-21

- 增加独立 Android IME 模块。
- 增加可配置自建服务地址的输入法设置页。
- 增加真实文本提交、退格、空格、回车和候选词输入。
- 增加本地 NDJSON 输入事件账本和异步 HTTP 上报。

## [0.2.0] - 2026-12-21

- 为输入事件、语音会话和语音事件增加幂等重试。
- 增加按时间、设备、类型查询原始输入事件的 API。
- 增加语音会话详情和事件查询 API。
- 增加训练样本查询 API。
- 增加 HTTP API 契约测试。

## [0.1.0] - 2026-12-20

- 初始化机杼输入独立项目。
- 增加带设备时间、接收时间和模型版本的不可变输入事件存储。
- 增加语音会话和用户纠正事件存储。
- 增加基于半衰期的训练样本时间权重计算。
- 增加本地 SQLite HTTP API 和基础统计接口。
