# 《研究室手记》出刊与验收

每个正式版本（含修复版）更新一期。团队和读者使用同一份中文 PDF 和同一份英文 PDF。每期优先讲清这次更新增加了哪些功能、解决了什么问题、怎样观察到结果、还有哪些已知限制。读者可以在[游戏页](https://xenoamess.itch.io/laevateinn-math-research)选购第 0、1 期合集。

| 读物 | 内容 | 交付 |
| --- | --- | --- |
| [公开操作图册](store/feature-tour.md) | 入口、操作步骤和结果 | 官网与 GitHub 免费开放。可见操作变化时同步更新 |
| 研究室手记 | 本版变化、问题复现、实机对照、实现说明与双语更新日志 | 内部阅读和游戏页的付费文件共用同一份定稿。付费正文、原稿和商品包保存在公开仓库外 |

第 0 期《从一张题卡开始》为创刊号，按 0.1.0 至 0.2.1 的已发布功能回顾。第 1 期《她还在想吗？》聚焦 0.3.0。此后递增期号，版本号用于回执和目录。增订保留同一期号和对应上传渠道。游戏始终免费下载。

## itch.io 下载与购买

在[游戏页](https://xenoamess.itch.io/laevateinn-math-research)点击 Download Now，跳过捐赠即可下载完整游戏和三页双语试读。购买手记时，在 Included files 中点击 Notes from the Study，确认金额达到文件旁的当期标价。一个 ZIP 含两期中英共四份 PDF，单独下载并解压即可阅读。低于标价的捐赠不能解锁手记。

找不到订单的买家可[重发下载链接](https://itch.io/docs/buying/already-bought)。

### 赠送手记

在游戏项目 5876764 的 [Download keys](https://itch.io/game/keys/5876764) 页面选择 **Create key group**。直接点击 **Create download key** 会立即创建普通链接，本项目的普通链接只能下载免费文件。

1. 填写便于追踪的组名和数量（Count）。按收件人数分配，每人一条链接。
2. 将 **Unlock price** 设为 4.00 美元，即手记常价。收件人无需付款。按 [itch.io 下载密钥规则](https://itch.io/docs/creators/download-keys)，该金额可解锁同一项目中标价不高于它的文件。发放前核对文件范围，留空只能领取免费内容。
3. 保留 **Require key to be claimed**，让收件人先绑定账号。保持 **Unlock all files** 和外部密钥选项关闭。
4. 获得发放授权后再提交。下载链接只私下交给收件人，不写入公开回执、仓库或截图。

### 第 0、1 期交付表

| 项目及用途 | Butler 渠道 | 上传 ID | 1.1.0 构建 | 可见范围 |
| --- | --- | --- | --- | --- |
| 游戏 5876764，合集 | `notes-00-01` | 22440658 | 3048938 | 单独定价 4 美元，参加平台促销 |
| 游戏 5876764，试读 | `notes-sample` | 22440769 | 3048996 | 免费 |

游戏选择 `$0 or Donate`。两个游戏包和试读均不设付款门槛，只有合集设单独价格。手记类型为 Book or Document。已有渠道更新直接沿用上传 ID。新建渠道先用 `--hidden`，保存文件价格并复核后再公开。[平台折扣](https://itch.io/docs/creators/sales)作用于单独定价文件，勿用手动涨跌门槛代替促销。建议付款额与文件门槛相互独立，促销开始及结束时分别检查。

## 编辑规范

1. 用实机实例说明原有问题、新行为及用户需要的操作。区分本机演示、真实服务、尚未实测的情形。开篇给出本版要点和目录。每期列出新增、改进、修复、兼容性与已知问题，必要时补充已实现的技术细节。
2. 使用礼貌、面向玩家的语言。只用隔离演示档案、合成对话和可公开的资料。检查图片、正文、书签、链接和元数据。排除密钥、身份资料、账号后台、私人稿件、玩家原话、不当用语、未公开构想和后续计划。素材有问题时重新采集。文字筛查只作辅助，出刊人逐页核对两种语言。
3. 同一张图在同一语言中只排一次，复盘可按页交叉引用。公开操作图册的内容始终可免费阅读。原始编辑意见、未定方案与复现日志留在交付包外。

## 每版出刊

使用 Python 3.11+。制刊和打包需要 PyMuPDF（本次使用 2.3），生成 PDF 另需 Chrome 或 Chromium。可设置 `BULLETIN_CHROME`。制刊工具启动独立无头进程。持续集成和普通回执校验只用 Python 标准库。工作目录及临时目录按仓库约定设置。

1. 先更新版本和双语 CHANGELOG。在仓库根执行 `python -B -X utf8 scripts/bulletin.py init --number 02`，将 02 换成实际期号。原稿默认位于 `F:/cyan_potion/publications/laevateinn/desk/vX.Y.Z/source.json`。其他机器设置 `LAEVATEINN_PUBLICATIONS` 为仓库外的绝对目录，脚本追加 `desk/vX.Y.Z`。已有原稿不会覆盖。
2. 在 `zh-CN` 与 `en` 分别填标题和导言。`steps` 每项有唯一的英文小写 ID 和两种语言的图题、说明。按语言保存 `ID.png`。参考[实机采集流程](store/feature-tour.md#维护图册)。`sample` 为允许公开的页码列表，从 1 起，默认空。勿把正文 PDF 设为试读。
3. 默认排封面、逐图说明与五组更新日志。可在 `pages` 安排双语专题页、图版和分组日志。专题页用 `layout`、双语栏目与标题、`body` 数组。图版用 `plate` 指向步骤 ID。专题内嵌图用 `capture`，在相关图版用 `aside` 引用其说明。`{"changes":[2,3]}` 把五组日志分成两页。所有图版都需要入刊。
4. 执行 `python -B -X utf8 scripts/bulletin.py seal`，逐页检查打印结果。目录用源稿摘要区分修订。运行 `python -B -X utf8 scripts/bulletin.py verify` 验证两种语言。冻结提交前只提交 `docs/bulletin/vX.Y.Z.json` 回执和程序、文档。原稿、PDF、ZIP 均不进入游戏、网站、公开工件或 Git。
5. 执行 `python -B -X utf8 scripts/bulletin.py pack`，只按回执中的文件打包，输出目录为本期的 `delivery`。先检查文件名、内容、免费试读页和两个包的区别。按交付表使用 Butler。首两期修订时沿用游戏页的合集和试读渠道，保留全部已购内容。手记不得推到 Windows 或 Linux 渠道。
6. 用 Butler 查构建状态，取回各渠道，对照正式 PDF 的 SHA-256 和试读页。以匿名访客核对商品介绍、结账页金额和跳过付款后的文件列表。创作者身份回读文件无法验证买家的付款权限。记录商品编号、构建号、版本和校验结果。

## 首两期复验

```powershell
python -B -X utf8 scripts/bulletin.py verify --backfill --tag v0.2.1
python -B -X utf8 scripts/bulletin.py verify --backfill --tag v0.3.0
python -B -X utf8 scripts/bulletin.py pack --backfill --tag v0.3.0 --include v0.2.1
```

以上命令使用本次制刊的代码和对应原稿。两期合集的正式包应有四份 PDF，免费试读仅含第 1 期每种语言的第 1、3、8 页。游戏页交付的 PDF 必须与内部定稿逐份一致。

## 发行检查

推送 CI 校验当前回执、首两期回执与失败用例。游戏发行工作流按目标提交验证版本、日志摘要和双语 PDF 校验值。本地 `ship.py` 另核对原稿、图片和 PDF。源码、排版程序和正文任一变动都要重新核验。历史游戏标签保持原样，回顾刊的回执单独保存在当前分支。
