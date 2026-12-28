# AI 请求稳定性验收记录

日期：2026-12-17。实施基线：`77de72fa6f18b4831b7ddb32963467bf04ea9318`。

> **历史证据说明（2026-12-18）：** 本记录对应迁移前的实现，其中涉及 `skill_execute`、
> 影视适配器、戏曲本地点击、确定性外环和首页补搜的用例（如 V01/V02、C04 戏曲复核）
> 证明的是已移除的 Java 自动操作引擎。请求稳定性通用合同（固定目录、末尾新图、
> 多调用、60 秒 + 10 秒收尾、取消与安全）仍然有效。当前手册架构的验收见
> [APP_SKILLS.md](APP_SKILLS.md)，其真机验收尚未执行；本记录不能当作新架构的验收结果。

本记录区分三种证据：JVM/假 HTTP/假 ADB 的自动验证、SK-L1002 真机验证、供应商返回的真实 Token 与缓存统计。自动验证不能替代真机，真机回答正常也不能替代多工具、超时竞争等可控故障注入。

## 1. 交付范围

- 每个任务只冻结一次工具目录；基础、屏幕、可选影视和全部合规 MCP 声明在普通轮、复核轮、HTTP 重试及收尾轮保持一致，`tool_choice` 始终为 `auto`。
- 流式多调用按 `index` 聚合，整批校验后按序串行执行；一条 `assistant` 调用组后紧接同数量、同顺序、同 ID 的 `tool` 回执。
- 删除模型轮数、屏幕动作、原生和 MCP 调用次数配额，统一为 60 秒执行窗口；到点只允许一次最多 10 秒的收尾请求。
- 每次 HTTP 尝试共享首次加三次截图重试预算；最新图只位于本次 `messages` 末尾，失败时保留工具目录并禁止无图屏幕动作。
- 保留取消、再次唤醒、配置撤权、反馈隔离、Wi-Fi/蓝牙保护、用户意图校验和重复副作用防重；包名和页面文字不再触发整页敏感保护。

## 2. 34 项自动验收矩阵

测试主体为 `RequestStabilityScenarioTest`，MCP 协议、影视、安全和取消的底层行为同时由对应专项测试覆盖。所有请求、图片、页面和模型响应均为合成数据。

| ID | 覆盖内容 | 主要测试/证据 | 自动结果 |
|---|---|---|---|
| C01 | 关闭看图，0/2 MCP，基础目录与无图 | `c01C02StableDeclarationsAcrossOrdinaryNativeMemoryAndInfoTasks` | 通过（JVM/合成） |
| C02 | 跨聊天、原生、记忆、信息任务的目录和系统提示词稳定 | 同上，`ConversationHistoryTest`、`MemoryPolicyTest` | 通过（JVM/合成） |
| C03 | 首轮、执行、复核、HTTP 重试的目录与唯一尾图 | `c03F07GoldenBatchRetriesOnlyTheTailAndKeepsOneClosedGroup` | 通过（JVM/合成） |
| C04 | 复核/收尾多调用全部拒绝，第 8 轮不转只读 | `c04ReadOnlyAndFinalTurnsRejectWholeBatches`、`d01TwelveTurnsStillRunsUnderSixtySeconds` | 通过（JVM/合成） |
| C05 | 本地直通、取消、复述、未配置和独立连接检查 | `c05LocalPathsWithoutModelNeverDiscoverMcp`、`AssistantController`/`SettingsView` 专项测试 | 通过（JVM/合成） |
| M01 | 双端点 16 项、乱序、碰撞别名、无凭据/URL 泄漏 | `m01AllConfiguredToolsAcrossPagesAndCollisions`、`RemoteToolsTest` | 通过（JVM/合成） |
| M02 | 缓存、过期、超时、游标循环和下一任务恢复 | `m02DiscoveryCacheExpiryTimeoutAndCursorLoop`、`RemoteToolsTest` | 通过（JVM/合成） |
| M03 | MCP 与夏杰并存、未授权调用、任务中撤权 | `m03NativeStillWorksWithMcpAndRevocationStopsOldTask` | 通过（JVM/合成） |
| F01 | 纯信息免图；隐含、复合及屏幕指代仍取图 | `f01OnlySimpleWeatherAndNewsSkipFrames` | 通过（JVM/合成） |
| F02 | 0～3 次瞬时失败后成功，分别抓 1～4 次 | `f02TransientFailuresRetryUntilFirstGoodFrame` | 通过（JVM/合成） |
| F03 | 持续失败后点击、滑动、按键均不执行，目录不删 | `f03FourFailuresKeepCatalogAndExecuteNothing` | 通过（JVM/合成） |
| F04 | 上传前换图与共享四次预算 | `f04StaleBeforeUploadRetakesWithinSameBudget` | 通过（JVM/合成） |
| F05 | 撤权、旧式截图安全异常、隔离失败、无障碍关闭、预算不足 | `f05NonTransientFailuresDoNotRetryOrAct`、屏幕安全/隔离专项测试 | 通过（JVM/合成） |
| F06 | ASR 预览复用、过期、窗口切换、失败和晚到 | `f06AsrPreviewConsumedOnceOrDropped`、`FrameSlotTest` | 通过（JVM/合成） |
| F07 | 双调用、503 重试、无图及恢复，批次只执行一次 | `c03F07GoldenBatchRetriesOnlyTheTailAndKeepsOneClosedGroup` | 通过（JVM/合成） |
| T01 | 同轮 2/3/4/5/12 个调用及完整回执 | `t01TwoToTwelveCallsPerTurnAllExecute` | 通过（JVM/合成） |
| T02 | 乱序交错索引和旧服务单项兼容 | `t02InterleavedIndexesAndLegacySingleCall`、`ChatClientTest` | 通过（JVM/合成） |
| T03 | 重复 ID、坏索引、未知名称、第二项错误、截断/回显图片 | `t03MalformedBatchesExecuteNothing` | 通过（JVM/合成） |
| T04 | 重复查询复用、预取命中、单查询失败不拖垮独立项 | `t04DuplicateQueriesReuseCacheAndFailuresStayLocal` | 通过（JVM/合成） |
| T05 | 同帧双点击及搜索后按键不复用旧帧 | `t05StaleFrameConsumedBeforeNextAction` | 通过（JVM/合成） |
| T06 | 同轮两条偏好加天气；普通聊天不能写入 | `t06TwoSavesAndWeatherExecuteInOneBatch` | 通过（JVM/合成） |
| T07 | 同批及跨轮 MCP，投递不明不重发 | `t07McpCallsAcrossTurnsAndUnknownDispatch` | 通过（JVM/合成） |
| T08 | 原生接管、超时/再次唤醒、下一请求失败与迟到响应 | `t08NativeHandoffTimeoutAndRewakeIsolation` | 通过（JVM/合成） |
| V01 | 四模式和适配器只影响初始目录，SHADOW 请求等同 BASELINE | `v01VideoCatalogDependsOnlyOnInitialCapability`、四模式构建 | 通过（JVM/合成） |
| V02 | 结构化影视目标混合批、去重、敏感/证据不足 | `v02VideoGoalCannotBeBypassedByMixedBatch`、`LoopScenarioTest` | 通过（JVM/合成） |
| D01 | 第 12 轮完成，第 8/9/11 轮仍可执行 | `d01TwelveTurnsStillRunsUnderSixtySeconds` | 通过（JVM/合成） |
| D02 | 6 次新帧屏幕动作和 3 个独立夏杰目标 | `d02NoLegacyActionOrNativeQuota` | 通过（JVM/合成） |
| D03 | D-1ms、恰好 D、定时器晚触发 | `d03ExactDeadlineAndLateTimer` | 通过（JVM/合成） |
| D04 | 流半截、HTTP 退避、抓图、MCP、影视内环超时 | `d04TimeoutDuringEveryBlockingStage` | 通过（JVM/合成） |
| D05 | 批内部分完成及全完成未追加时的唯一闭合 | `d05PartialBatchFinalizationClosesAllReceipts` | 通过（JVM/合成） |
| D06 | OFF/TEXT_INFO/新图/换图/失败收尾，含 MCP | `d06FinalPromptIsTheOnlyBodyChange` | 通过（JVM/合成） |
| D07 | 文字、工具、空回复、429/503、断流和持续到 F | `d07FinalResponseValidityAndSingleHttpAttempt` | 通过（JVM/合成） |
| D08 | 定时器/工作线程竞争及收尾中再次唤醒 | `d08ConcurrentFinalizationAndRewakeCancellation` | 通过（JVM/合成） |
| D09 | 批内跨 D、旧回调与新任务隔离 | `d09LateCallbackAndCrossGenerationIsolation` | 通过（JVM/合成） |

## 3. 黄金传输序列

场景为开启看图的 `BASELINE`，两个假 MCP，加基础 4 项和屏幕 3 项，共 9 个工具。用户合成输入为“查一下明天天气和财经新闻”。

| HTTP 尝试 | 模型结果 | 工具 | 图 | 实际副作用与协议结果 |
|---|---|---|---|---|
| 1 | `weather_query(w1)` + `news_query(n1)` | 9，冻结字节 A | 仅末尾 `F1` | 天气、新闻各执行一次；不重复执行 |
| 2 | HTTP 503 | 9，字节 A | 仅末尾 `F2` | 不回放工具；闭合计入 `w1`、`n1` 有序回执 |
| 3 | 最终文字 | 9，字节 A | 仅末尾 `F3` | 重试只改变瞬时尾部；最终答复，无额外调用 |

三次请求均为 `tool_choice=auto`。第三次的文本前缀包含且只包含一个 `assistant.tool_calls[2]` 组，后接 `w1`、`n1` 两条回执；`F1/F2` 不出现在后续上传。

## 4. 时间线证据

### 4.1 超过旧轮数上限

`D01` 每个模型回合推进 1 秒，前 11 轮均返回合法查询，第 12 轮返回文字。第 8、9、11 轮未切换只读或空目录；第 12 轮立即结束，没有收尾请求。相同查询按任务缓存复用，但每个调用 ID 都保留独立回执。

### 4.2 60 秒收尾

`D03/D06/D07` 在截止前完成时不发总结；到点仍未完成时原子停止业务派发，只组一次带原工具目录的收尾请求。收尾提示只追加一次；图文模式的提示位于最后一条 `user.content[0].text`，图片仍为最后一部分。收尾返回工具、空内容或传输失败均不执行工具、不进行第二次 HTTP；新唤醒/取消优先，旧任务不能迟到播报或写历史。

## 5. 同条件合成性能对照

同一 `RequestPerfHarnessTest` 通过动态 `TaskRunner.Port` 分别运行在基线和当前源码。模型响应固定推进 1000ms，下列为确定性合成结果，不是设备时延、真实 Token 或缓存命中率。

| 场景 | 指标 | 基线 | 当前 |
|---|---|---:|---:|
| 隐含天气 | 模型请求 / 模拟总耗时 | 2 / 2450ms | 2 / 2000ms |
| 影视全屏 | 模型请求 / 模拟总耗时 | 3 / 6900ms | 2 / 5900ms |
| 影视全屏 | 消息 UTF-8 总字节 / 工具目录变化 | 2625 / 2 | 1409 / 0 |
| 纯天气 | 抓图 / 图片上传 / 消息字节 | 1 / 1 / 657 | 0 / 0 / 364 |
| 单击复核 | 工具目录变化 | 1 | 0 |
| 第 1 次抓图失败后恢复 | 抓图次数 / 成功附图 / 模拟总耗时 | 1 / 否 / 1000ms | 2 / 是 / 1120ms |
| 前 2 次抓图失败后恢复 | 抓图次数 / 成功附图 / 模拟总耗时 | 1 / 否 / 1000ms | 3 / 是 / 1370ms |
| 前 3 次抓图失败后恢复 | 抓图次数 / 成功附图 / 模拟总耗时 | 1 / 否 / 1000ms | 4 / 是 / 1870ms |

固定完整目录会增加工具声明总字节，例如隐含天气场景由 4184 增至 5888，单击复核由 2094 增至 5888。不能据此宣称总输入 Token 必然下降；收益来自减少部分模型请求、查询等待和重复环境消息，成本来自常驻完整工具声明。真实输入 Token 和缓存统计见真机章节，供应商未提供时必须记“不可用”，不能写成 0。

## 6. 构建与自动测试

以下为最终源码复跑结果；旧构建目录只作为历史证据，不替代最终源码验证。

| 项目 | 结果 |
|---|---|
| 默认 `BASELINE` 单测 | 482 项通过，0 失败/错误/跳过 |
| `SHADOW` 单测 + Release | 482 项通过；Release 构建成功 |
| `GUARDED` 单测 + Release | 482 项通过；Release 构建成功 |
| `VIDEO` 单测 + Release | 482 项通过；Release 构建成功 |
| `lintRelease` + 默认 Release | 通过；最终 APK 为默认 `BASELINE` |
| 假 ADB 部署/回滚 | 23/23 通过 |
| FIFO 屏幕流 | 39/39 通过；无图片落盘 |
| `git diff --check` | 通过 |

## 7. 真机与真实模型验收

目标：用户指定的 SK-L1002 / Android 9 测试盒子（设备地址不进入公开仓库）。部署必须使用同签名 `adb install -r` 路径，先备份，不清应用数据，不导出凭据、请求正文或截图。

| 项目 | 结果 |
|---|---|
| 设备在线、版本、服务和无障碍连接 | 通过：SK-L1002/Android 9；WakeService 前台 `foregroundId=1001`；灵犀无障碍真实连接；网络保护运行，Wi-Fi/蓝牙均为 1 |
| 默认 BASELINE 安装与配置保留 | 通过：最终同签名覆盖安装；设备与本地 APK SHA-256 均为 `d76ddd5c7e0c43a5d067545e8f18ee4df5021873dfc9e9c0f365c368fe5604cb`；`firstInstallTime=2026-12-14 22:01:22` 不变；设置文件部署前后及采样后 SHA-256 一致（设置摘要不公开） |
| 看图关闭的基础问答、夏杰、记忆及 MCP 并存 | 待真机验收 |
| 纯天气/新闻免图、普通/隐含/复合请求取图 | 普通问答、纯天气、天气+财经各 10 次符合策略；独立新闻免图和隐含天气“出门需要带伞吗”取图并由模型调用天气工具均已补测通过 |
| 多工具、失败项、同帧双点击、只复核返回调用 | 真实模型同轮 2 调用已连续 10 次执行并闭合；5+ 调用、失败项、同帧双点击及只复核返回调用仍以 JVM 故障注入为证据 |
| 影视、戏曲、窗口切换、无障碍和页面内容兼容 | 影视真实功能未通过，详见 7.1；其余组合仍待真机矩阵验收 |
| 再次唤醒与迟到响应 | 快速二次文字唤醒后旧任务无迟到完成指标、新任务正常结束；真实麦克风及 MCP/截图/批内/收尾中的受控竞态仍待验收 |
| 第 12 轮、60 秒收尾和收尾中再次唤醒 | 第 12 轮为 JVM 假时钟证据；影视压力样本 5 次进入 60 秒收尾，均只有一次收尾 HTTP、未超过 10 秒、截止后派发 0；收尾中再次唤醒待受控验证 |
| 缓存命中率、输入 Token、请求数、抓图成功率、整体耗时 | 最终同口径采样完成，见 7.2；普通问答时延回退已保留，影视未通过；供应商缓存字段均为 -1，记“未提供” |

### 7.1 当前真实模型采样（新版默认 BASELINE）

样本使用设备测试文字入口，不是麦克风口述唤醒；问题与旧版普通问答对照相同。每类先预热一次，下表不含预热和早期取证脚本误配的废弃样本。总耗时取任务 `executionMs`，不含后续 TTS 阅读时间；P95 使用 10 个样本的最近秩值。请求正文、回答正文和截图均未保存到仓库。

| 场景 | 样本 | 模型请求 | 实际工具执行 | 成功上传图/上传尝试 | 输入 Token 总量 | 平均/中位/P95 耗时 |
|---|---:|---:|---:|---:|---:|---:|
| 普通问答 | 10 | 10 | 0 | 10/10 | 55,480 | 4913.6 / 4263.5 / 10194ms |
| 纯天气 | 10 | 10 | 0（本地预取） | 0/0，`TEXT_INFO` | 48,550 | 2010.1 / 1904.0 / 2979ms |
| 明天天气+财经新闻 | 10 | 20 | 20（每轮同批 2 项） | 20/20 | 115,370 | 7990.4 / 8133.0 / 8970ms |
| 单击影视仓图标并复核 | 10 | 20 | 10 | 20/20 | 123,544 | 18026.2 / 18098.5 / 19413ms |
| 电视剧西游记并全屏 | 10 | 53 HTTP（51 模型回合，含 5 次收尾） | 43 | 47/53 | 319,466 | 54777.3 / 60945.0 / 69802ms，含收尾 |

本节是此前候选包的内部 `executionMs` 采样，只用于行为和资源计数，不能与旧版外部 wall time 直接比较。最终安装包的同方法对照以 7.2 为准；早期日志轮询和 Token 重复计数的废弃样本未纳入任何表格。

以上每个样本 `toolSetChanged=0`。普通问答和双查询的旧版缓存字段也为 -1；新版全部场景均为 -1，因此缓存命中率及命中/未命中 Token 总量均为“供应商未提供”，不是 0%。

影视样本不能记为功能成功：已观察终帧停在快速搜索或详情页，未取得可靠全屏/播放证据，首个样本还出现了年份、类型不匹配的结果。10 次中 5 次进入 60 秒收尾，所有样本 `postDeadlineDispatches=0`；收尾均只有一次 HTTP 且未超过 10 秒。这里的 53 次 HTTP 含 5 次收尾及普通重试，47/53 是包含收尾无图降级在内的实际上传成功率，不能把传输层闭合冒充影视任务成功。影视真实功能验收结论为**未通过**，需要单独修复和复测。

### 7.2 最终安装包的同口径真机对照

最终包重新按旧版相同外部 wall time 方法测量：从测试文字注入开始，到日志进入“正在等待唤醒/播报不可用”为止。每类先预热 1 次，再保留 10 次；问题、设备、服务、模型、设置和授权保持一致。修正后的脚本只汇总 `model ms` 行的 Token，并限制日志读取范围；预热、测量脚本废弃样本及后续 TTS 阅读均不计入下表。截图列为成功观察数/模型请求数，纯天气的 `0/0` 是预期免图，不是失败。

| 场景 | 版本 | 请求数 | 输入 Token | 成功图/请求 | 平均/中位/P95 wall time |
|---|---|---:|---:|---:|---:|
| 天空为什么是蓝色 | 旧版 `77de72f` | 10 | 55,324 | 10/10 | 5727.3 / 5803.5 / 6603ms |
| 天空为什么是蓝色 | 最终版 | 10 | 57,406 | 10/10 | 8121.5 / 8254.5 / 10432ms |
| 今天天气怎么样 | 旧版 `77de72f` | 10 | 59,083 | 10/10 | 7716.3 / 7561.0 / 10460ms |
| 今天天气怎么样 | 最终版 | 10 | 48,550 | 0/0，`TEXT_INFO` | 3407.4 / 3395.5 / 4696ms |
| 明天天气+财经新闻 | 旧版 `77de72f` | 24 | 148,889 | 24/24 | 17417.3 / 19695.5 / 22035ms |
| 明天天气+财经新闻 | 最终版 | 20 | 119,116 | 20/20 | 15240.6 / 15555.0 / 17324ms |

- 普通问答请求数不变，输入 Token 增加 3.76%，平均 wall time 增加 41.80%，P95 也明显增加，属于**性能回退**。日志显示每个样本仍只有 1 次模型请求和 1 次成功抓图，没有额外 Loop；增长发生在单请求的模型与抓图等待，不能把原因归结为更多工具执行。现有数据不足以进一步拆分供应商波动和端侧等待的贡献，需要后续同窗口复测。
- 纯天气请求数不变，输入 Token 下降 17.83%，平均 wall time 下降 55.84%，并少抓 10 张图。
- 双查询请求数下降 16.67%，输入 Token 下降约 20.00%，平均 wall time 下降 12.50%。旧版只有 7 次完成 3 请求顺序查询，3 次一次请求后直接回答；最终版 10/10 都在首轮同批返回两个工具、第二轮回答，共 2 请求。
- 最终三类样本 `toolSetChanged=0`，双查询同批双调用响应 11/11（含预热）。缓存字段继续全部为 -1，因此无法给出缓存命中率或命中/未命中 Token 总量。
- 旧版单击探针首次点击后超过 90 秒未复核或结束，已取消，无法补齐诚实的 10 次基线对照；最终版单击 10 次数据见 7.1。旧版影视有效采样 5 次，平均 wall time 60400.6ms，全部停详情页；第 6 次超过 90 秒后按停止条件终止。其样本数和计时口径与 7.1 不同，不计算虚假的影视提升百分比。

因此，第 9.3 节要求的完整设备性能矩阵**尚未全部满足**：普通问答出现回退，单击基线和影视同口径对照不完整，影视功能未通过。本记录只宣称表内已测指标，不宣称整体性能或全部真机验收通过。

## 8. 修改文件与主要改动

- 请求生命周期：`AssistantController.java`、`TaskSession.java`、`TaskBudget.java`、`TaskRunner.java`、`TaskMetrics.java`、`FrozenToolCatalog.java`、`OutcomePolicy.java`。
- 多调用与传输：`ChatClient.java`、`ChatResponse.java`（仅既有用量模型）、`ExecutionPolicy.java`、`ToolSpec.java`。
- MCP：`RemoteTools.java`、`McpClient.java`、`McpTool.java`。
- 截图与执行：`FrameSlot.java`、`FrameRetryPolicy.java`、`FrameCaptureException.java`、`ScreenController.java`、`ScreenBudget.java`、`RootBridge.java`、`GoalExecutor.java`、`OperaSkill.java`、`TaskNotebook.java`、`IntentRouter.java`。
- 提示和界面：`system_prompt.md`、`loop_guarded.md`、`loop_video.md`、`sharjeck_capabilities.md`、`SettingsView.java`、`DiagnosticsView.java`。
- 测试：上述模块对应既有测试，以及新增 `RemoteToolsTest.java`、`RequestStabilityScenarioTest.java`、`RequestPerfHarnessTest.java`、`TaskMetricsTest.java`。
- 工程与文档：`.gitignore` 排除本地构建/隔离验证产物；`README.md`、`DESIGN.md`、`AI_DUAL_LOOP.md`、`VOICE_FEEDBACK.md`、`AI_REQUEST_STABILITY.md` 和本记录同步新合同与实测限制。

最终交付前以 `git status` 和 `git diff --stat` 再核对精确文件清单；`.codex-build/`、本地工具链、设备备份和性能 worktree 不进入提交。

## 9. 回退与遗留风险

- 默认发行包仍为 `BASELINE`。`BASELINE` 不是本次通用请求逻辑的关闭开关；发生越权、重复投递、旧图上传或旧任务继续动作时，必须使用部署前完整同签名 APK 备份回退。
- 多工具能力取决于兼容服务能返回合法数组；真实模型某次只选一个工具不是客户端失败，可控服务故障注入才是协议验收依据。
- 固定工具与末尾新图只提高缓存复用机会，不保证供应商命中。工具常驻可能增加输入 Token，必须和减少的请求数一起评价。
- `VIDEO` 仍受精确应用版本和生产适配器约束；模拟影视页面不能扩展为其他应用/版本的连续操作授权。
- 真机未能执行或无法控制的场景必须保留“待验收”，不得用编译成功或模拟回放替代。
