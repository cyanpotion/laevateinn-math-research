# 审阅上游规范的变化

[sync_public_rules.py](sync_public_rules.py) 供公共包维护者在本机使用。它读取两份独立检出，默认只检查。游戏运行时选择私人目录的方式见[研究规范](../docs/rules.md)。玩家切换目录不会触发这个工具。

从游戏模块目录执行下列命令。需要 Python 3.11 或更新版本及随项目维护的[公共量表校验器](../math_research_public/analysis/render_review_zh.py)。示例中的 `$source` 是只读上游目录，`$baseline` 是在两份检出之外保存的本地 JSON 文件路径。公共包默认为同级的 `math_research_public`，检查另一份独立公共包时给各命令加上 `--public $public`。

## 初次核对

```powershell
py -3.13 -I -B tools/sync_public_rules.py --source $source
```

工具只按源码中的 `FILES` 读取 16 个相对路径，包括通用规范、核验空表、论文检查表、两份 Python 工具及量表。它不会遍历目录、跟随文档链接或执行上游代码。两边的 `rules.json` 都无法扩展白名单。私人指令、记忆、历史批次、论文和调研索引、署名、致谢与身份模板均不在其中。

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

确认两份检出中的差异都已处理或明确保留后，保存摘要对。后续先比对旧基线，核实变化后另存新基线。基线只记录白名单相对路径与两边的文件摘要，保留在本机，勿随公共包分发。

```powershell
$snapshot = py -3.13 -I -B tools/sync_public_rules.py --source $source --snapshot
if ($LASTEXITCODE -eq 0) { $snapshot | Set-Content -LiteralPath $baseline -Encoding ascii }
py -3.13 -I -B tools/sync_public_rules.py --source $source --baseline $baseline
```

`reviewed` 表示两边仍与基线匹配。`source`、`public` 和 `source+public` 分别表示上游、公共包和双方有变化。清单增减会使旧基线失效。检查返回码 0 表示无新差异，1 表示需审阅，2 表示路径、文件、量表、基线或摘要检查失败。导出摘要和应用权重成功时返回 0，应用后仍须复核其余差异。

运行 `py -3.13 -I -B -m unittest discover -s tools` 可在临时目录用合成材料验证路径、隐私、变更和失败恢复。
