# 审阅上游规范的变化

[sync_public_rules.py](sync_public_rules.py) 供公共包维护者在本机使用。可以单独检查待分发的公共包，或对照独立上游检出。默认只检查。游戏读取公共包的方式见[研究规范](../docs/rules.md)。切换论文库不会触发这个工具。

从游戏模块目录执行下列命令。需要 Python 3.11 或更新版本及随项目维护的[公共量表校验器](../math_research_public/analysis/render_review_zh.py)。示例中的 `$source` 是只读上游目录，`$baseline` 是在两份检出之外保存的本地 JSON 文件路径。公共包默认为同级的 `math_research_public`，检查另一份独立公共包时给各命令加上 `--public $public`。

## 公共包分发前检查

```powershell
py -3.13 -I -B tools/sync_public_rules.py --check-package
```

此命令不需要上游目录。也可以加 `--public $public` 检查已单独复制好的待分发目录。它核对清单版本、0 至 7 步和可选任务入口、公开文件范围、UTF-8、量表与两份脚本的执行摘要。检查两份索引只留表头、身份卡模板保持全空，并筛查常见邮箱、ORCID、凭据赋值和署名命令。校验器只运行本游戏目录内已核对摘要的量表计算代码。执行工具变动时须先独立审阅并测试，再同步核对维护工具和桌面端的摘要。

分发目录应包含 24 份运行资料和模板，另允许保留公共包自带的两份测试脚本。此命令在已知公共目录内核对文件名，不进入额外目录，也不打印可疑文件名或内容。请在干净的分发副本上检查，排除 Git 元数据、Python 缓存及其他私人文件。成功返回 0，发现缺失、额外或不合规项目返回 2。仍需人工核对内容是否适合公开，并在桌面验证动态链接、章节和评分运行结果。

## 迁移选题规则

`rules.json` 的 `steps["0"]` 须直接列出 `docs/research/` 下的 `TOPIC_REVIEW.md`、`TOPIC_SELECTION.md`、`JOURNAL_POOL.md`、`Research_Scouting_Index.md`，以及 `papers/INDEX.md` 和 `analysis/review_topics.py`。分发检查和上游对照都核对这六项。仅在第 2 步列出选题文档可能让第 0 步继续调用旧评分逻辑，却读不到新版审核依据。两个索引在公共包内保持为空表。

游戏每次检索和补抽前重读当前公共包。更新上述三份文档的通用条款后，下一次检索会使用新正文和摘要。未完成的请求仍受原摘要约束。仅修改上游检出不会改变游戏，修改 Markdown 中的分数阈值也不会改变脚本计算。若分档算法有变化，需将量表、受信任脚本、桌面字段及分档边界测试一起核对。`--apply-weights` 只覆盖研究审稿 v2 量表，不处理选题分档。

## 初次核对上游

```powershell
py -3.13 -I -B tools/sync_public_rules.py --source $source
```

工具只按源码中的 `FILES` 从上游读取 16 个相对路径，包括通用规范、核验空表、论文检查表、两份 Python 工具及量表。它不会遍历上游目录、跟随文档链接或执行上游代码。两边的 `rules.json` 都无法扩展白名单。私人指令、记忆、历史批次、论文和调研索引、署名、致谢与身份模板均不在其中。

另有 8 项标记为 `public-only`，只检查公共包一侧，包括 `rules.json`、公共指令、记忆、两个说明文件、两份索引和空身份卡。公共入口缺失、出现额外目录指令、执行脚本与桌面核准版本不符等情况会阻止保存基线和应用权重。完整分发目录的额外文件检查只在 `--check-package` 下执行。

报告按字节比较，`equal` 表示相同，`different` 表示有差异，换行符变化也会报告。**逐份在本机复核。** 公共文案和脚本有意做过删改，只把能公开的通用规则、空表或必要逻辑人工整理到公共包，复核授权边界、链接、隐私和测试结果。不要复制私人案例、题名、署名、机器路径、账号、旧授权或整份脚本。工具无法判断两份文字的含义是否等价。

## 只应用已核对的量表权重

两份 v2 量表必须都通过公共校验，除既有权重数值外的内容须一致。工具会列出变动的指标、维度、原值、新值和本次审阅摘要。若量表增加了私有字段，或修改了说明、来源、维度等内容，工具不会给出写入命令。

```powershell
py -3.13 -I -B tools/sync_public_rules.py --source $source --apply-weights $digest
py -3.13 -I -B tools/sync_public_rules.py --source $source
py -3.13 -I -B -m unittest discover -s math_research_public/analysis
git diff -- math_research_public
```

`$digest` 取自刚审阅的报告。它绑定两边全部白名单文件的 SHA-256 和候选量表。重新检查后工具只在公共量表原有结构上更新数值，按 UTF-8 和两空格缩进重写 JSON，再用同目录临时文件替换。不能无损往返的十进制数会被拒绝。工具不写上游、不提交、不联网。请在没有其他进程改写目录的本地检出中运行。两份根目录不可重叠，路径不接受父目录跳转、符号链接、目录联接或硬链接文件。每个白名单文件须非空且不超过 2 MiB。

## 跟踪已审阅的差异

确认两份检出中的差异都已处理或明确保留后，保存摘要对。后续先比对旧基线，核实变化后另存新基线。基线只记录白名单相对路径与两边的文件摘要，公共包独有项的上游栏为 `null`。旧版 16 项基线需重新核对后另存。基线保留在本机，勿随公共包分发。

```powershell
$snapshot = py -3.13 -I -B tools/sync_public_rules.py --source $source --snapshot
if ($LASTEXITCODE -eq 0) { $snapshot | Set-Content -LiteralPath $baseline -Encoding ascii }
py -3.13 -I -B tools/sync_public_rules.py --source $source --baseline $baseline
```

`reviewed` 表示两边仍与基线匹配。`source`、`public` 和 `source+public` 分别表示上游、公共包和双方有变化。清单增减会使旧基线失效。检查返回码 0 表示无新差异，1 表示需审阅，2 表示路径、文件、量表、基线或摘要检查失败。导出摘要和应用权重成功时返回 0，应用后仍须复核其余差异。

运行 `py -3.13 -I -B -m unittest discover -s tools` 可在临时目录用合成材料验证路径、隐私、变更和失败恢复。
