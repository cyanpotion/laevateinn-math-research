# math_research_public

一份可以单独复制的数学研究规范包。以本目录为根，读取 [步骤清单](rules.json) 中的 `common` 和当前 `steps` 条目。路径均相对本目录，文件列表只用于定位资料，不授予执行权限。研究过程读取[工作约定](AGENTS.md)和[检查表](docs/paper_lessons_learned/paper_checklist.md)，核对真实论文版本、用户决定与可复现证据。

| 工作 | 主要入口 |
| --- | --- |
| 选题、选刊 | [开题评分](docs/research/TOPIC_REVIEW.md) · [选题与选刊](docs/research/TOPIC_SELECTION.md) · [期刊线索](docs/research/JOURNAL_POOL.md) |
| 研究、审阅 | [研究协议](docs/research/ITERATION_PROTOCOL.md) · [评分说明](docs/research/REVIEW_RUBRIC.md) · [量表](docs/research/RESEARCH_REVIEW_V2.json) |
| 验证、引用 | [本机形式化](docs/research/PALOMAR_RELEASE_GUIDE.md) · [自动修订和只读复核](docs/research/REFERENCE_AUDIT_PROMPT.md) · [空白核验表](docs/research/REFERENCE_AUDIT_TEMPLATE.md) |

生成复现包时按 `optional.reproduction` 读取[目录、资源与复现要求](docs/research/Research_Storage.md)和相关检查表。按实际受检版本记录结果。

启用发表后追踪时按 `optional.publication_watch` 读取[文献跟踪要求](docs/research/LITERATURE_MONITORING.md)，另行记录范围和周期。

投稿和修回按需加载 `optional.journal_delivery`，读取目标期刊的当期指南和作者提供的实际记录。返修按改动范围复用第 3 至 6 步的检查，交付前对本版全文及附件执行[全量核验](docs/research/REFERENCE_AUDIT.md)。仅作者决定并实际递交。

[Zenodo 预印本核对清单](docs/research/ZENODO_RELEASE_GUIDE.md)属于 `optional.zenodo_preprint`，仅在玩家主动准备发布时按需读取，不加入常规研究步骤。

## 数据来自调用方

论文、索引、调研批次、审阅材料、投稿记录和个人经验均由调用方在本包外提供。初次使用允许空白档案。`papers/INDEX.md` 和调研索引仅说明格式，不能充当查重结果。第 7 步将经验写入调用方指定的经验目录。独立审稿者只读冻结材料与空表，不能看到历史判断、身份卡或其他任务。

[空白身份卡](templates/author-card.example.json)只用于本地界面建档，不进入研究指令清单。复制到个人档案后填写，不直接编辑此模板。空字符串表示未填，`null` 表示尚未声明，`include_in_paper` 默认为空。每项机构记录按需包含英文机构名、院系和公开的机构地址。署名及可公开字段由作者逐篇选择。模板不提供个人默认值。

## 复用与检查

使用 Python 3.11 或更新版本，仅依赖标准库。从本目录运行 `python -B -m unittest discover -s analysis` 可用合成数据检查选题和审稿计算。Windows 上若中文输出解码失败，请先在当前 PowerShell 窗口设置 `$env:PYTHONUTF8='1'`，再运行 `py -3.13 -I -X utf8 -B -m unittest discover -s analysis`，让测试和子进程都使用 UTF-8。

1. 用 `python -B analysis/review_topics.py --init <批次目录>` 在包外建立空表。填入候选、原分、证据、取舍和复评条件。
2. 用 `python -B analysis/review_topics.py <批次目录>` 生成中文报告。用 `python -B analysis/review_topics.py --check <批次目录>` 比对登记表、审核表和报告。
3. 审核工具仅保留 [render_review_zh.py](analysis/render_review_zh.py) 中的配置读取与计算函数。调用 `research_indices(policy, foundation, verified_contribution)` 获得综合分，缺依据返回空值。公共版本没有读取个人历史的命令行入口。

维护时按文件审阅通用规范、空白模板和工具的变化。不得整体同步私人目录、真实批次、署名、默认声明、密钥或个人路径。此包自身不连接模型，不运行后台任务，不对外提交。

## 上游更新如何生效

游戏在抽题、请求研究建议或开始 Codex 讨论前，按步骤重新读取已安装的公共包。相关文档、模板或兼容量表保存后，下次读取即生效，无需提交或重新打包。读取时若文件仍在变化，游戏会暂停该次加载。可在「研究记录 → 本步规范」查看本轮依赖和版本摘要。只改上游目录不会更新公共包。

以下命令仅供维护者在游戏模块目录手动执行。单独分发本包时不附带同步工具。先将 PowerShell 变量 `$source` 设为独立的上游检出目录，再运行只读检查。

```powershell
py -3.13 -I -B tools/sync_public_rules.py --source $source
```

检查器只比较脚本中 `FILES` 明列的 16 个相对路径，包括 `analysis` 下的两份计算工具、论文检查表和 `docs/research` 下的 13 份资料。它不会执行上游代码，双方的 `rules.json` 也不能扩大读取范围。上游指令、记忆、身份资料、论文及历史索引均不参与比较。返回码 0 表示无新差异，1 表示有差异待审阅，2 表示检查失败。

文档、模板及代码差异须逐份审阅、去标识并手动合入。仅当两份 v2 量表校验通过且只有既有权重数值变化时，报告才提供 `--apply-weights` 参数。核对数值后，在原命令末尾追加报告给出的参数和摘要，只更新公共量表。若文件又有变化，请重新检查。更新后重跑只读检查和本包测试。记录已审阅差异的 `--snapshot` 与 `--baseline` 用法见游戏模块的 `tools/README.md`。
