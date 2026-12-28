# 机杼输入项目规则

## 项目边界

- 本仓库维护独立的 Android 输入法、Windows TSF、文字输入核心、语音协议、统计和训练数据能力。
- Osmat 只通过公开协议接入个人资料、统计、模型状态和训练任务。
- 输入事件保留原始时间和模型版本。原始事件不可更新，只能追加新事件。

## 工程约定

- 对外署名统一使用 Tanner。
- 文档使用 UTF-8、纯 LF 和中文半角双引号。
- 修改代码、配置或文档时同步更新 CHANGELOG.md，并在本地提交。
- 首次克隆后运行 `npm run hooks:install` 启用 `.githooks/pre-commit`（提交前自动执行暂存文件的语法与文本卫生检查）。
- 先完成当前协议和数据闭环，再扩展 Android、Windows 和训练服务。
- 不为尚未验证的模型、网关或设备返回模拟成功结果。

## 当前阶段

Android IME 与 Windows TSF 复用 input-core 的 librime 组合器和本地 Vosk 中文模型。TSF 在独立进程中识别和补传，按用户确认上屏的结果记账。服务提供带时间权重的训练样本和 HTTP API，并通过 jizhu-input.osmat.v1 提供 Osmat 只读概览。Node 24 本地验证使用 `npm run check`、`npm run check:hygiene` 和 `npm test`（首次使用前运行 `npm run hooks:install` 安装提交前钩子）。Android 构建、单测与 Lint 验证使用 android-ime/gradlew testDebugUnitTest assembleDebug lintDebug（需 JDK 21、Node 24 与 Android SDK/NDK）。Linux C++20 便携单测先运行 node input-core/prepare.mjs android，再用 g++ -std=c++20 -Wall -Wextra -Werror 编译运行 input-core/test/*_test.cpp（-Iinput-core -I.deps/android）以及 windows-tsf/test/ 下除 composer_test.cpp 外的便携 *_test.cpp（-Iwindows-tsf/src）。windows-tsf/build.ps1 -Test 覆盖隔离宿主、原生编辑会话、语音程序和补传。windows-voice/build.ps1 -Test 可单测语音程序（无中文 SAPI 语音环境可传 -TestWav windows-voice/test/fixture.wav）。系统注册、日常应用和真人听写单列验收。

## 发布校验

- GitHub Release 发布后由 `.github/workflows/release-checksums.yml` 自动校验 `JizhuInput-<tag>-SHA256.txt`（要求按 `LC_ALL=C` 排序、LF 换行且覆盖除清单和 `*.json` 外的全部二进制附件），仅在清单缺失时由独立的 `publish` 任务补传且不覆盖已有清单，随后在 `attest` 任务中签发自定义类型 `https://github.com/xiaoran7/jizhu-input/attestations/release-checksums/v1` 的发布校验声明（该声明仅证明发布附件校验结果，不代表 CI 构建溯源）。
- 本地校验发布包完整性与签发声明：
  - 校验 SHA-256 清单：`sha256sum --check --strict JizhuInput-<tag>-SHA256.txt`
  - 校验 GitHub 发布校验声明：`gh attestation verify <asset-file> --repo xiaoran7/jizhu-input --predicate-type https://github.com/xiaoran7/jizhu-input/attestations/release-checksums/v1`
- 为已有版本（如 `v0.9.2`）手动补传清单或补签声明时，从默认分支 `main` 触发 `workflow_dispatch` 并传入已发布的 `tag`（格式 `vX.Y.Z`）。
