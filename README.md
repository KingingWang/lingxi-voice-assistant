# 灵犀 AI 助手

面向老人电视控制的轻量 Android 语音助手。沿用原厂“你好灵犀 / 灵犀灵犀”唤醒，
由夏杰完成 ASR/TTS；识别文字由本项目交给可配置的视觉模型，再选择夏杰原生控制、
短屏幕操作或远程 MCP 工具。

## 唤醒模型与兼容范围

**当前版本不需要附带“灵犀灵犀”唤醒模型。** 项目没有本地 KWS、sherpa-onnx 模型或
原生唤醒库，而是连接兼容固件已有的原厂服务
`content://com.iflytek.smart.voice.far`，由原厂服务完成唤醒并发送事件。AIDL 只是通信接口，
提示音由代码生成，ASR/TTS 则由设备上已安装的夏杰语音完成。

因此：

- 仓库不包含、也不需要从旧唤醒桥项目复制 sherpa-onnx 模型。
- 其他 Android 设备可以构建和安装 APK，但如果没有兼容的原厂唤醒服务，不能直接获得
  “你好灵犀 / 灵犀灵犀”唤醒能力。
- 当前完整部署脚本面向已 Root 的 SK_L1002 Android 9 盒子，并依赖原厂固件目录及夏杰语音。
  在其他设备执行 `scripts/deploy.sh` 或 `scripts/rollback.sh` 前必须重新适配，不能当作通用脚本。
- 夏杰语音、原厂固件和第三方内容应用不是本项目的开源组件，仓库不分发其 APK 或模型。

## 约束

- 不需要部署服务器，不包含 ASR/TTS 模型。
- 每次唤醒只运行一个短任务：普通任务 20 秒，已进入影视或戏曲看图流程最多 40 秒，屏幕动作仍最多 5 次；
  最多 5 次屏幕动作、最多 3 次 MCP 调用。
- 媒体内容中，夏杰处理音乐和视频；戏曲、豫剧、河南坠子等由本地路由直接进入屏幕流程，
  不允许模型把戏曲搜索或播放交给夏杰。
- AI 未配置时直接把用户原话交给夏杰。模型请求遇到非 200 响应时，在原任务时限内最多重试
  3 次（共 4 次请求），仍失败同样把用户原话交给夏杰；新唤醒可立即取消重试等待。
- 重复唤醒立即取消旧任务，旧网络响应不得产生副作用。
- 模型只能使用固定工具，没有任意 Shell、关闭 Wi-Fi/蓝牙或恢复出厂能力。
- Wi-Fi/蓝牙由命令过滤、无障碍限制、应用检查及独立 Root watchdog 共同保护。
- 截图和界面节点仅用于当前任务；长期记忆最多 8 条、400 字。

## 构建

需要 JDK 17、Android SDK Platform 35 和 Android SDK Build-Tools 35.0.0。仓库已包含
Gradle 8.9 Wrapper，不需要另外安装 Gradle。通过 `ANDROID_HOME` 指定 SDK，或在本机
`local.properties` 中设置 `sdk.dir`；`local.properties` 不会提交到仓库。

缺少 SDK 组件时，可用 Android SDK 的 `sdkmanager` 安装：

```bash
sdkmanager "platforms;android-35" "build-tools;35.0.0" "platform-tools"
```

然后执行：

```bash
./gradlew testDebugUnitTest lintRelease assembleRelease
```

APK 位于 `app/build/outputs/apk/release/app-release.apk`。

插件、测试依赖和 Wrapper 版本均已固定，Wrapper 还固定了发行包 SHA-256。相同源码可构建出
相同功能和资源内容，但不承诺不同机器生成的 APK 逐字节一致：当前 release 构建沿用各机器
自动生成的 debug 签名，签名和时间戳会影响最终哈希。仓库不包含任何私人签名密钥；在不同
签名版本之间覆盖安装前，需要先备份应用配置并卸载旧版本。

## 配置

打开应用后填写：

- API 地址：默认留空，填写自己的 OpenAI 兼容服务地址
- 模型：默认 `ds-v4f`
- API Key：仅保存在本机应用私有配置，不应写入源码
- MCP：可选远程 Streamable HTTP 配置

API 地址可填写根路径、`/v1` 或完整 `/chat/completions` 地址。所有模型请求都关闭思考。
未配置 API 或请求在产生操作前失败时，指令会回退给夏杰原生处理。

屏幕节点读取需要在系统无障碍设置中启用“灵犀 AI 助手”。只启用节点读取不会操作屏幕，
点击仍由固定 Root 命令执行。设备不使用应用内 `su`，而是部署仅接受截图、点击、滑动和
白名单按键的 Root 桥接；桥接目录仅当前应用可读，Android 端和守护端都会校验参数。
重装应用后应重新执行部署，以便桥接绑定新的应用 GID；API Key 保存在应用私有配置中，
重装后也需要重新填写。

## 自动截图与坐标

- 普通问答、换台等不需要看画面的请求不截图，避免增加首字延迟。
- 用户明确要求看/点屏幕、夏杰指令带 `observe_after=true`，或已经执行屏幕动作后，
  后续每次模型请求都会自动刷新并附带最新截图和节点，无需再调用观察工具。
  同一画面在 700ms 内被重复观察时可复用截图；任何点击、滑动或按键都会立即使缓存失效。
- 设备使用原生 JPEG 截图，送模型前最长边缩到 1024；截图与节点读取并行。
  节点读取是短预算内的可点击控件摘要，复杂页面未读全时由截图和坐标兜底。
- 历史截图会从模型上下文中省略，只保留最新画面；截图不落长期记忆。
- 点击优先使用最新节点；坐标兜底采用 0–999 归一化值并映射到真实分辨率，
  不直接使用压缩图片像素，避免 JPEG 缩放造成点击偏移。
- 明确的单动作请求只执行一次，下一轮关闭操作工具、只带图复核并回答；
  找剧、选片、全屏等多步任务仍保留工具循环。

## 缓存与记忆

- 流式请求声明 `stream_options.include_usage=true`，日志记录 `promptTokens/cacheHit/cacheMiss`，
  用模型服务返回的数据判断提示词缓存，不把应用列表或截图缓存当作模型缓存。
- 长期记忆同步落盘成功后才向模型报告保存成功，重启服务后继续注入系统提示词。

## 系统提示词（可手动修改）

- 完整系统提示词模板：`app/src/main/assets/prompts/system_prompt.md`。
- 夏杰完整能力表：`app/src/main/assets/prompts/sharjeck_capabilities.md`。
- `system_prompt.md` 中的 `{{SHARJECK_CAPABILITIES}}`、`{{INSTALLED_APPS}}`、`{{MEMORY}}`
  是固定占位符，必须各保留一次；程序会分别替换为夏杰能力表、已安装应用和长期记忆。
- Markdown 文件会原样进入模型上下文，没有隐藏注释或模板语法。修改后先运行单元测试，再重新
  构建并部署 APK；不支持设备上热修改。
- 实际读取入口：`AssistantController` 启动时通过 `PromptAssets` 读取并缓存两个文件；每次请求在
  `initialMessages(...)` 中注入动态内容。随后是两轮短期对话和当前用户文字；视觉任务再附最新
  截图与节点。

## 本地部署

目标设备是当前 SK_L1002 Android 9 Root 盒子。先确认 ADB 序列号，再运行：

```bash
TVBOX_ADB=192.168.1.100:5555 ./scripts/deploy.sh app/build/outputs/apk/release/app-release.apk
```

脚本会先备份到 `build/deploy-backup/<时间>`，然后安装新 APK、保留旧桥接 APK、更新
watchdog 和后台白名单。部署后在应用中填写 API Key，并开始功能验证。
`TVBOX_ADB` 必须显式填写，脚本没有默认设备地址。

如需回滚：

```bash
TVBOX_ADB=192.168.1.100:5555 ./scripts/rollback.sh build/deploy-backup/<时间>
```

## 验证

单元测试与 lint 是部署前置条件。真机验证不能只检查进程存在，还应覆盖：

- 提示音期间即可说话，夏杰最终识别文字能进入主项目。
- 连续两次唤醒会取消第一个任务，晚到结果不执行。
- 音乐、换台等夏杰原生指令，API 故障回退及普通问答播报。
- 影视搜索后的节点选择、坐标兜底、播放与全屏短流程。
- Wi-Fi/蓝牙关闭后的自动恢复，以及开机自启和回滚。

登录、验证码、支付和恢复出厂不属于自动操作范围。第三方内容是否可播放取决于盒子
已安装应用、账号和授权。

夏杰能力边界见 `docs/SHARJECK_CAPABILITIES.md`。

## 许可

本项目采用 MIT License，见 `LICENSE`。第三方代码与接口的来源和许可见 `NOTICE`、
`THIRD_PARTY_NOTICES.md` 及 `licenses/`。
