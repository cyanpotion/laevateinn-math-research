# 开发交接 · 2027-01-03

**接手点为独立游戏仓库 `master` 的 `880a630b`。** 本轮在这里停止开发，未定下一个版本号，未打标签或发布。公开下载仍是 [0.3.0](store/release-0.3.0.md)。引擎子模块未改。接手时先看[本次集成的 Windows 和 Linux CI](https://github.com/cyanpotion/laevateinn-math-research/actions/runs/53337861906) 和 [master 最新结果](https://github.com/cyanpotion/laevateinn-math-research/actions/workflows/build.yml?query=branch%3Amaster)，再按下文区分已验收的功能与待验证项。

## 提交与入口

| 提交 | 交付内容 |
| --- | --- |
| `9653d547` | 下一版 Windows、Linux 包的 itch 启动清单只指定游戏入口。客户端在本体和手记都安装时仍可能先让玩家选安装项 |
| `0c8290e5`、`c7ef333d` | 本地书架、itch.io 登录和书库同步、授权下载、分册与离线缓存 |
| `22b8ca2f` | 打包并检查中英文成对词典和公开的 itch.io 桌面客户端 ID |
| `17b57892` | 协调 Windows 下后台命令核对论文通道与前台保存提问的并发访问 |
| `880a630b` | 阅读室界面、账号管理、Codex 交互与扩展、直连、实时语音、双语资源、测试和验收表 |

### 账号与任务归属

在「研究设置 → 账号管理」点「登录」或 `Login`。新账号验证成功才登记，无需先填别名。默认显示名依次取已核验的 `name`、`email`、`sub`。玩家可以改名。「退出」清除登录。「删除」经确认后清除本机登记与授权，保留论文、历史和原绑定。切换优先级不会转移正在执行的任务。

**本机账号的稳定标识是随机 UUID。** [AccountStore](../src/laevateinn-math-research/src/main/java/com/xenoamess/cyan_potion/laevateinn/accounts/AccountStore.java) 在登记前分配 UUID。显示名、列表位置和账号记录对象都可能变化。改名会替换不可变记录，旧的模型目录检查曾用记录对象的引用相等性判断授权是否仍有效，因而会错误丢弃查询结果。现在 [ChatGptAccounts](../src/laevateinn-math-research/src/main/java/com/xenoamess/cyan_potion/laevateinn/accounts/ChatGptAccounts.java) 按 UUID 找到登记，另核对登录身份、授权、用量状态和启停变更。仅改名保留查询，禁用再启用仍作废旧查询。复验看 `ChatGptAccountsTest.renamingDuringTheInitialCatalogLookupKeepsTheGrantButTogglingDoesNot` 和 `StudioDualAccountJourneyTest`。

### 阅读室

从「论文书架 → 阅读室」进入。入口在 `StudioBookshelf`，联网和阅读分别看 `StudioBookshelfCloud`、`StudioBookReader`。扫描 itch 安装收据即可发现分目录安装的手记。实机识别到第 0、1 期共四份中英文 PDF。也可选本地文件或目录。支持 PDF、CBZ、EPUB 正文和 UTF-8 TXT、Markdown，EPUB 不展示图片，不读取加密书。收藏与阅读进度保存在玩家档案，不自动把书加入研究材料。

itch.io 桌面应用已注册，仓库仅保存公开客户端 ID。PKCE 回调为 `http://127.0.0.1:34567/callback`。登录后按实际文件授权列出可用读物，按需下载，断开后本档案可读已缓存的完整文件。第三方外链、未授权文件和不能识别的格式不承诺导入。详见[本地阅读](../src/laevateinn-math-research/docs/reading-local.md)及[阅读验收表](../src/laevateinn-math-research/docs/reading-acceptance.md)。

### 普通聊天与论文研究

- [原位问答与恢复](../src/laevateinn-math-research/docs/codex-inbox.md)覆盖普通聊天、题面、讲解、研究桌、手动讨论、投稿与预印本。可直接选答，也可到来信填写。可恢复的待答题跟随原对话。过期请求不会自动重发，晚答需核对草稿。私密字段、审批和临时聊天不持久化。普通发言不会自动改研究条件。
- [原生工具审批](../src/laevateinn-math-research/docs/codex-tool-events.md)和 [MCP 服务](../src/laevateinn-math-research/docs/codex-mcp.md)分别处理命令、补丁、权限和按账号配置的 HTTP 或 stdio 服务。按需启用，独立评审保持隔离。OAuth 成功后仍需逐工具授权，试用会真的调用工具。
- [会话、回滚和队列](../src/laevateinn-math-research/docs/codex-thread-history.md)从聊天「会话」或研究桌「主笔会话」进入。回滚不撤销论文、文件操作或用量。普通聊天取回单条会先保存草稿再移除队列项，主笔只复制到草稿并保留原项。均需手动发送。
- 「研究设置 → 工具与扩展」提供[多代理](../src/laevateinn-math-research/docs/codex-extensions.md)、[技能和插件](../src/laevateinn-math-research/docs/codex-skills-plugins.md)、[图片](../src/laevateinn-math-research/docs/codex-media.md)及[实时语音](../src/laevateinn-math-research/docs/codex-realtime.md)。部分托管功能需另行设备授权。语音使用独立 API 密钥和设备授权，可能另计费用，不复用游戏的 ChatGPT 登录。
- [推理通道](../src/laevateinn-math-research/docs/codex-direct.md)默认 Codex。聊天、抽卡、新论文、方案测试可分开选。旧论文沿用已绑定的通道，故障不自动改道。直连追加消息排入下一轮。需要同轮插话时用 Codex。

## 验收结果与限制

[逐项验收表](../src/laevateinn-math-research/docs/codex-acceptance.md)覆盖 152 项原版协议及 108 项功能操作。普通和研究是同一组 260 条的两个视角。另有 20 条阅读功能。表中状态描述实现范围，不能直接当成实服通过数。

| 场景 | 完整支持 | 条件支持 | 明确不支持 | 未实现 |
| --- | ---: | ---: | ---: | ---: |
| 普通对话 | 149 | 86 | 18 | 7 |
| 研究主笔 | 148 | 69 | 36 | 7 |
| 阅读室 | 8 | 9 | 3 | 0 |

两种对话共同未实现的七项为主动标记原生已读、切换项目或环境、编辑原生目标、原生线程或模糊文件搜索、安装或执行自定义钩子、导入外部代理配置、内置 WebRTC 终端。接收状态通知和主动操作分开验收。

| 环境 | 结果与范围 |
| --- | --- |
| Windows、Temurin 25、无窗口 | 集成检查 711 项中 710 通过、1 跳过。扩大到 1,541 项时 5 失败、2 错误、3 跳过。已修复文献跟踪入口预期、抽卡期间按钮位置、投稿语言提示断言和研究保存竞态。又修复了登录提示断言与改名期间的模型目录失效。最终针对相关 9 类跑了 95 项，全部通过。没有重跑全部 1,541 项 |
| Windows 并发复验 | `Notebook.harness()` 与 `saveRun()` 共用同一实例的锁，避免读端阻塞研究状态文件替换或读到已删除的恢复标记。12 个线程完成 1,714 次核对，同时保存 30 次提问，零错误。原生回环 `SinglePaperSteeringJourneyTest` 3 项通过 |
| Codex 0.180.0 | 原版进程结合本机模拟服务，协议专项 422 项通过。覆盖审批、MCP、插件工具调用、协作、历史等。与其他测试有重叠，不能累加 |
| 窗口与界面 | Windows 中英文真实引擎窗口、英文无窗口各通过 33 项检查，含阅读室和隐私遮罩。最后的账号按钮缩写另用双语模拟账号画面检查，未再跑整套窗口测试 |
| 真实模型 | [双通道实测](../src/laevateinn-math-research/docs/direct-live-check.md)使用专用游戏档案，在同一账号、模型和推理强度下，Responses 与 Codex 都对三行四列例题完整回答 `12`。没有据此验证整篇论文、实际扣量或长任务恢复 |
| 打包和表格 | 打包专项 Python 120 通过、1 跳过，Node 149 通过。验收表校验涉及 280 行、110 个测试类，校验脚本的 5 个测试通过。Windows CI 配置了 33 个原版测试类 |

### 接手时先核对

1. 查看上方 CI 对应提交的结果。需要复现时按[构建工作流](../.github/workflows/build.yml)使用仓库 Temurin 25 和随包 Codex。下列命令只检查验收表和测试入口。按批运行的命令见[逐项验收表](../src/laevateinn-math-research/docs/codex-acceptance.md)。
2. 真实 itch.io 登录、已购和赠送书籍同步、付费附件下载及离线重开仍待真实授权验收。本轮使用本机真实安装收据和模拟联网服务，没有实际购买。Linux 桌面密钥环与人工游玩也待验证。
3. 真实麦克风和扬声器、在线语音、付费图片生成和外部插件授权仍待单独验收。已有真实模型测试授权仅用于上面的固定例题。不要把专用档案、密钥、私人书籍、原始日志或个人截图放入公开仓库。

```powershell
python -I -B -X utf8 scripts/check_codex_acceptance.py
python -I -B -X utf8 scripts/test_codex_acceptance.py
```

## 下次正式发行

沿用[发版规范](release.md)、[渠道手册](release-channels.md)、[双语展示规范](store/localization.md)和[出刊规范](bulletin.md)。以同一版本和提交生成双语更新日志、实机图册、商店说明和公告。公开操作指南继续免费。内部与买家使用相同的《研究室手记》双语定稿，付费文件只在 itch.io 游戏页增订。定稿和商品包留在公开仓库外。

正式 Steam AppID 配置前，GitHub Releases 和 itch.io 同步公开，Steam 仅暂存两个 depot。测试应用不能用于正式送审或发行。itch.io 优先用 Butler。下一次回下载时核对两平台唯一启动入口，区分「选安装项」和「选启动脚本」两个弹窗。本轮没有替换任何公开包。
