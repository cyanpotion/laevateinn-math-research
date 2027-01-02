# 0.3.x 功能验收表

这里记录当前源码对 [0.3.x 十组承诺](codex-roadmap.md)的支持范围。[0.3.0 发行回执](../../../docs/store/release-0.3.0.md)只适用于提交 `31891e85`。本文新增的入口不能倒推为已随旧包发行。书架与阅读室另见[阅读验收表](reading-acceptance.md)。

## 怎样查表

- **完整支持**表示在该入口的正常授权下实现了本行行为。**条件支持**表示还需额外授权、设备、宿主、允许的服务或特定会话状态。
- **明确不支持**表示产品明确阻止、拒绝或隔离该行为。**未实现**表示没有对应操作或实现。收到通知能否正确处理、玩家能否主动执行各有单独的行。
- **普通**指玩家对话，**研究**指本篇主笔。独审、投稿、预印本与独立通话的例外见对应行。协议行逐项覆盖随包 Codex 0.180.0 的 10 个服务端请求、90 个通知、19 类消息、5 种 RPC 错误和 28 类轮次错误。操作行还包含 Paseo 71d7d784 的旧名与交互、Responses 直连等非索引项。原始输入定义和基线见[协议对照](codex-protocol-audit.md)。
- **离线**为合成帧、无窗口界面或本地文件。**回环**为模拟 HTTP、OAuth 或 WebSocket 服务。**原版**为实际运行随包 Codex，配合本地探测或合成服务。**人工**列出还需操作的检查。测试类名是复验入口，执行结果须以对应提交的报告为准。跳过的用例不计通过。
- 原版回环、无窗口界面和真实游戏窗口分别记录。它们都不能证明外部账号可登录、真实模型会提问、远端收费正确、物理设备可用或跨网通话成功。实服核对须单独记录授权、输入、实际结果及剩余差异，避免录入凭据、收费材料或玩家原文。

## 复验

本表是状态数据源。在仓库根运行下列命令可检查重复、遗漏、错误分组、无效状态和失效测试入口。CI 另用 [check_codex_coverage.py](../../../scripts/check_codex_coverage.py) 对照随包实验版 schema，防止协议变化只改了表格。

```powershell
python -I -B -X utf8 scripts/check_codex_acceptance.py
$tests = python -I -B -X utf8 scripts/check_codex_acceptance.py --batch B01 --tests
./scripts/invoke-maven-wrapper.ps1 -B -ntp -pl src/laevateinn-math-research -am test "-Dtest=$tests" '-Dsurefire.failIfNoSpecifiedTests=false'
```

上例可换成 B02 至 B10。需要原版进程的用例须按 [Windows CI](../../../.github/workflows/build.yml) 提供 `laevateinn.codex.executable` 和 `laevateinn.codex.game`。Windows 作业用 `--ci-tests $tests` 核对下列「原版」测试入口，再检查 Surefire 报告。漏列测试类、执行数为零或跳过用例都会使作业失败。真实账号测试另见[直连与原版实测](direct-live-check.md)。

## B01 博士来信

[两条提问路径](codex-inbox.md)以原版 Default 模式为准。普通列含聊天、题面和单独讲解。研究列含主笔与手动讨论。投稿和预印本使用各自的授权。独审不收来信。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| request | `item/tool/requestUserInput` | 完整支持 | 完整支持 | 按题号回原请求。即使 isBlocking=false，有 RPC 编号仍走请求回复 | 离线 `CodexQuestionsTest`<br>原版 `CodexQuestionsTest` |
| notification | `serverRequest/resolved` | 完整支持 | 完整支持 | 按线程和请求编号失效待答卡，不能追发 | 离线 `CodexLegacyQuestionTest`<br>离线 `CodexQuestionsTest` |
| item | `userMessage` | 完整支持 | 完整支持 | 区分玩家原文与助手输出，只有核实送达的输入才进入对应会话 | 离线 `CodexQuestionChannelsTest`<br>原版 `DoctorChatSteeringJourneyTest` |
| item | `agentMessage` | 完整支持 | 完整支持 | 即使标记 final_answer，异步题与进度通知也不能写入答复或论文 | 离线 `CodexQuestionsTest`<br>离线 `CodexPhaseTest` |
| 操作 | 旧 RPC、编号和去重 | 完整支持 | 完整支持 | 兼容旧名 tool/requestUserInput。数字与字符串即使同形也分别回执，重复帧只处理一次 | 离线 `CodexLegacyQuestionTest` |
| 操作 | 选项、自由回答和多题 | 完整支持 | 完整支持 | 多题逐项作答。校验必填和选项，允许自填时接收自由回答 | 离线 `StudioQuestionsTest`<br>离线 `CodexQuestionsTest` |
| 操作 | 稍后、跳过与取消 | 完整支持 | 完整支持 | 稍后保留编辑内容。跳过发空答案，不能再答同一请求 | 离线 `StudioInlineQuestionsTest`<br>离线 `CodexLegacyQuestionTest` |
| 操作 | 异步题与同轮回答 | 完整支持 | 完整支持 | request_user_input_async 允许继续工作。在原轮可插话时按项目号和题序回送 | 离线 `CodexQuestionsTest`<br>原版 `DoctorChatSteeringJourneyTest` |
| 操作 | 单向进度通知 | 完整支持 | 完整支持 | send_message_to_user_async 仅供阅读，不能充当最终答复 | 原版 `ResponseQuestionParityTest` |
| 操作 | 晚答与草稿占用 | 条件支持 | 条件支持 | 核对原账号、对话、书库、论文和附件。只向符合条件的原空白草稿插入，不自动发送 | 离线 `StudioQuestionRoutingTest` |
| 操作 | 原画面答题及中英文切换 | 完整支持 | 完整支持 | 原对话与博士来信共用编辑内容，不双发，私密字段仅允许本机交互 | 离线 `StudioInlineQuestionsTest`<br>离线 `StudioQuestionsTest` |
| 操作 | 题面、单独讲解、研究桌与手动讨论的路由 | 完整支持 | 完整支持 | 普通、题面与单独讲解走原对话授权。主笔和手动讨论须绑定论文，答题不改变研究要求 | 离线 `StudioQuestionRoutingTest`<br>原版 `SinglePaperSteeringJourneyTest` |
| 操作 | 投稿与预印本 | 条件支持 | 条件支持 | 只回到原投稿或预印本对话，单独复核材料和授权，不能填入研究草稿或对外提交 | 离线 `StudioInlineQuestionsTest`<br>原版 `StudioPublicationNativeJourneyTest` |
| 操作 | 独审转发或私密答案写回 | 明确不支持 | 明确不支持 | 不允许独立复核借用玩家通道，私密字段不进入普通聊天记录或晚答草稿 | 离线 `CodexQuestionChannelsTest`<br>离线 `CodexExtensionsTest` |
| 操作 | 恢复待答题 | 条件支持 | 条件支持 | 保存可恢复的题目、页码、选项与安全草稿，重启后仅供核对。聊天需启用历史，论文来信按账号、书库、稿件、场景及适用版次隔离 | 离线 `StudioQuestionHistoryTest` |
| 操作 | 回看来信 | 完整支持 | 完整支持 | 本次运行可回看已读进度与已确认问答。送达不明不登记为已回答 | 离线 `StudioInlineQuestionsTest` |
| 操作 | 恢复原执行权限或自动重投 | 明确不支持 | 明确不支持 | 旧 RPC、审批、MCP 表单和私密字段不随重启恢复，送达不明不重投 | 离线 `StudioQuestionHistoryTest` |

## B02 拒绝、插话与恢复

原版把请求拒绝、轮次失败和本机传输错误分开报告。[错误清单](codex-protocol-audit.md)中的通知与终态都要单独重放。只有能确认尚未执行且授权仍有效的操作才允许重试。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| notification | `error` | 完整支持 | 完整支持 | 按线程、轮次筛选错误，原生重试后重新核对答复 | 离线 `CodexPhaseTest` |
| notification | `thread/status/changed` | 完整支持 | 完整支持 | 区分等待回答、等待审批、空闲和异常 | 离线 `CodexRpcRecoveryTest` |
| notification | `turn/started` | 完整支持 | 完整支持 | 按已确认的轮次号处理开始事件，防止把原生排队项接到本轮 | 离线 `CodexThreadHistoryTest` |
| notification | `turn/completed` | 完整支持 | 完整支持 | 核对终态、轮次、答复和错误，仅完整有效的结果能交稿 | 离线 `CodexAppServerTest` |
| notification | `item/started` | 完整支持 | 完整支持 | 标记本轮项目开始，重试前的项目不能证明新请求完成 | 离线 `CodexReconnectStartTest` |
| notification | `item/completed` | 完整支持 | 完整支持 | 核对消息类型、阶段、可见性和授权，再与终态去重 | 离线 `CodexPhaseTest` |
| notification | `rawResponseItem/completed` | 条件支持 | 条件支持 | 仅在有检索授权时接收相关页面操作和引文证据 | 离线 `CodexWebEvidenceTest` |
| notification | `rawResponse/completed` | 条件支持 | 条件支持 | 只作为进度，不增加账单、补齐正文或确认受理 | 离线 `CodexRpcRecoveryTest` |
| notification | `item/agentMessage/delta` | 完整支持 | 完整支持 | 显示当前答复预览，截断或缺终态时保留未完成状态 | 离线 `CodexAppServerTest` |
| rpc | `-32600` | 完整支持 | 完整支持 | 无效请求。识别服务关闭、无活动轮和轮次不符 | 离线 `CodexRpcRecoveryTest` |
| rpc | `-32601` | 完整支持 | 完整支持 | 方法不匹配。保留原输入，不按成功处理 | 离线 `CodexRpcRecoveryTest` |
| rpc | `-32602` | 完整支持 | 完整支持 | 区分无效参数与开轮或插话输入超长 | 离线 `CodexRpcRecoveryTest` |
| rpc | `-32603` | 完整支持 | 完整支持 | 服务内部错误。插话送达不明时停止重试 | 离线 `CodexRpcRecoveryTest` |
| rpc | `-32001` | 完整支持 | 完整支持 | 识别服务过载，不能仅凭繁忙状态重放工作 | 离线 `CodexRpcRecoveryTest` |
| error | `contextWindowExceeded` | 完整支持 | 完整支持 | 归类上下文窗口不足，按本轮证据判断受理 | 原版 `CodexContextWindowTest` |
| error | `flexUnavailable` | 完整支持 | 完整支持 | 弹性服务不可用，按临时异常处理 | 离线 `CodexRpcRecoveryTest` |
| error | `serverOverloaded` | 完整支持 | 完整支持 | 归类临时过载，保留未完成状态 | 离线 `CodexRpcRecoveryTest` |
| error | `policyCapacityUnavailable` | 完整支持 | 完整支持 | 按明确的失败或重试标记区分策略容量不足 | 离线 `CodexAppServerTest` |
| error | `httpConnectionFailed` | 完整支持 | 完整支持 | 标明 HTTP 建连失败，仅保留有效状态码 | 离线 `CodexPhaseTest` |
| error | `responseStreamConnectionFailed` | 完整支持 | 完整支持 | 区分响应流建连失败和传输中断 | 离线 `CodexPhaseTest` |
| error | `internalServerError` | 完整支持 | 完整支持 | 服务端内部故障按临时异常处理，隐藏诊断 | 离线 `CodexRpcRecoveryTest` |
| error | `badRequest` | 完整支持 | 完整支持 | 标明请求有误，不把错误转换为答复 | 离线 `CodexRpcRecoveryTest` |
| error | `responseStreamDisconnected` | 完整支持 | 完整支持 | 流中断时按已有回执判断是否已开始，保留未知用量 | 离线 `CodexPhaseTest` |
| error | `responseTooManyFailedAttempts` | 完整支持 | 完整支持 | 区分重试耗尽与首次连接失败，结合 HTTP 状态分类 | 离线 `CodexPhaseTest` |
| error | `activeTurnNotSteerable` | 完整支持 | 完整支持 | 识别审阅与压缩期间的插话拒绝，核对原轮 | 离线 `CodexPhaseTest`<br>离线 `CodexRpcRecoveryTest` |
| error | `other` | 完整支持 | 完整支持 | 通用失败保留已有的具体分类，未知载荷不进界面 | 离线 `CodexPhaseTest` |
| 操作 | turnTransition、无活动轮与预期轮不符 | 完整支持 | 完整支持 | 只有同一活动轮允许更正。切轮取消有独立原因 | 离线 `CodexRpcRecoveryTest` |
| 操作 | willRetry 与旧答复 | 完整支持 | 完整支持 | 仅布尔真表示原生重试。旧答复、旧工具提案不能交作新结果 | 离线 `CodexPhaseTest` |
| 操作 | 错序、截断、队列溢出 | 完整支持 | 完整支持 | 回执顺序决定能否收录插话。损坏或溢出不证明请求遭拒 | 离线 `CodexSteerReceiptTest`<br>离线 `CodexRpcRecoveryTest` |
| 操作 | 超时、写失败与服务退出 | 完整支持 | 完整支持 | 区分本机超时、写入失败、进程退出和服务明确拒绝 | 离线 `CodexAppServerTest`<br>离线 `CodexStdioCloseTest` |
| 操作 | 断线或重开后的草稿 | 条件支持 | 条件支持 | 有可恢复记录时回原会话核对。临时会话、隐私内容与附件遵守原保存规则 | 回环 `StudioChatTransportTest`<br>原版 `StudioInstructionsReopenTest` |
| 操作 | 仅通知、仅终态快照 | 完整支持 | 完整支持 | 只凭完整终态或匹配事件认定结果。仅有状态或残缺快照不能完成本轮 | 离线 `CodexRpcRecoveryTest`<br>离线 `CodexPhaseTest` |
| 操作 | 工具、稿件、抽卡与本机账本去重 | 完整支持 | 完整支持 | 断线不自动再抽卡、再写稿或重做已确认工具。未知支出保留待核对 | 离线 `AdvisorDrawReconnectTest`<br>离线 `ResearchAgentTest`<br>离线 `BudgetReconnectTest` |
| 操作 | 未知 RPC | 完整支持 | 完整支持 | 未识别的带编号方法回 -32601，不能当作通知执行 | 离线 `CodexToolProtocolTest` |

## B03 模型、用量和账号

[原版与游戏账号](codex-model-account.md)分开管理。原版通知描述当前连接，玩家仍需核对[游戏登录和订阅](client.md)。原生账号变化会使无法确认归属的用量失效。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| request | `account/chatgptAuthTokens/refresh` | 明确不支持 | 明确不支持 | 默认独立提供商连接按原请求编号明确拒绝外部托管刷新 | 离线 `CodexServiceActivityTest` |
| request | `attestation/generate` | 明确不支持 | 明确不支持 | 缺少合法证明提供方，关闭证明协商并明确拒绝，绝不伪造 | 离线 `CodexServiceActivityTest` |
| notification | `thread/tokenUsage/updated` | 完整支持 | 完整支持 | 显示最近一次 token 与有效上下文窗口，累计量按本轮差额去重 | 离线 `CodexAppServerTest`<br>离线 `CodexServiceActivityTest` |
| notification | `thread/sample/textDelta` | 明确不支持 | 明确不支持 | 原版独立采样有单独的编号和用量。游戏不自动发起额外采样，丢弃孤立增量 | 离线 `CodexServiceActivityTest`<br>原版 `CodexSampleProbeTest` |
| notification | `account/updated` | 完整支持 | 完整支持 | 识别切号、退出和工作区就绪。变更身份后停止采信旧连接读数 | 离线 `CodexRateLimitsTest` |
| notification | `account/gatewayOAuth/changed` | 完整支持 | 完整支持 | 区分准备、开始、成功和失败，过滤登录网址 | 离线 `CodexServiceActivityTest` |
| notification | `account/rateLimits/updated` | 完整支持 | 完整支持 | 只接收本连接的有效用量窗口，区分速率与消费控制 | 离线 `CodexRateLimitsTest`<br>离线 `CodexServiceActivityTest` |
| notification | `model/rerouted` | 完整支持 | 完整支持 | 提示本轮实际改路，仅显示已知公开模型名，保留首选模型 | 离线 `CodexServiceActivityTest` |
| notification | `model/verification` | 完整支持 | 完整支持 | 展示访问验证提示，隐藏内部载荷 | 离线 `CodexServiceActivityTest` |
| notification | `modelProvider/authRecoveryStarted` | 完整支持 | 完整支持 | 显示本轮服务开始恢复授权 | 离线 `CodexServiceActivityTest` |
| notification | `modelProvider/authRecoveryCompleted` | 完整支持 | 完整支持 | 报告授权恢复流程结束，继续等待本轮结果 | 离线 `CodexServiceActivityTest` |
| notification | `model/safetyBuffering/updated` | 完整支持 | 完整支持 | 区分安全缓冲开始与结束，避免误报断线 | 离线 `CodexServiceActivityTest` |
| notification | `account/login/completed` | 完整支持 | 完整支持 | 提示原生登录结果，不替换游戏所选账号 | 离线 `CodexServiceActivityTest` |
| error | `sessionBudgetExceeded` | 完整支持 | 完整支持 | 指出会话预算已到上限 | 离线 `CodexServiceActivityTest` |
| error | `usageLimitExceeded` | 完整支持 | 完整支持 | 提示账号用量耗尽，按账号状态停止派发 | 离线 `CodexUsageStopTest` |
| error | `apiKeySpendLimitExceeded` | 完整支持 | 完整支持 | 明确指出 API 密钥支出限制 | 离线 `CodexServiceActivityTest` |
| error | `projectSpendLimitExceeded` | 完整支持 | 完整支持 | 明确指出项目支出限制 | 离线 `CodexServiceActivityTest` |
| error | `organizationSpendLimitExceeded` | 完整支持 | 完整支持 | 明确指出组织支出限制 | 离线 `CodexServiceActivityTest` |
| error | `gatewaySpendLimitExceeded` | 完整支持 | 完整支持 | 明确指出网关支出限制 | 离线 `CodexServiceActivityTest` |
| error | `rateLimitExceeded` | 完整支持 | 完整支持 | 提示限流，单凭限流不会停用账号 | 离线 `CodexUsageStopTest` |
| error | `modelNotFound` | 完整支持 | 完整支持 | 提示模型不可用，不擅自更换偏好 | 离线 `CodexServiceActivityTest` |
| error | `unauthorized` | 完整支持 | 完整支持 | 要求核对授权，隐藏原始错误和登录凭据 | 离线 `CodexServiceActivityTest` |
| 操作 | 游戏订阅续期、令牌轮换和切号 | 条件支持 | 条件支持 | 使用游戏支持的订阅登录接口，轮换后再核对账号和失效状态 | 回环 `ChatGptAuthTest`<br>离线 `ChatGptAccountsTest` |
| 操作 | 直接登录 ChatGPT | 条件支持 | 条件支持 | 「设置 → 账号管理 → 登录」可选默认浏览器或复制链接，无须预填别名。授权成功并写盘核验后才出现本机账号 | 离线 `StudioLoginChoiceTest`<br>回环 `ChatGptAuthTest` |
| 操作 | 取消、失败与迟到登录 | 完整支持 | 完整支持 | 不创建空白账号，不把已取消的登录交给下一次操作。只清除仍属本次登录的剪贴板链接 | 离线 `StudioLoginChoiceTest`<br>离线 `ChatGptAccountsTest` |
| 操作 | 登录后自动显示名称 | 完整支持 | 完整支持 | 依次取核验后的名称、邮箱、服务账号标识，缺失时使用本机简称。同名加序号。退出后不再显示自动取得的身份信息 | 回环 `ChatGptAuthTest`<br>离线 `ChatGptAccountsTest`<br>离线 `AccountDisplayTest` |
| 操作 | 修改本机别名 | 完整支持 | 完整支持 | 按账号行改名，只变更所选本机记录。重登、重开仍优先使用手动别名，敏感内容拒绝保存 | 离线 `StudioAccountActionsTest`<br>离线 `ChatGptAccountsTest`<br>离线 `StudioAccountsTest` |
| 操作 | 退出登录 | 完整支持 | 完整支持 | 单独确认退出，清除该账号登录，保留本机账号记录及其他登录。未确认结果时不得报告清除成功 | 离线 `StudioAccountActionsTest`<br>离线 `AdvisorAccountsTest` |
| 操作 | 删除本机账号 | 条件支持 | 条件支持 | 本机再次点击确认，可按 Esc 取消。未登录也可删除。账号忙、被其他窗口锁定或绑定已变化时拒绝。移除注册及保存的登录，远端撤销可能失败 | 离线 `StudioAccountActionsTest`<br>离线 `AdvisorAccountsTest`<br>回环 `ChatGptAuthTest` |
| 操作 | 删除线上账号或转交原有委托 | 明确不支持 | 明确不支持 | 本机删除不注销线上账号。论文与研究历史保留，原有委托不会转给另一账号或重新添加的同名账号 | 离线 `ChatGptAccountsTest`<br>离线 `AdvisorAccountsTest`<br>回环 `StudioDualAccountJourneyTest` |
| 操作 | 远程更改账号或导出登录身份 | 明确不支持 | 明确不支持 | 登录、改名、退出与删除只允许本机操作。自动化不能取得账号名、邮箱和授权链接 | 离线 `StudioAccountDispatchTest`<br>离线 `DesktopPrivacyTest`<br>离线 `StudioLoginChoiceTest` |
| 操作 | HTTP 401、403、429、5xx 和其他状态 | 完整支持 | 完整支持 | 区分授权失效、权限受限、请求过频、服务异常和其他有效状态 | 离线 `CodexServiceActivityTest` |
| 操作 | 独立设备码登录与取消 | 条件支持 | 条件支持 | 需要原生身份的操作单独登录。核对登录编号、遮盖后的邮箱和账号，拒绝非官方地址 | 离线 `CodexDeviceLoginTest`<br>原版 `CodexDeviceLoginProbeTest` |
| 操作 | 隔离原生登录与游戏订阅 | 完整支持 | 完整支持 | 临时原生登录不借用游戏订阅授权。更换账号或取消后停止旧操作 | 原版 `CodexSessionCapabilitiesTest` |

## B04 计划、变更和审阅

原版提供计划和变更事件，Paseo 在本地增加确认。游戏的[计划卡](codex-plans.md)在原对话准备草稿。发送答复、变更研究要求和批准执行各有独立步骤。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| notification | `turn/diff/updated` | 完整支持 | 完整支持 | 重算汇总差异中的文件数、增删行数及修改区间起点，隐藏路径和内容 | 离线 `CodexPlansTest` |
| notification | `turn/plan/updated` | 完整支持 | 完整支持 | 显示步骤及完成数。只在允许计划的轮次开放更新工具 | 离线 `CodexPlansTest`<br>原版 `CodexPlansTest` |
| notification | `item/plan/delta` | 完整支持 | 完整支持 | 按完整行显示计划预览，定稿到达后替换预览 | 离线 `CodexPlansTest` |
| notification | `item/reasoning/summaryTextDelta` | 完整支持 | 完整支持 | 只汇集可公开的摘要文字 | 离线 `CodexChatActivityTest` |
| notification | `item/reasoning/summaryPartAdded` | 完整支持 | 完整支持 | 按摘要分段显示并去重 | 离线 `CodexChatActivityTest` |
| notification | `item/reasoning/textDelta` | 明确不支持 | 明确不支持 | 私有推理增量不进入活动、历史或 MCP | 离线 `CodexPlansTest` |
| notification | `turn/moderationMetadata` | 完整支持 | 完整支持 | 仅报告审核类别，原始审核数据不展示 | 离线 `CodexPlansTest` |
| notification | `warning` | 完整支持 | 完整支持 | 显示警告来源和作用范围，隐藏自由文本 | 离线 `CodexPlansTest` |
| notification | `deprecationNotice` | 完整支持 | 完整支持 | 显示弃用提醒，不转发服务原文 | 离线 `CodexPlansTest` |
| notification | `configWarning` | 完整支持 | 完整支持 | 配置警告可附有效行列位置，不泄露本机路径 | 离线 `CodexPlansTest` |
| item | `plan` | 完整支持 | 完整支持 | 有效定稿生成确认卡，重试或插话使旧计划失效 | 离线 `CodexPlansTest` |
| item | `reasoning` | 条件支持 | 条件支持 | 只接受通过筛选的公开摘要，私有正文不展示 | 离线 `CodexChatActivityTest`<br>离线 `CodexPlansTest` |
| item | `enteredReviewMode` | 完整支持 | 完整支持 | 提示进入审阅，隐藏原始审阅详情 | 离线 `CodexPlansTest` |
| item | `exitedReviewMode` | 完整支持 | 完整支持 | 提示已退出审阅，仍需独立核实最终答复 | 离线 `CodexPlansTest` |
| 操作 | 采用计划为草稿或建议修改 | 条件支持 | 条件支持 | 只有原对话空白输入框且授权、材料匹配才插入，玩家编辑后自行发送 | 离线 `StudioPlansTest` |
| 操作 | 搁置或拒绝计划 | 完整支持 | 完整支持 | 稍后保留卡片，拒绝关闭卡片。独审不生成确认卡 | 离线 `StudioPlansTest` |
| 操作 | 用计划代替工具审批 | 明确不支持 | 明确不支持 | 答题和采纳计划均不变更研究要求、不执行补丁、不授权对外发送 | 离线 `StudioPlansTest`<br>离线 `CodexPlansTest` |
| 操作 | 公开范围和本地确认 | 完整支持 | 完整支持 | 中英文卡片本机操作，远程点击拒绝，自动化截图遮罩 | 离线 `StudioPlansTest` |

## B05 原生审批、工具和进程

[工具回执](codex-tool-events.md)要分别核对开放审批、默认拒绝和离线回放。审批是针对具体操作的本机决定，审核状态、计划卡和问答不能授予权限。[主笔工作区工具](codex-tool-parity.md)继续按论文授权执行。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| request | `item/commandExecution/requestApproval` | 条件支持 | 条件支持 | 仅在启用交互审批后核对命令和目录，允许本次、拒绝或取消 | 离线 `CodexApprovalsTest`<br>离线 `StudioToolApprovalTest` |
| request | `item/fileChange/requestApproval` | 条件支持 | 条件支持 | 结合原项目的完整修改预览确认补丁，缺少必要详情时不得批准 | 离线 `CodexApprovalsTest`<br>原版 `CodexApprovalsTest` |
| request | `item/permissions/requestApproval` | 条件支持 | 条件支持 | 按请求核对文件与网络权限，仅回本轮范围内的明确授权。拒绝返回空权限 | 离线 `CodexApprovalsTest`<br>离线 `StudioToolApprovalTest` |
| request | `item/tool/call` | 条件支持 | 条件支持 | 只执行已挂载且匹配本轮、工具名与参数的调用，未配置时回失败 | 离线 `CodexToolProtocolTest`<br>原版 `CodexResearchToolsTest` |
| request | `applyPatchApproval` | 条件支持 | 条件支持 | 核对旧会话与调用号、文件变更，使用旧式审批决定值 | 离线 `CodexToolProtocolTest`<br>离线 `StudioToolApprovalTest` |
| request | `execCommandApproval` | 条件支持 | 条件支持 | 核对旧会话、调用号、参数数组与目录，缺少上下文时拒绝 | 离线 `CodexToolProtocolTest` |
| notification | `item/autoApprovalReview/started` | 完整支持 | 完整支持 | 提示开始自动复核，不触发工具执行 | 离线 `CodexToolProtocolTest` |
| notification | `item/autoApprovalReview/completed` | 完整支持 | 完整支持 | 区分批准、拒绝、超时和中止。复核通过仍需原有授权 | 离线 `CodexToolProtocolTest` |
| notification | `autoApprovalReview/strictReviewRequired` | 完整支持 | 完整支持 | 提示要求严格复核，保持原有权限 | 离线 `CodexToolProtocolTest` |
| notification | `command/exec/outputDelta` | 完整支持 | 完整支持 | 独立命令只显示输出状态，隐藏内容 | 离线 `CodexToolProtocolTest` |
| notification | `process/outputDelta` | 完整支持 | 完整支持 | 独立进程只报告输出状态和截断信息 | 离线 `CodexToolProtocolTest` |
| notification | `process/exited` | 完整支持 | 完整支持 | 区分零与非零退出码，标记不完整输出 | 离线 `CodexToolProtocolTest` |
| notification | `item/commandExecution/outputDelta` | 条件支持 | 条件支持 | 仅在对应命令获准时接收本轮执行证据，未获准的有效输出终止本轮 | 离线 `CodexApprovalsTest`<br>离线 `CodexToolProtocolTest` |
| notification | `item/commandExecution/terminalInteraction` | 条件支持 | 条件支持 | 空轮询只报告状态，实际输入须核对授权 | 离线 `CodexToolProtocolTest` |
| notification | `item/fileChange/outputDelta` | 条件支持 | 条件支持 | 核对补丁授权，拒绝后出现执行输出按冲突处理 | 离线 `CodexToolProtocolTest` |
| notification | `item/fileChange/patchUpdated` | 完整支持 | 完整支持 | 接收补丁预览，不将正文和路径写入公开活动 | 离线 `CodexToolProtocolTest` |
| notification | `fs/changed` | 完整支持 | 完整支持 | 提示文件变化，隐藏监视路径 | 离线 `CodexToolProtocolTest` |
| notification | `guardianWarning` | 完整支持 | 完整支持 | 显示安全复核告警，隐藏详情 | 离线 `CodexToolProtocolTest` |
| notification | `windows/worldWritableWarning` | 完整支持 | 完整支持 | 区分目录风险和扫描未完成，隐藏样本路径 | 离线 `CodexToolProtocolTest` |
| notification | `windowsSandbox/setupCompleted` | 完整支持 | 完整支持 | 提示 Windows 沙箱设置结果，隐藏原始错误 | 离线 `CodexToolProtocolTest` |
| item | `functionCallOutput` | 完整支持 | 完整支持 | 函数回执只作状态，不能当作答复或再执行一次 | 离线 `CodexToolProtocolTest` |
| item | `commandExecution` | 条件支持 | 条件支持 | 核对提案、拒绝与实际执行结果，未批准的成功或矛盾退出触发隔离 | 离线 `CodexApprovalsTest`<br>离线 `CodexToolProtocolTest` |
| item | `fileChange` | 条件支持 | 条件支持 | 区分预览和写入，拒绝与实际修改矛盾时终止 | 离线 `CodexToolProtocolTest`<br>原版 `CodexApprovalsTest` |
| item | `dynamicToolCall` | 条件支持 | 条件支持 | 核对获准工具及调用号。普通附件与主笔工作区分别授权 | 原版 `CodexChatMaterialsTest`<br>原版 `CodexResearchToolsTest` |
| error | `inferenceHookDenied` | 完整支持 | 完整支持 | 将钩子拒绝归为受限，隐藏服务原文 | 离线 `CodexToolProtocolTest` |
| error | `cyberPolicy` | 完整支持 | 完整支持 | 网络安全策略拒绝时停止，不重放 | 离线 `CodexToolProtocolTest` |
| error | `bioPolicy` | 完整支持 | 完整支持 | 生物安全策略拒绝时停止，不重放 | 离线 `CodexToolProtocolTest` |
| error | `misalignmentPolicyViolation` | 完整支持 | 完整支持 | 策略违规按受限处理，隐藏诊断 | 离线 `CodexToolProtocolTest` |
| error | `tooManyDenials` | 完整支持 | 完整支持 | 重复遭拒时按受限处理，不视作授权 | 离线 `CodexToolProtocolTest` |
| error | `sandboxError` | 完整支持 | 完整支持 | 区分沙箱错误与服务拒绝，隐藏本机路径 | 离线 `CodexToolProtocolTest` |
| 操作 | 实际通道与离线回放 | 完整支持 | 完整支持 | 默认关闭时按新旧格式拒绝，审计回放核对同一协议且不执行命令 | 离线 `CodexToolProtocolTest`<br>离线 `ApprovalSessionTest` |
| 操作 | 暂停、重复回执和断流 | 完整支持 | 完整支持 | 暂停或撤权停止新调用和回传。重复编号不重做，断线保留已完成证据 | 离线 `CodexToolProtocolTest`<br>离线 `CodexResearchProviderTest` |
| 操作 | 主笔工作区与独审隔离 | 明确不支持 | 条件支持 | 主笔须有本篇工具权限才可读写、应用补丁和续读同一进程。普通聊天不共享该工作区 | 原版 `CodexAppServerWorkspaceTest`<br>离线 `AuthorCommandStreamsTest` |
| 操作 | 原生工具自动执行的范围 | 条件支持 | 条件支持 | 玩家启用后，原版可直接运行其认定可信的只读命令。已授予本轮写权限的目录内，后续补丁可能直接生效 | 原版 `CodexApprovalsTest`<br>人工 核对可信命令与授权目录边界 |
| 操作 | 绕过审批和长期提权 | 明确不支持 | 明确不支持 | 不能用远程点击、已撤销的许可或问答绕过本地审批 | 离线 `StudioToolApprovalTest` |

## B06 外部 MCP 与检索证据

原版可以分别请求表单、URL 授权并报告工具状态。[接入条件](codex-mcp.md)要求匹配服务、工具、授权及当前轮，独审不绑定。MCP 回执不能替代网页检索证据。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| request | `mcpServer/elicitation/request` | 条件支持 | 条件支持 | 受信任的表单和 URL 请求允许本机玩家接受、拒绝或取消，失效后不补答 | 离线 `CodexMcpTest`<br>离线 `StudioMcpQuestionsTest` |
| notification | `item/mcpToolCall/progress` | 条件支持 | 条件支持 | 只为匹配的工具调用显示固定进度，隐藏内容 | 离线 `CodexMcpTest` |
| notification | `mcpServer/oauthLogin/completed` | 条件支持 | 条件支持 | 须与原登录编号一致，确认链接本身不能证明授权完成 | 离线 `CodexMcpTest` |
| notification | `mcpServer/startupStatus/updated` | 条件支持 | 条件支持 | 只显示已核对的服务启动状态和失败，不展示服务诊断 | 离线 `CodexMcpTest` |
| notification | `mcpServer/event/stream/notification` | 条件支持 | 条件支持 | 核对服务和订阅编号，只更新状态 | 离线 `CodexMcpTest` |
| item | `mcpToolCall` | 条件支持 | 条件支持 | 匹配获准工具和当前调用，终态同样拦截越权工具 | 离线 `CodexMcpTest` |
| item | `webSearch` | 条件支持 | 条件支持 | 需单独检索授权。区分线索与实际打开页面，研究引用核对页面操作 | 原版 `CodexWebSearchProbeTest`<br>离线 `CodexWebEvidenceTest` |
| 操作 | 空配置与失效请求 | 完整支持 | 完整支持 | 未配置时取消请求，提示不可用，普通会话继续 | 离线 `CodexMcpTest`<br>原版 `CodexSearchConfigTest` |
| 操作 | 扁平表单及别名 | 条件支持 | 条件支持 | 按字段验证文本、数字、整数、布尔、单选、多选、必填与范围。只有接受才回传填写内容 | 离线 `CodexMcpTest`<br>离线 `StudioMcpQuestionsTest` |
| 操作 | 链接确认和过期保护 | 条件支持 | 条件支持 | 核对 HTTPS 来源与本轮授权，未授权来源拒绝，状态和截图不泄露参数 | 离线 `CodexMcpTest`<br>离线 `StudioMcpQuestionsTest` |
| 操作 | 以普通表单批准特权操作 | 明确不支持 | 明确不支持 | 特权表单及设备验证不借用普通表单授权 | 离线 `CodexMcpTest` |
| 操作 | 重试、来源和引用核验 | 完整支持 | 完整支持 | 重试后仅保留已结算、可核对的页面。MCP 返回的网址不能补作引文 | 原版 `CodexSettledSearchProbeTest`<br>离线 `CodexMcpTest` |
| 操作 | 配置、发现、停用和移除服务 | 条件支持 | 条件支持 | 按账号配置 HTTPS、本机回环 HTTP 或标准输入输出服务。逐个启用和授权工具，修改目标后重置许可 | 离线 `StudioMcpSettingsTest`<br>离线 `CodexMcpServicesTest` |
| 操作 | OAuth 登录与撤销 | 条件支持 | 条件支持 | 打开授权链接并核对返回状态。清除本机登录会停用服务并撤销本地工具授权。提供方保留的许可需另行处理 | 离线 `StudioMcpSettingsTest`<br>原版 `CodexMcpServicesTest` |
| 操作 | 手动调用工具与结果查看 | 条件支持 | 条件支持 | 仅选中的服务、工具和参数可在本机确认后调用，独审隔离 | 原版 `CodexMcpServicesTest`<br>离线 `StudioMcpSettingsTest` |
| 操作 | 会话自动调用已授权工具 | 条件支持 | 条件支持 | 选定的工具可持续调用，可能访问资料或产生外部影响。更换配置后使旧授权失效 | 原版 `CodexMcpServicesTest` |

## B07 会话、项目、历史和队列

[原生会话](codex-thread-history.md)按进程、账号、书库、论文、线程及轮次核对。通知行记录收到事件时的处理。主动调用、重开和编辑能力另列为操作。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| notification | `thread/started` | 完整支持 | 完整支持 | 按启动回执确认线程，拒绝错误的工作目录、项目及临时线程 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/readState/changed` | 完整支持 | 完整支持 | 按修订号合并已读与未读状态，隐藏游标 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/archived` | 完整支持 | 完整支持 | 归档使旧授权失效，保留本地历史 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/deleted` | 完整支持 | 完整支持 | 删除通知使原连接失效，避免接收晚到的回答 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/unarchived` | 完整支持 | 完整支持 | 提示取消归档，原先失效的会话不会自动恢复授权 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/closed` | 完整支持 | 完整支持 | 关闭后停止沿用会话和待答授权 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/reverted` | 完整支持 | 完整支持 | 回退立即撤销旧会话授权，保留原文 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/name/updated` | 完整支持 | 完整支持 | 区分更名和清空，隐藏原生标题 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/section/changed` | 完整支持 | 完整支持 | 显示变更或移出分组，隐藏分组编号 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/attachment/updated` | 完整支持 | 完整支持 | 核对附件标识和增删事件，保留独立的附件授权 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/goal/updated` | 完整支持 | 完整支持 | 核对目标所属线程和轮次，仅显示阶段，研究要求不变 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/prediction/updated` | 完整支持 | 完整支持 | 核对预测来源轮次，提示完成、不可用或失败，隐藏建议原文 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/goal/cleared` | 完整支持 | 完整支持 | 提示原生目标已清除，不删除论文要求 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/queue/changed` | 完整支持 | 完整支持 | 重新核对原生队列，旧回执或已自动取空的队列不能证明消息未发 | 离线 `CodexThreadHistoryTest`<br>原版 `CodexThreadHistoryTest` |
| notification | `project/changed` | 完整支持 | 完整支持 | 只处理当前项目的创建、更新或删除通知 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/project/updated` | 完整支持 | 完整支持 | 对照已批准项目。移入其他项目使本次授权失效 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/environment/connected` | 完整支持 | 完整支持 | 显示环境已连接，保持原进程权限 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/environment/disconnected` | 完整支持 | 完整支持 | 显示环境已断开，不显示环境编号 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/settings/updated` | 完整支持 | 完整支持 | 核对设置、模型和目录，越出原授权时中止复用 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/search/partial` | 条件支持 | 条件支持 | 仅匹配本连接的搜索请求号、线程和项目，隐藏片段 | 离线 `CodexThreadHistoryTest` |
| notification | `thread/compacted` | 完整支持 | 完整支持 | 旧压缩事件与新版项目和终态合并，保留聊天原文 | 离线 `CodexThreadHistoryTest` |
| notification | `fuzzyFileSearch/sessionUpdated` | 条件支持 | 条件支持 | 须有匹配的文件搜索会话、工作目录和查询，隐藏结果细节 | 离线 `CodexThreadHistoryTest` |
| notification | `fuzzyFileSearch/sessionCompleted` | 条件支持 | 条件支持 | 仅结束匹配的搜索会话 | 离线 `CodexThreadHistoryTest` |
| item | `contextCompaction` | 完整支持 | 完整支持 | 压缩按本轮项目去重，估算值不能代替答复用量 | 离线 `CodexAppServerTest`<br>原版 `CodexRoundProbeTest` |
| error | `threadRollbackFailed` | 完整支持 | 完整支持 | 保留独立的回退失败分类，不能据此确认旧答复 | 离线 `CodexThreadHistoryTest` |
| 操作 | 排队、撤回与原生队列去重 | 完整支持 | 完整支持 | 本地队列可撤回。查不到可靠的原生空队列回执时先还原为草稿，不按文本猜测是否重复 | 原版 `StudioChatTransportTest`<br>离线 `CodexThreadHistoryTest` |
| 操作 | 换号、重开与错投防护 | 完整支持 | 完整支持 | 重开或切换书库、账号、论文后，先核对历史分享、附件及会话归属 | 离线 `StudioChatRestartTest`<br>回环 `StudioChatSwitchBoundaryTest`<br>离线 `StudioQuestionRoutingTest` |
| 操作 | 旧档兼容、论文会话索引 | 完整支持 | 完整支持 | 旧问答和恢复草稿沿用原保存规则。回退时使用升级前副本，新增资料另留 | 离线 `StudioChatArchiveTest`<br>离线 `ProjectCodexTest` |
| 操作 | 主动标记原生已读 | 未实现 | 未实现 | 当前识别原生已读状态，尚无写回原生已读游标的入口 | 人工 查看线程操作和变更回执 |
| 操作 | 主动切换项目或环境 | 未实现 | 未实现 | 当前能核对服务器变更，尚无切换原生项目或重配环境的入口 | 人工 检查项目与环境操作 |
| 操作 | 编辑原生目标 | 未实现 | 未实现 | 游戏研究要求独立处理，尚无编辑原生目标的入口 | 人工 检查目标操作与原生回执 |
| 操作 | 主动执行原生线程或模糊文件搜索 | 未实现 | 未实现 | 本地聊天检索独立于原生搜索，尚无原生搜索入口 | 人工 检查是否实际发起搜索请求 |
| 操作 | 本机聊天回滚 | 完整支持 | 明确不支持 | 创建保留前文的新对话，所选问题填入草稿，原文保留。研究桌另用主笔会话 | 离线 `StudioThreadPanelTest` |
| 操作 | 重启后恢复原生线程 | 条件支持 | 条件支持 | 核对原生线程、确认过的轮次和当前授权。聊天需可恢复的本机历史，主笔需本篇检查点及新的工作区授权 | 原版 `CodexConversationTest`<br>原版 `CoordinatorCheckpointTest`<br>离线 `StudioThreadBackendTest` |
| 操作 | 列出原生轮次和回退 | 条件支持 | 条件支持 | 在匹配的隔离副本上回退至指定轮或起点。保留原文、稿件和账本 | 原版 `CodexConversationTest` |
| 操作 | 原生队列编辑和取回 | 条件支持 | 条件支持 | 在未加载的副本查看、新增、修改、排序、删除排队项。聊天先保存草稿再移除原项。主笔只复制到当前草稿，需另行移除原项。两者均须自行发送 | 原版 `CodexConversationTest`<br>离线 `StudioThreadPanelTest` |
| 操作 | 原生队列自动派发 | 明确不支持 | 明确不支持 | 原版可继续派发剩余队列，游戏不自动执行原生排队项 | 原版 `CodexConversationTest` |

## B08 协作、扩展和媒体

[原版扩展状态](codex-extensions.md)与实际启用分开核对。状态只归属当前线程与轮次，不能成为答复、检索证据或授权。独审不向主笔转发材料。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| notification | `skills/changed` | 完整支持 | 完整支持 | 显示技能变化通知，不凭通知安装技能 | 离线 `CodexExtensionsTest` |
| notification | `hook/started` | 完整支持 | 完整支持 | 报告钩子启动，隐藏内容 | 离线 `CodexHookAndImportTest` |
| notification | `hook/completed` | 完整支持 | 完整支持 | 报告结束、失败或拦截，隐藏输出 | 离线 `CodexHookAndImportTest` |
| notification | `app/list/updated` | 完整支持 | 完整支持 | 提示应用或插件目录变更，隔离其他账号 | 离线 `CodexExtensionsTest` |
| notification | `externalAgentConfig/import/progress` | 完整支持 | 完整支持 | 提示外部配置导入进度，不自动应用配置 | 离线 `CodexHookAndImportTest` |
| notification | `externalAgentConfig/import/completed` | 完整支持 | 完整支持 | 区分导入完成与失败，隐藏本机信息 | 离线 `CodexHookAndImportTest` |
| item | `hookPrompt` | 条件支持 | 条件支持 | 仅显示提示状态，不执行传入提示正文 | 离线 `CodexHookAndImportTest` |
| item | `collabAgentToolCall` | 条件支持 | 条件支持 | 区分等待、列表、失败与派遣，未授权调用和错误来源不能通过 | 离线 `CodexExtensionsTest` |
| item | `subAgentActivity` | 条件支持 | 条件支持 | 只接收匹配的代理活动，子代理问题不能混入其他会话 | 离线 `CodexExtensionsTest` |
| item | `imageView` | 条件支持 | 条件支持 | 核对查看状态，未授权路径不能直接打开 | 离线 `CodexExtensionsTest` |
| item | `sleep` | 完整支持 | 完整支持 | 每项有效等待只延长一次断流检测。完成、重试或中断时清除宽限 | 离线 `CodexExtensionsTest` |
| item | `imageGeneration` | 条件支持 | 条件支持 | 区分生成状态与实际图片写入，未授权写入触发隔离 | 离线 `CodexExtensionsTest` |
| 操作 | 终态快照与重复状态 | 完整支持 | 完整支持 | 按编号和状态去重，只有状态时本轮仍缺最终答复 | 离线 `CodexExtensionsTest`<br>离线 `CodexPhaseTest` |
| 操作 | 跨域转发问题、答案和材料 | 明确不支持 | 明确不支持 | 跨账号、跨论文和独审的代理活动不能交给当前主笔或玩家 | 离线 `CodexExtensionsTest` |
| 操作 | 安装或执行自定义钩子 | 未实现 | 未实现 | 有钩子状态提示，游戏没有供玩家安装或运行原生钩子的入口 | 人工 检查能力管理和原生配置 |
| 操作 | 主动导入外部代理配置 | 未实现 | 未实现 | 收到进度或完成通知不会自动导入个人代理配置 | 人工 检查导入入口和配置变化 |
| 操作 | 技能目录和本轮使用 | 条件支持 | 条件支持 | 用本地目录发现、启用和选择技能。选择须匹配本会话的账号及范围 | 原版 `StudioExtensionsTest`<br>离线 `CodexSessionCapabilitiesTest` |
| 操作 | 插件安装与管理 | 条件支持 | 条件支持 | 从已核对的市场获取插件清单，按已确认的条目安装、启停或卸载 | 原版 `CodexAddonProbeTest`<br>离线 `CodexAddonsTest` |
| 操作 | 应用连接与工具选择 | 条件支持 | 条件支持 | 按目录核对目标应用及可用状态，连接需受支持的登录。选择后才可将匹配工具交给本轮 | 离线 `CodexAddonsTest` |
| 操作 | 允许主会话协作 | 条件支持 | 条件支持 | 单独授权后原生子代理可能接收本轮上下文及已批准材料，不自动继承研究工具 | 原版 `CodexAgentsNativeTest`<br>离线 `StudioExtensionsTest` |
| 操作 | 派遣独立代理 | 条件支持 | 条件支持 | 每个独立任务有自己的线程、目录及回执，不自动共享主会话、论文或工具 | 原版 `CodexAgentsNativeTest`<br>离线 `CodexAgentsTest` |
| 操作 | 代理断线重连 | 条件支持 | 条件支持 | 本次扩展会话内恢复同一代理线程，不重发原任务或偷换线程 | 原版 `CodexAgentsNativeTest` |
| 操作 | 专用图片页看图 | 条件支持 | 明确不支持 | 只使用本机选定的图片快照。沙箱可能限制文件方式读取，原生请求可携带内联像素。论文主笔不共用此页 | 原版 `CodexMediaProbeTest`<br>离线 `StudioMediaTest` |
| 操作 | 专用图片页生成与编辑 | 条件支持 | 明确不支持 | 另行确认原生设备登录和发送范围，取决于模型、服务及工作区权限。回环只核对配置与模拟结果 | 原版 `CodexMediaProbeTest`<br>离线 `CodexMediaTest` |
| 操作 | 核对与导出图片 | 条件支持 | 明确不支持 | 只接收当前线程和轮次的有效图片，另存新文件，防止覆盖既有原件 | 离线 `CodexMediaTest` |
| 操作 | 子代理控制和撤权 | 条件支持 | 条件支持 | 按原任务编号续问、等待、打断。撤权或切号后关闭连接 | 离线 `CodexAgentsTest` |

## B09 实时会话和远程控制

[实时协议](codex-realtime.md)在专用会话工作。普通列表示独立通话，研究列表示直接挂到论文线程。普通研究授权不自动包含录音、播放、推理或后台轮次。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| notification | `remoteControl/status/changed` | 完整支持 | 完整支持 | 本机探测显示原生进程远程控制状态，未知状态不显示为已开启 | 离线 `CodexRealtimeTest`<br>原版 `StudioRealtimeTest` |
| notification | `thread/realtime/started` | 条件支持 | 明确不支持 | 显式授权后等待启动通知再发送。空应答只说明请求已提交 | 离线 `CodexRealtimeTest`<br>原版 `CodexRealtimeProbeTest` |
| notification | `thread/realtime/itemAdded` | 条件支持 | 明确不支持 | 按会话接收实时项目，只保留类别 | 离线 `CodexRealtimeTest` |
| notification | `thread/realtime/item/started` | 条件支持 | 明确不支持 | 按实时项目编号建立时间线，隔离其他通话 | 离线 `CodexRealtimeTest` |
| notification | `thread/realtime/item/transcript/delta` | 条件支持 | 明确不支持 | 增量只更新相应项目的临时字幕 | 离线 `CodexRealtimeTest` |
| notification | `thread/realtime/item/completed` | 条件支持 | 明确不支持 | 完成字幕替换对应项目的预览 | 离线 `CodexRealtimeTest` |
| notification | `thread/realtime/transcript/delta` | 条件支持 | 明确不支持 | 单独接收扁平字幕，避免与项目字幕串线 | 离线 `CodexRealtimeTest`<br>原版 `CodexRealtimeProbeTest` |
| notification | `thread/realtime/transcript/done` | 条件支持 | 明确不支持 | 完整字幕替换临时文本，不写入论文 | 离线 `CodexRealtimeTest` |
| notification | `thread/realtime/outputAudio/delta` | 条件支持 | 明确不支持 | 仅在获准音频模式校验并交付合成 PCM，格式异常立即停止 | 离线 `CodexRealtimeTest`<br>原版 `CodexRealtimeProbeTest` |
| notification | `thread/realtime/sdp` | 条件支持 | 明确不支持 | 仅限 v1 或 v3 音频的 WebRTC 宿主，须另备媒体终端 | 离线 `CodexRealtimeTest` |
| notification | `thread/realtime/error` | 条件支持 | 明确不支持 | 报告启动失败、格式错误或会话失败，断开不自行重拨 | 离线 `CodexRealtimeTest` |
| notification | `thread/realtime/closed` | 条件支持 | 明确不支持 | 接到关闭事件后释放独立进程，不重放缓存音频 | 离线 `CodexRealtimeTest`<br>原版 `CodexRealtimeProbeTest` |
| 操作 | 检查 Codex | 完整支持 | 完整支持 | 设置中读取本机音色和远控状态。未支持的接口明确提示，不开麦克风 | 原版 `StudioRealtimeTest`<br>原版 `CodexRealtimeTest` |
| 操作 | 实时音频收发 | 条件支持 | 明确不支持 | 独立线程、独立授权，WebSocket v2 回环核对上下行 PCM 和字幕 | 原版 `CodexRealtimeProbeTest` |
| 操作 | 设备切换和撤权 | 条件支持 | 明确不支持 | 切换设备使旧输入失效。撤销授权后清缓存并停止会话 | 离线 `CodexRealtimeTest` |
| 操作 | 发起原生远程控制 | 明确不支持 | 明确不支持 | 仅探测状态，游戏不替玩家发起配对或启用控制 | 离线 `CodexRealtimeTest` |
| 操作 | 内置 WebRTC 终端 | 未实现 | 未实现 | 接口可接收 SDP，游戏未内置跨网 WebRTC 对端 | 人工 以独立宿主检查协商与媒体通道 |
| 操作 | 桌面通话授权 | 条件支持 | 明确不支持 | 使用专用 API 密钥，在本机确认费用、设备和后台处理。通话不使用游戏订阅 | 离线 `StudioRealtimePageTest`<br>离线 `RealtimeAccountTest` |
| 操作 | 实时录音与播放 | 条件支持 | 明确不支持 | 设备可用时可暂停、更换输入输出、恢复及手动重连。拔出设备不自动转用其他设备 | 离线 `StudioRealtimeAudioTest`<br>离线 `StudioRealtimePageTest` |
| 操作 | 自动化开麦 | 明确不支持 | 明确不支持 | 默认不开麦，远程接入和无窗口模式不能使用设备 | 离线 `StudioRealtimePageTest`<br>离线 `StudioRealtimeAudioTest` |

## B10 Responses 直连及双路复验

原版通过 App Server 传输事件，[直连](codex-direct.md)独立解析 Responses 流。以下核对直连的实际行为，[历史对照](codex-differences.md)保留原始差异。直连需要服务支持所选路由、参数和工具。

| 类型 | 输入或操作 | 普通 | 研究 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|---|
| 操作 | 推理通道选择 | 完整支持 | 完整支持 | 设置中分别切换聊天、抽卡、新论文及方案测试。默认 Codex，保存后重开核对，拒绝远程代选 | 离线 `StudioExecutionPageTest`<br>离线 `StudioExecutionTest` |
| 操作 | 旧稿、旧偏好和每篇论文绑定 | 完整支持 | 完整支持 | 沿用已有 debug-modes.tsv，忽略废弃的 modes.tsv。原稿固定通道，不随新设置迁移 | 离线 `StudioExecutionTest`<br>离线 `StudioLegacyPaperDeskTest` |
| 操作 | 方案连接测试 | 条件支持 | 条件支持 | 仅本次选择的通道可执行已授权方案测试，核对完整答复。失败不自动切换通道 | 回环 `StudioCodexPlanCheckTest`<br>回环 `DirectPlanProbeTest`<br>原版 `StudioCodexPlanProbeTest` |
| 操作 | 建议、手动讨论与自动研究 | 条件支持 | 条件支持 | 主笔具备本篇授权和后续请求额度时可提问、调用研究工具和继续。独审不能提问 | 回环 `ResponsesResearchProviderTest` |
| 操作 | 投稿对话与预印本对话 | 条件支持 | 条件支持 | 按稿件通道及原预览确认，未绑定稿件时看新论文偏好。不自动提交或发布 | 回环 `StudioDirectPublicationTest` |
| 操作 | function_call | 条件支持 | 条件支持 | 只接受本轮已注册函数，核对完整终帧、调用编号和参数，不能用残片执行工具 | 回环 `ResponsesClientTest`<br>回环 `ResponseQuestionsTest` |
| 操作 | message | 完整支持 | 完整支持 | 只收完整有效的最终消息，预览、评论和异步内容不能交稿 | 回环 `ResponsesClientTest` |
| 操作 | web_search_call | 条件支持 | 条件支持 | 检索授权、动作、来源、最终引文分开核对，重连保留已结算的证据 | 回环 `ResponsesChatSearchTest`<br>回环 `SameTurnRecoveryTest` |
| 操作 | reasoning | 条件支持 | 条件支持 | 按协议保留续接需要的项目，不公开私有推理 | 回环 `ResponsesClientTest` |
| 操作 | refusal | 完整支持 | 完整支持 | 拒答停止本轮，后续文本或工具提案不能掩盖拒答 | 回环 `ResponsesClientTest`<br>回环 `ResponseQuestionsTest` |
| 操作 | SSE 流错误与截断 | 完整支持 | 完整支持 | 流失败、断帧、缺终态和编号冲突分别处理，不能把已完成的片段当最终答复 | 回环 `ResponseReceiptTest`<br>回环 `SameTurnRecoveryTest` |
| 操作 | 未知输出类型 | 明确不支持 | 明确不支持 | 未知输出明确失败，不能静默丢弃、执行或降级重发 | 回环 `ResponseQuestionsTest` |
| 操作 | 订阅路由与参数降级 | 条件支持 | 条件支持 | 订阅不支持路由、能力或参数时报告具体问题，不静默降级或重复付费请求 | 回环 `ResponseQuestionsTest` |
| 操作 | HTTP 状态与拒绝回执 | 完整支持 | 完整支持 | 按 HTTP 响应识别状态。服务正文不完整时不能伪造拒绝类型 | 回环 `ResponseHttpRejectionTest`<br>回环 `ResponsePartialErrorTest` |
| 操作 | 用量、请求与账本 | 完整支持 | 完整支持 | 只采用可核对的用量。累计矛盾或缺失时保留未知，研究逐请求结算 | 回环 `ResponsesClientTest`<br>回环 `StudioDirectTraceTest` |
| 操作 | 直连等答题 | 条件支持 | 条件支持 | 旧别名和获准命名空间按题号确认，支持多题、自由回答、跳过、取消和撤权 | 回环 `ResponseQuestionsTest`<br>回环 `StudioDirectQuestionsTest` |
| 操作 | 直连异步题 | 条件支持 | 条件支持 | 异步回答仅随本轮已有的授权续接发送。结束后需核对原会话草稿 | 回环 `ResponseQuestionsTest`<br>回环 `ResponsesResearchProviderTest` |
| 操作 | 直连进展通知 | 完整支持 | 完整支持 | 通知只有回执，无需作答，不能作为最终结果 | 回环 `ResponseQuestionParityTest` |
| 操作 | 直连原生同轮插话 | 明确不支持 | 明确不支持 | 直连没有 turn/steer。聊天、投稿和预印本中的追加文字排队，未送达时保留草稿 | 回环 `StudioChatTransportTest`<br>回环 `StudioDirectPublicationTest` |
| 操作 | 直连同轮断线恢复 | 条件支持 | 条件支持 | 接续前复核账号、授权和用量，复用已完成的工具结果，不重复写稿或抽卡 | 回环 `DirectRepairReconnectTest`<br>回环 `ResponsesResearchProviderTest`<br>离线 `AdvisorDrawReconnectTest` |
| 操作 | 同题协议对照 | 完整支持 | 完整支持 | 同一有限树问题依次收等答、异步题、进度与最终答复，核对工具回执和请求数 | 原版 `ResponseQuestionParityTest`<br>回环 `ResponseQuestionParityTest` |
| 操作 | 真实服务例题 | 条件支持 | 条件支持 | 需测试账号及用量许可。2027-01-03 桌面授权后无窗口同题核对，直连与原版的完整终答均为 12，结果为 BOTH_PASSED。未验证游戏内点击全流程 | 回环 `DirectPlanProbeTest`<br>人工 按实测说明记录版本、方式和结果代码 |
| 操作 | 同题线上效果与费用对照 | 条件支持 | 条件支持 | 须有可用的独立授权、费用许可和可比开题材料。尚未核实两路整篇研究效果和实际费用 | 人工 本机核对双路论文、用量与费用，只记录脱敏结论 |
