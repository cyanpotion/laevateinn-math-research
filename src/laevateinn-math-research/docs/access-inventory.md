# 游戏接入现状清单　Codex、直连 API 与凭据

[游戏目录](../README.md) · [账号操作](client.md) · [自动研究](automatic-research.md) · [提供商扩展计划](research-providers.md)

按 2026-12-27 桌面客户端源码 `cc6f0f241` 核对。范围包括玩家入口、后台请求和安装工具。表中记录程序会走哪条路径，真实服务验收另计。

**模型服务目前只有 OpenAI 一家，游戏有两种调用方式，共用每个账号在游戏里取得的 ChatGPT 授权。** 和博士聊天、联网抽卡、手动「问博士」由游戏直接发 HTTP 请求。「Codex 讨论」会启动原版 Codex。自动研究按每次请求是否需要检索选路，一篇论文可以同时用到两种方式。游戏没有要求玩家填写 OpenAI 开发者 API Key 的入口。

| 从哪一层看 | 游戏直连 Responses | 游戏调用原版 Codex 0.180.0 |
| --- | --- | --- |
| 谁发模型请求 | 游戏的 Java HTTP 客户端 | 游戏启动的本机 `codex app-server` 子进程，游戏通过标准输入输出与它通信 |
| 请求去向 | `POST https://api.openai.com/v1/responses`，流式接收，`store=false` | 子进程的服务地址固定为 `https://api.openai.com/v1`，`wire_api='responses'`。这里的 Responses 指它使用的协议 |
| 谁登录、给谁令牌 | 游戏按本次绑定的账号取得访问令牌，放在 `Authorization: Bearer` 请求头 | 游戏核对同一账号后把访问令牌放入子进程环境变量 `ACCESS_TOKEN`。子进程不接收刷新令牌 |
| 可用能力 | 按业务决定是否强制 `web_search`。需要检索时使用服务端的工具 | 本游戏将其配置成只读讨论，关闭网页搜索、Shell、文件写入、MCP 等工具。可向在途的主会话插话 |
| 会话边界 | 游戏自己管理历史和选定的材料，每次提交本轮输入 | 每次请求新开进程、会话线程和工作目录。同一轮内的插话使用当前线程。没有复用个人 Codex 登录或跨号恢复线程 |

**怎么看调用记录**　要定位一次调用，可核对它是否有原版子进程与 `thread/start`、`turn/start` 等交互。看见 `/v1/responses`、模型名称、设置页的 Codex 版本或用量里的「Codex 窗口」，都不能单独判断是哪条路径。网络代理只改变连接方式。

## 按界面查功能

| 认证操作 | 发往哪里 | 发起者 |
| --- | --- | --- |
| 「Continue with ChatGPT」「授权方案」 | `https://auth.openai.com/api/accounts/authorize` → 本机回调，游戏随后调用 `/api/accounts/oauth/token` 并核验身份 | 玩家可选打开默认浏览器或复制登录链接给同机其他浏览器。游戏负责交换授权码和校验身份 |
| 续期、退出登录 | 同一授权服务的 `/api/accounts/oauth/token` 和 `/api/accounts/oauth/revoke` | 游戏使用相应账号的刷新令牌。两条推理路径都不单独发起浏览器登录 |

| 操作 | 实际执行 | 模型、内容与用量 |
| --- | --- | --- |
| 和博士聊聊、新对话、追问 | **直连**，无搜索 | 本对话选定的模型与推理强度，未指定时继承账号默认。发送本轮文字和选用的前文，不自动附上当前论文。换登录后要携带旧对话需另行确认 |
| 思维池单抽、连抽、补抽、续抽 | **直连**，必须搜索 | 第 0 步模型。按确认范围发送方向、缺额、领域配比、排除题目和规范等。一次确认可能包含多轮有上限的补缺，每次检索是单独请求 |
| 灵感实录、回看实录、重播揭牌、手动指定方向 | **本机** | 实录读取同一次抽卡的公开输出。重播读取审核结果。手动录题不会自动发起检索 |
| 论文研究桌「问博士」 | **直连** | 账号默认。手动第 1 步强制检索，第 2 至 7 步不检索。发送已核准的题目、问题、稿件或所选摘录及本步规范，属于单次讨论 |
| 论文研究桌「Codex 讨论」 | **Codex**，无搜索 | 账号默认。只读讨论已确认材料，可尝试即时插话。没有可用的固定版程序时，不能用这条路径 |
| 「交接讨论」 | **新 Codex 会话** | 显示原问题、获准材料、插话和已收到的未完成片段。玩家确认后才由接手账号重发，可能再次计量 |
| 单篇自动研究、研究队列、交接研究 | **按下表逐请求选择** | 本篇分步设置优先，其次为分步默认和账号默认。每个独立复核与协调请求分别记账 |
| 「测试方案连接」 | 默认**直连**，已安装 Codex 时可选 **Codex** | 确认才发送一次固定的三行四列例题，不附论文、不搜索。两种测试均可能消耗方案用量，只验证所选路径 |
| 「检查 Codex」 | **本机** | 用占位值核对固定版本、握手、目录和配置。不会用玩家令牌发例题，不能证明订阅可推理 |
| 添加别名、排序、启停、修改模型偏好 | **本机设置** | 不发推理。登录与方案授权另走浏览器。可用账号变化会触发后台目录刷新 |
| 「刷新模型」及后台轮询 | **直连** `GET /v1/models` | 带该账号的访问令牌，不带稿件，不发起推理。首选和可用后备账号都排队，最多同时查两个，每次完成后约 4 分钟再查 |
| 「用量详情」和「用量记录」 | **本机** | 前者读各账号的窗口样本，后者读自动研究预算记录。打开详情不会主动向服务查询账单 |
| 「管理用量」 | **系统浏览器** | 打开 [ChatGPT 用量设置](https://chatgpt.com/settings/usage)，使用浏览器自己的登录。多浏览器时须核对实际账号与工作区 |
| 「网络代理」测试连接 | **公开 HTTP 请求** | 读登录服务的公开配置与公钥，不提交账号令牌或论文，不测试模型 |

## 第 0 至 7 步逐项核对

下表的第 1 至 7 步专指**自动研究**。手动「问博士」的检索规则不同。第 0 步是思维池自己的入口。

授权预览时，[StudioProviders](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioProviders.java) 先看游戏目录中是否装有固定版 Codex。若已安装，则先登记 Codex，再登记直连。若未安装，只登记直连。[ResearchRoutes](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ResearchRoutes.java) 按顺序取第一条具备所需能力的路径。**凡是必须检索的请求都走直连。** 下表的「优先 Codex」指无需检索，预览时未安装才由直连完成。程序摘要校验、启动、执行或联网失败都不会自动改道再发一遍。

| 步骤 | 谁发模型请求 | 哪些工作留在本机 |
| --- | --- | --- |
| 0 选题 | 取候选和补缺均由游戏直连检索 | Python 评分、核对前作与重复、冻结、入池、缺额统计。收到文字不等于收录 |
| 1 开题 | 协调请求直连检索，含前作对照、初稿和书目。选衍生题后重新走开题 | 撞题时暂停供玩家选择。保存对照、编译、回读稿件和核对引文编号 |
| 2 选刊 | 协调请求直连检索期刊与路线 | 检查政策、费用、名额与首投选择，存档依据 |
| 3 优化 | 每轮协调请求均直连检索 | 比较改稿、同刊估计、编译与版本证据，判断是否收束 |
| 4 形式化 | 协调请求优先 Codex，提出结论清单及可选的 Lean 候选 | 玩家核定后，本机运行 Lean 和 Comparator，检查回执。模型回答本身不构成证明通过 |
| 5 审稿 | **先直连检索做独立评审，再优先用 Codex 协调修稿** | Python 复算评分，核对冻结稿、连续轮次、改稿、构建与证明 |
| 6 引用初核 | 协调请求直连检索 | 核对本版书目、正文、PDF 和来源，封存初核表 |
| 6 引用盲核、裁决及必要补审 | 先独立直连检索，再由协调者直连检索。即使补做第 5 步审稿，仍按第 6 步路由 | 对照、复查、重编。改版后按需要补审、重做初核和盲核 |
| 7 经验与上架 | 协调请求优先 Codex | 查验版本、原文依据、去标识、经验索引及检查表，满足条件后上架 |

自动研究的插话先保存在本篇记录。仅正在运行的 Codex 协调会话尝试 `turn/steer`。独立复核和直连请求都不会中途收到插话，下轮重新读取。检索请求须有完成证据，自动研究还要收到工具来源或引用元数据。仅在回复中写一个网址不能替代它。

## 登录凭据由谁管理

游戏自己完成登录和续期。Codex 在本次模型请求中使用游戏交付的短期凭据，玩家不需要再执行 `codex login`。下表用 `<profile>` 表示游戏本机档案目录。默认是 `<user.home>/.laevateinn`，启动器可以通过 `--profile` 另行指定。它和玩家的 Git 论文集合分开管理。下表的相对路径均从档案目录算起。

| 对象 | 用来做什么 | 在哪里，何时失效 |
| --- | --- | --- |
| 本机账号与注册 | 区分账号 UUID、别名、顺序、启停、暂停和绑定的登录主体 | `accounts/roster.json` 与 `accounts/<UUID>/chatgpt-registration.json`。后者含主机、客户端标识和主体摘要。复制这些 JSON 不足以恢复授权 |
| 登录链接与授权码 | 浏览器选择账号，回调本机随机端口，游戏用授权码和 PKCE 校验值换令牌 | `auth.openai.com` 授权，`127.0.0.1` 接收回调。登录等待最多 10 分钟。仅在本机使用。登录链接和含授权码的回调网址均不应转发 |
| 身份令牌 `id_token` | 登录时验证签发方、签名、受众、时效及 nonce，确认主体 | 校验后不作为模型凭据，也不写入续期档案。重登会核对原注册绑定 |
| 访问令牌 `access_token` | 调模型目录和 Responses，也交给本轮 Codex。方案权限检查实际授予的 `chatgpt.tokens.use.direct` | 游戏会话内存，以及当前 Codex 子进程环境。取用时若距到期不足 60 秒会尝试续期。不会给已运行的进程动态替换令牌 |
| 刷新令牌 `refresh_token` | 游戏向授权服务续期，接收轮换后的新令牌。退出登录时尝试撤销 | 仅普通桌面开启记住登录。Windows 用当前系统用户的 DPAPI 保护 `accounts/<UUID>/session/renewal.bin`。Linux 用 Secret Service 存凭据，文件只保存关联摘要。无安全存储或无刷新令牌时仅本次有效，不降级存明文 |
| 任务授权与核对记录 | 记录哪一项登录可接收选题或论文材料，区分每篇、每次请求 | `send-accounts.json` 记关联。`discussions/`、`research-runs/` 下按论文、账号和请求分目录。保留本机材料与核对记录，关闭进程不会清空这些目录。这些记录不能换取访问令牌 |

- **重开与退出**　已记住的注册由 `.renewal.lock` 互斥使用。重开先恢复本地续期信息，后台读取目录时就可能联网续期。关窗收进托盘仍可运行，退出游戏释放占用并保留已记住的登录。在账号行「退出登录」才会尝试远程撤销并清理该项本机续期记录。清理或撤销失败时不能据此断言两端都已失效。
- **续期失败**　确认授权失效时清除失效会话，要求重新登录。普通断网不等于授权失效。主体或授权范围发生变化时不能沿用原研究委托。重启恢复账号后，仍要核对旧研究并重新授权。
- **进程边界**　游戏从 `runtime/codex/0.180.0/bin/` 取固定版，核对 SHA-256。清理继承环境后，给每次 Codex 请求分配独立的 `CODEX_HOME`、工作目录与临时目录。固定服务配置用 `env_key='ACCESS_TOKEN'` 和 `requires_openai_auth=false` 读取游戏交付的凭据。令牌不放命令行，不借用玩家的 `~/.codex/auth.json` 或 `OPENAI_API_KEY`。子进程环境里确实有可用的明文访问令牌，排错不要上传环境转储。`--version` 探测会移除令牌。

## 账号顺序、额度与交接

1. **选账号**　新任务按列表从上往下找首个已启用、已登录、已获方案授权且未暂停的账号。空闲时跟随优先级。重排只影响后续选择，禁用保留登录。已绑定的论文或选题改用另一账号须另行核准。后备账号的目录可独立刷新。
2. **识别到限**　明确的方案或应用限额错误会暂停对应账号。缺读数、窗口显示 0% 或单独一个 HTTP 429 都不足以推断账号已耗尽。恢复账号不会重放已发出的请求。
3. **交接**　先核对可能已送达的请求。自动研究用[交接研究](automatic-research.md#账号用量暂停后怎样继续同一篇论文)，从本机论文版本、证据和进度重新授权未完部分。手动只读讨论用[交接讨论](client.md#交接论文的只读讨论)，核对可转交的内容，另开 Codex 会话。旧账号的令牌、私有线程和隐藏推理都不交给新账号。普通聊天可保留历史，换号发送前文需再确认。抽卡不会在同一授权内自动换号。

| 容易混在一起的数值 | 现状 |
| --- | --- |
| 接入 token | 用于身份或授权的凭据，不能按剩余字数理解。令牌到期和方案用量耗尽是两件事 |
| 输入、输出 token | 服务回报的模型用量。`StudioBudget` 按自动研究的实际请求记录，缺值为未知。手动聊天、抽卡和连接测试仍可能耗用方案，不能用研究预算表推算全账号总消耗 |
| Codex 窗口 | 取自模型目录或直连响应的 `x-codex-primary-*`、`x-codex-secondary-*` 等头，或 Codex 的 `account/rateLimits/updated` 通知。样本有效期最多 5 分钟，窗口重置时提前失效 |
| ChatGPT 方案或本应用的余额 | 没有可靠的全量余额读数。即使模型目录成功，也可能没有可展示的窗口。游戏中有 `CodexRateLimits.read` 的实现，桌面轮询没有调用它。要核对真实情况，可从「管理用量」进入官方页面 |

## 其余联网与本机功能

| 功能 | 接入与发送范围 | 凭据 |
| --- | --- | --- |
| [Zenodo 预印本](zenodo.md) | `sandbox.zenodo.org` 和 `zenodo.org` 分开。测试只读草稿。发布需单独确认，上传选定 PDF 和公开元数据 | 在游戏的掩码框输入该站个人访问令牌。按站点和本机账号区分，仅本次会话保留。写入及发布需 `deposit:write`、`deposit:actions`。公开记录与公开文件下载不带 Bearer。重启后恢复发布要重新提供相应令牌 |
| 文献跟踪 | 默认关闭。授权后按跟踪类型查询 Crossref 和 OpenCitations，发送在研检索词或已发表作品的 DOI。检索词可能暴露研究方向 | 客户端未配置这两家的密钥，不发送 OpenAI 凭据 |
| Zotero 书目 | 只访问本机 `127.0.0.1:23119`，读取指定分类的书目，禁用代理和跳转 | 不使用云端 API Key |
| Lean 版本「联网核对」 | 查询 `release.lean-lang.org` 和 GitHub 的 Lean 发行元数据 | 公开请求，不带玩家令牌 |
| 安装原版 Codex | 安装工具从 OpenAI 的 GitHub 发行页获取固定版，或使用离线归档。安装和启动核对摘要 | 不使用 ChatGPT 或 GitHub 令牌。玩家自己的 PATH 中装有 Codex 不等于游戏已安装 |
| 研究室、剧情、皮肤、笔记、论文库、PDF 阅读、本机表单 | 游戏逻辑、本地 Git、PDF 导入检索、TeX 编译、Lean 与 Comparator 重放、审稿复算和投稿登记均有本机路径。将材料选入联网任务是另一步 | 这些本机操作无需模型令牌。此项不涵盖玩家另行安装工具或在外部浏览器访问网站的行为 |

## 从哪里核查或修改

| 问题 | 代码入口 |
| --- | --- |
| 谁接到玩家操作 | [ResearchSession](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResearchSession.java)、[StudioDraw](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioDraw.java)、[StudioPlanCheck](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioPlanCheck.java)、[Advisor](../src/main/java/com/xenoamess/cyan_potion/laevateinn/advisor/Advisor.java) |
| 自动研究怎样选路 | [ResearchPilot](../src/main/java/com/xenoamess/cyan_potion/laevateinn/autopilot/ResearchPilot.java)、[StudioChannel](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioChannel.java)、[CodexResearchProvider](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexResearchProvider.java)、[ResponsesResearchProvider](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ResponsesResearchProvider.java) |
| 游戏怎样发 HTTP 请求 | [AdvisorService](../src/main/java/com/xenoamess/cyan_potion/laevateinn/advisor/AdvisorService.java)、[ResponsesClient](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesClient.java)、[ResponseTransport](../src/main/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponseTransport.java) |
| 原版程序怎样启动 | [安装脚本](../tools/install_codex.py)、[CodexRuntime](../src/main/java/com/xenoamess/cyan_potion/laevateinn/CodexRuntime.java)、[CodexProcess](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexProcess.java)、[CodexAppServer](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAppServer.java)、[ResearchAgent](../src/main/java/com/xenoamess/cyan_potion/laevateinn/researchagent/ResearchAgent.java) |
| 谁保存和刷新令牌 | [LoopbackLogin](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auth/LoopbackLogin.java)、[OpenAiOidc](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auth/OpenAiOidc.java)、[ChatGptAuth](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auth/ChatGptAuth.java)、[SessionVault](../src/main/java/com/xenoamess/cyan_potion/laevateinn/auth/SessionVault.java)、[AccountStore](../src/main/java/com/xenoamess/cyan_potion/laevateinn/accounts/AccountStore.java) |
| 谁选账号、记授权和用量 | [ChatGptAccounts](../src/main/java/com/xenoamess/cyan_potion/laevateinn/accounts/ChatGptAccounts.java)、[StudioConsent](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioConsent.java)、[StudioAccountRefresh](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioAccountRefresh.java)、[UsageWindows](../src/main/java/com/xenoamess/cyan_potion/laevateinn/accounts/UsageWindows.java)、[CodexRateLimits](../src/main/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexRateLimits.java)、[StudioBudget](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioBudget.java) |
| 其他服务怎样接入 | [ZenodoCredentials](../src/main/java/com/xenoamess/cyan_potion/laevateinn/ZenodoCredentials.java)、[ZenodoApi](../src/main/java/com/xenoamess/cyan_potion/laevateinn/zenodo/ZenodoApi.java)、[PublicLiteratureService](../src/main/java/com/xenoamess/cyan_potion/laevateinn/tracking/PublicLiteratureService.java)、[ZoteroBridge](../src/main/java/com/xenoamess/cyan_potion/laevateinn/bibdesk/ZoteroBridge.java)、[LeanToolchains](../src/main/java/com/xenoamess/cyan_potion/laevateinn/lean/LeanToolchains.java) |

**扩展边界**　目前只有自动研究按 [ResearchProvider](../src/main/java/com/xenoamess/cyan_potion/laevateinn/provider/ResearchProvider.java) 接口选择执行路径。普通聊天、抽卡、手动讨论及方案测试仍直接使用现有账号与客户端。第三方模型服务、可编辑服务地址和分供应商的密钥管理见[后续任务](research-providers.md#多供应商接入任务清单)。只添加一个自动研究适配器，其他入口仍然走 OpenAI。
