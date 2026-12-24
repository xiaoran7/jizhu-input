# 机杼 Windows TSF

## 中英切换

普通文本框空闲时单独轻按左或右 Shift，候选窗短暂显示 "英  English" 或 "中  中文拼音"。输入中轻按 Shift 仍提交整串原文。按住 Shift 输入字母、符号或使用组合快捷键时保留当前模式。切换输入框会取消未提交内容，语言保持到本次 TSF 停用。

英文模式把保留大小写的原文放在首项，空格确认并追加空格，回车直接提交原文。按数字或点击可选补全、纠错，按标点会提交高亮项再加半角标点。Shift 与 Caps Lock 叠加时输入小写。输入 `don't` 可直接在词中敲单引号。

## 自建站、选词和梦游

在仓库根目录运行下面任一命令，按提示输入站点令牌。每次配置以本次列出的开关为准。脚本写入当前进程和当前用户环境，重新打开目标应用后生效。`-ProcessOnly` 可限定为本终端及其新启动的应用。

```powershell
# 仅接收梦游词表
.\windows-tsf\configure.ps1 -Server https://ime.example.org -Dream
# 拼音选词、英文补全和纠错、梦游
.\windows-tsf\configure.ps1 -Server https://ime.example.org -Pinyin -English -Dream
# 关闭文字同步和梦游
.\windows-tsf\configure.ps1 -Disable
```

| 参数 | 环境变量 | 用途 |
| --- | --- | --- |
| `-Server` | `JIZHU_INPUT_SERVER` | 站点基地址，可带路径前缀。远程用 HTTPS，回环地址可用 HTTP |
| 交互输入 | `JIZHU_INPUT_TOKEN` | 文字服务 Bearer 令牌，使用用户环境变量保存 |
| `-Pinyin` | `JIZHU_INPUT_SYNC=1` | 上传拼音选词 |
| `-English` | `JIZHU_ENGLISH_SYNC=1` | 上传选中的英文补全和纠错 |
| `-Dream` | `JIZHU_DREAM=1` | 接收站点下发的梦游习惯 |

三个开关默认各自关闭。语音地址和令牌单独按[语音程序说明](../windows-voice/README.md)设置。选词在宿主确认写入后追加到本地账本。英文仅在候选与输入不同时记录，使用 `en-US`、`kind=english` 和完整小写拼写。空格确认英文原文、回车及 Shift 直接上屏都跳过记录。

上传 `POST /v1/input/events` 与下载 `GET /v1/input/habits?device_id=...` 共用 `windows-<GUID>`，标识保存在 `%LOCALAPPDATA%\Jizhu\Input\input-device.id`。站点管理页可据此单独关闭设备的梦游词表。后台进程启动时拉取，以后每 5 分钟刷新，失败后 1 分钟重试。收到合法词表后下次组词全量替换，版本 0 有效，空数组清除之前的下发词。当前组词的候选和高亮保持到这次输入结束。

## 听写

启用机杼后，把光标放在普通文本框。

1. 按 **Ctrl+Alt+J**，等候选窗出现 "正在听…" 后说话。语音在本机识别，候选窗实时显示草稿。
2. 按 **Enter** 结束录音。录满 90 秒也会进入改稿。
3. 用左右方向键或 Home / End 定位，退格或 Delete 删字。输入拼音后用空格或数字选词，也可以插入数字、空格、中文逗号和句号。
4. 选词结束后按 **Enter** 写入原输入框。若编辑器拒绝写入，保留草稿，按 Enter 重试。

按 Esc、切换输入框或停用机杼均会取消未确认的听写。Ctrl+Alt+J 由 TSF 在激活时申请，快捷键冲突时仍可使用拼音。

拼音和听写都要求宿主明确提供普通输入范围，包括 `IS_DEFAULT` 或 `IS_TEXT`。密码、私密、PIN、登录名、网址、邮件以及混合了任一敏感项的列表都交由宿主处理。若应用未提供范围、查询失败或返回了未知值，机杼也会放弃处理。组合或听写期间发现范围失效，当前草稿会被取消。

语音记录默认留在本机。设置 `JIZHU_VOICE_SERVER` 和 `JIZHU_API_TOKEN` 后重新打开目标应用，使输入法宿主继承配置。[语音同步和补传](../windows-voice/README.md)

## 拼音

- ← / → 逐个字母移动金色光标，Home / End 跳到首尾，退格和 Delete 分别删除光标前后的字母。英文单引号分隔音节。
- ↑ / ↓ 移动浅金高亮，可跨页，空格确认高亮项。主键盘或小键盘 1–9 选当前页对应的词。
- 在同一个箭头或词条上按下并松开鼠标，拖出后松开可取消。滚轮和触控板每滚动一格翻一页。按 PageUp / PageDown 或 `-` / `=` 也可翻页。窄屏会先收紧词间距，再将编号与候选词一起换行。
- 组词时单独轻按左或右 Shift，松开就提交整串原文，已选过一段也能取回完整拼音。按住 Shift 再按字母可输入大写，按 Shift+1 输入叹号。
- 识别为英文首选时空格会附加一个空格，按数字或点击只提交词本身。补全、纠错提示中的数字对应当前页候选。输入带数字的英文时，可先按回车保留原文，再敲数字。例如输入 `Windows`、回车、`11` 得到 `Windows11`。
- 按标点时，高亮的短词与余下的首选词一起上屏。中文模式下，新开输入框、取消候选或原文上屏后，直接按标点都出中文。Shift 配合引号键可依次输入左右双引号。单引号键在组词时分隔音节，空闲时输入左右单引号。数字后按句点可输入小数。直接用标点确认英文词时用半角。英文可连续输入 `hello/`、`code@` 和 `don't`。回车提交拼音原文，Esc 取消。写入失败时空格或回车可重试，在原位置继续打字母也会先重试上一词。
- 候选窗显示在当前应用上方，靠近工作区底部时向上展开，支持 TSF 选区坐标的编辑器移动时，候选窗跟随插入点。切换输入框、失焦或检测到选区变化会收起旧候选。
- 直接上屏的选词保存在 `%LOCALAPPDATA%\Jizhu\Input\input-events.ndjson`。听写改稿中的选词只修改草稿，最后随听写会话记录。

## 构建与验收

Windows x64 使用 Node 24、curl.exe、tar.exe、Windows PowerShell 和 MSYS2 UCRT64 的 g++。从仓库根目录运行

```powershell
powershell -ExecutionPolicy Bypass -File .\windows-tsf\build.ps1 -Test
```

`build/` 中的 `jizhu-tsf.dll`、`rime.dll`、`rime/`、`voice/` 和 `THIRD_PARTY_NOTICES.txt` 一起使用。首次初始化在 `%LOCALAPPDATA%\Jizhu\Input\rime` 部署词典。

如果日常应用正在使用 `build/` 内的 DLL，可用 `-OutputDirectory` 将本次构建及资源放到独立目录。系统加载的 DLL 由当前 COM 注册路径决定，已打开的应用可能仍在运行旧版。

```powershell
powershell -ExecutionPolicy Bypass -File .\windows-tsf\build.ps1 -OutputDirectory .\windows-tsf\build\preview
```

`-Test` 在隔离宿主中加载实际 DLL，使用 Windows 的 TSF 编辑会话、输入范围属性和隐藏的 Win32 EDIT 控件。测试宿主负责快捷键分发和焦点切换。脚本通过中文 SAPI 生成语音，或使用 `-TestWav .\sample.wav` 提供一段清晰的中文长句。它还会让临时服务在收到原文后断开连接，检查后台补传和去重。文字测试检查 Shift 切换、大小写、英文原文免记账、补全写入重试、独立授权、站点隔离、版本 0 的中英文候选和禁用设备的空词表。系统注册、日常应用和真人麦克风听写需另行验收。

隔离宿主用 `ITextStoreACP` 模拟范围属性缺失、空值、错误类型，用 `ITfInputScope` 模拟查询失败、空列表、未知枚举和普通与私密项混合。测试同时检查快捷键、普通按键以及听写中途范围变空。拼音和听写另有用例在按键预检通过后、写入前撤去有效范围，检查草稿取消、正文和账本未写入，恢复普通范围后可继续输入。

候选窗回归用例输入 `wdwdad`，核对拼音分段、首词和第九项编号。用窗口鼠标消息点击下一页和第十项，检查分段、退格、键盘重新选择、末页、失效输入范围与焦点。另测英文标点、中英混输、补全、纠错和重新激活后的个人排序。MinGW 的 `GenericTypographic()` 会跨 GDI+ 生命周期缓存对象，候选窗每次绘制都创建自己的 `StringFormat`。视觉验收时检查同一串拼音在不同缩放下的字号和对齐，再用长句检查换行后的光标、听写改稿和上屏失败提示。

## 系统注册入口

注册会写入当前用户 COM 路径、简体中文语言配置和 TSF 键盘类别。系统配置可能需要管理员权限。在专用验收环境的构建输出目录执行注册或卸载命令。

```powershell
regsvr32.exe .\jizhu-tsf.dll
regsvr32.exe /u .\jizhu-tsf.dll
```
