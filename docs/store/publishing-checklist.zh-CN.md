# itch.io 与 Steam 上架清单

核对日期为 2027 年 1 月 1 日。以 [0.1.1 公开下载](https://github.com/cyanpotion/laevateinn-math-research/releases/tag/v0.1.1) 和 [0e9e0343 开发版](https://github.com/cyanpotion/laevateinn-math-research/commit/0e9e0343) 为准。下面的优先级是项目建议。开发者账号、签约、付款和税务状态需在各平台后台确认。

**建议先用 itch.io 的受限页面测试 Windows 版。** 同时向 Valve 说明 ChatGPT 授权和本机命令的工作方式，得到答复后再确定 Steam 的联网功能与定价。首次体验应让玩家在不登录、不消耗外部额度的情况下，独立完成「找反例 → 改猜想 → 对照两版 → 放回书架」。

## 现有材料

- [x] Windows 和 Linux x64 独立包，附 Temurin JDK 25、原版 Codex 0.180.0、许可、源码附包及校验清单。Linux 仍缺实机桌面验收。
- [x] [中文介绍](store-copy.zh-CN.md)、[主视觉](key-art.png)、[10 张 1920×1080 实机图、60 秒和 15 秒预告](README.md)。截图来自 0.1.1，已达到 Steam 最低像素和比例要求，仍需选片及复核画面。
- [x] 开发版有[新版游戏配乐](../../src/laevateinn-math-research/docs/music.md)和[制作工程](../../src/laevateinn-math-research/tools/music/README.md)。0.1.1 下载和两支预告仍用旧配乐。预告的 Kokoro 中文旁白不代表游戏内有全程配音。

## P0 · 公开发售前先解决

- [ ] **核实美术使用权。** [素材记录](../../src/laevateinn-math-research/docs/asset-provenance.md#研究室与图标)中 `studio.png`、`studio-laugh.png`、`studio-puzzle.png` 的创作者与参考图来源仍未知。补齐制作账号、输入来源、授权范围和证据，无法补齐就替换，并重新检查商店图、截图和视频中使用的画面。游戏代码的 AGPL-3.0-only 声明不能代替逐项授权记录。参见 [Steam 上架限制](https://partner.steamgames.com/doc/gettingstarted/onboarding)。
- [ ] **确认实时 AI 的接入方式。** 当前由玩家授权自己的 ChatGPT 方案，可能消耗其用量。Valve 针对持续按输入输出产生成本的外部服务，要求开发者管理玩家访问，并使用 Steam 支持的方式收款。向 Valve 书面确认自带订阅、无游戏内售卖额度的流程是否适用，附登录录屏、谁付费、限额、拒绝登录后的可玩内容及审核入口。若不可行，评估独立离线版本或开发者管理的服务。另行核对模型服务与客户端分发条款。参见 [Steam 内容调查及问答](https://partner.steamgames.com/doc/gettingstarted/contentsurvey)。
- [ ] **限制本机权限与数据发送。** 目前登录后点击「写论文」可能立即启动研究。[主笔命令](../../src/laevateinn-math-research/docs/research-command-permissions.md)可使用系统用户权限。将本机写稿和联网研究分开，默认限制到获准目录，访问其他文件、执行外部程序、上传附件、投稿或付款前分别取得同意。为卡住的命令提供超时、取消、重试和恢复，验证取消后不再自动消耗额度。
- [ ] **发布隐私说明并提供可操作的控制。** 列出普通聊天、论文、附件、工具输出、第三方检索和后台版本检查的数据去向，说明本地留存、导出、删除、撤销登录和支持渠道。用虚拟论文验证日志脱敏、泄漏防护与举报流程。为实时生成内容设置防止违法输出的措施，记录拒答和误报处理。强调研究结果需要人工核查。
- [ ] **让更新和卸载保住论文。** 目前用户主目录下的 `.laevateinn` 与安装目录下的 `researches`、`research-workspaces`、`paper_lessons_learned` 并存。建议默认统一到独立的玩家数据目录，支持原路径和无损迁移。用有历史版本的测试档验证更新、校验修复、回滚、卸载重装以及自选目录。比对论文、隐藏的 Git 历史、绑定和 PDF，避免把凭据及论文自动同步到云端。参见[现有升级说明](../../src/laevateinn-math-research/packaging/README-runtime.txt)。
- [ ] **无开发环境首玩。** 在没有 Git、LaTeX、Python、Lean 和 ChatGPT 登录的新用户机器上走通演示题。现状是阅读与快速笔记可离线，开题和保存仍依赖本机 Git，正式排版需要 pdfLaTeX。可内置受许可覆盖的必要组件或提供不依赖这些工具的示例流程。缺少可选工具时说明影响和安装方式，联网前明确展示授权、用量与退出入口。
- [ ] **冻结可交付版本。** 让商店安装包、版本号、引擎提交、许可与对应源码包一致。保留源码与构建说明的稳定下载入口。核对字体、音乐、立绘、旁白、原生库等来源与商用范围。用 Windows 新账号测试中文路径、缩放、无声卡、断网、暂停与重启。Linux 通过图形、音频、中文输入、权限和启动器实测后再标为支持。

## P1 · itch.io

- [ ] 创建下载型游戏的草稿或受限页面，准备短地址、中文简介、玩法、语言、系统要求、外部服务开销、安装和反馈入口。将 1962×802 主视觉重新构图为 630×500 封面，小尺寸 315×250 仍应能读清标题。参见[建页说明](https://itch.io/docs/creators/getting-started)。
- [ ] 按 [AI 披露和质量指南](https://itch.io/docs/creators/quality-guidelines)如实勾选生成式素材，说明美术、音乐、预告旁白与运行时生成的区别。准备好公开下载后核对[搜索收录条件](https://itch.io/docs/creators/getting-indexed)。
- [ ] 按系统分配下载，先验证网页解压和 itch 客户端的安装、启动及升级。可用 [butler](https://itch.io/docs/butler/pushing) 分离 `windows` 和 `linux` 渠道，必要时加 [`.itch.toml`](https://itch.io/docs/itch/integrating/manifest.html) 指定启动动作。确认客户端启动的是游戏，路径正确，使用包内 JDK。
- [ ] 决定免费、可选付费或固定价格。若收款，核对[账户、支付与结算](https://itch.io/docs/creators/payments)。用受限链接请未参与开发的玩家完成一次首玩和一次覆盖升级，记录卡点后再公开。

## P1 · Steam

- [ ] 确认发行主体、Steamworks 权限、地区、银行、税务、AppID 和定价。按本次查阅的 [Steam Direct 入驻页](https://partner.steamgames.com/doc/gettingstarted/onboarding)，每个产品 100 美元或当地等值金额。首批产品从缴费到发布至少 21 天，[即将推出页面](https://partner.steamgames.com/doc/store/coming_soon)另需公开至少两周。两项时间可重叠，税务核验另留余量，以该 App 的后台日期为准。
- [ ] 填写[内容调查](https://partner.steamgames.com/doc/gettingstarted/contentsurvey)。记录预生成的美术和音乐，分别描述普通聊天、题卡、论文研究等实时生成入口、内容防护和玩家举报方式。明确核心游戏循环、第三方账户、额度限制和审核人员无需私人订阅也能验证的路径。
- [ ] 按[官方素材规格](https://partner.steamgames.com/doc/store/assets)制作以下文件，核对缩小和裁切后的可读性。商店语言按实际界面和字幕填写，英文窗口标题不代表已提供完整英文界面。

| 交付项 | 像素与格式 |
| --- | --- |
| 商店头图、小图、主图、竖图 | 920×430、462×174、1232×706、748×896 |
| 库封面、库头图 | 600×900、920×430 |
| 库背景、透明标志 | 3840×1240 PNG、宽 1280 或高 720 的透明 PNG |
| 快捷方式与应用图标 | 256×256 ICO 或 PNG、184×184 JPG |
| 实机图与视频 | 16∶9 实机图至少 1920×1080。按[预告片说明](https://partner.steamgames.com/doc/store/trailer)复核原始码率、音轨和字幕，首支优先展示实际玩法 |

- [ ] 配置 [SteamPipe](https://partner.steamgames.com/doc/sdk/uploading) 的构建、平台 Depot、启动项、测试分支与回退。当前包用 `Laevateinn.cmd` 或 `Laevateinn.sh`，`runWithSteam=0`，未附 Steam 原生库。先验证客户端点击「开始游戏」能正确启动、退出和更新。成就、云存档、Steam API 按需求另评估，避免提前宣称支持。
- [ ] 按[商店页和构建审核流程](https://partner.steamgames.com/doc/store/review_process)先提商店页，再提交可玩构建，附测试脚本、账号说明和离线入口，留出修改再审时间。发布前用普通玩家权限从空白库安装，确认主分支包、价格、支持链接和下载内容正确。

## P2 · 提高转化和留存

- [ ] 将新版日常与专注音乐混入预告片，保持旁白清晰。用真实游玩图展示修改猜想、比较两版和回到书架，避免仅展示立绘或菜单。
- [ ] 做一条 5 至 10 分钟的离线试玩路线，记录完成率、首次保存耗时、读档失败和误触付费调用。先以志愿者反馈为主。
- [ ] 准备版本日志、已知问题、联系方式和退款支持说明。视受众验证需求决定是否投入完整英文翻译、控制器支持、成就与安全的存档同步。
