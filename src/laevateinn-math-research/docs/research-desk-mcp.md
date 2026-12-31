# 用 MCP 浏览研究桌

先用 `engine_commands` 查看当前游戏的命令和参数，再用 `engine_status` 读取 `state.controls`。每次操作后重新读取，只把本次列出且 `nativeOnly=false` 的完整 `id` 交给 `press`。节点图收起、滚动对话或切换版本后，可用按钮会变化。用 `ui_click` 时取同一控件的 `x` 和 `y`。

## 开题与查看进度

在普通题卡页调用 `engine_command`，传入 `{"name":"press","arguments":{"id":"start"}}`。**远程开题只创建或打开本机论文，不会发起模型请求。** 桌面玩家点「写论文」后，登录有效即可开始研究。桌面的 `queue_start` 按调度开始批量研究，两处共用本机档案的[首次额度提醒](desktop.md#在游戏内核对授权)。

| 状态字段 | 含义 |
| --- | --- |
| `state.deskConversation` | 为真时正在 `DESK` 查看本篇研究对话 |
| `state.deskReferenceChoice` | 本篇第 6 步连续未取得核验依据，在研究对话中等待玩家选择。仅提供状态，不回传问题和输入内容 |
| `state.deskPdf` | 为真时正在 `READER` 查看本篇论文 PDF。尚未生成 PDF 时也可进入，此时 `page` 和 `pages` 均为 0 |
| `state.deskStep` | 在对话中，`-1` 表示跟随当前研究步骤，`0` 至 `7` 表示选中查看的节点。离开对话后返回 `-1` |
| `state.step`、`state.status`、`state.autoResearch` | 论文实际步骤、研究状态及本篇是否正在自动研究。点击节点只改变查看位置 |

## 浏览对话与 PDF

| 操作 | 可用的 `press` 控件 |
| --- | --- |
| 显示或收起节点图 | `desk_graph`。展开后用 `desk_step_0` 至 `desk_step_7` 查看节点和相应记录 |
| 回看对话 | `desk_toggle_<行索引>` 展开或收起长内容，`desk_reply_<行索引>` 定位对应回应，`desk_latest` 回到最新进度 |
| 切换视图 | `reader` 打开论文 PDF，`desk_version_<版号>` 打开指定版本，`reader_close` 回到本篇对话 |
| 阅读版本 | `reader_whole` 显示整页，`reader_fit` 适宽，`older` 和 `newer` 切换有 PDF 的版本。检查 `edition`、`page`、`readZoom` 和 `readOffset` |
| 查看工具与记录 | `paper_tools` 打开「版本与工具」，`research_record` 打开研究记录。`manuscript_back` 或 Esc 返回进入工具前的对话或 PDF。`timeline` 查看历程，`diff` 对比前版 |
| 查看稿件操作 | 在 `PAPER_TOOLS` 中按 `manuscript` 进入稿件操作页，核对 `screen=DESK`、`deskConversation=false`。用 `manuscript_back` 返回研究对话。编辑、正式排版和讨论控件 `edit`、`compile_article`、`discuss`、`codex` 仅限桌面 |

桌面上可拖动对话区的滚动条，也可以点击轨道定位。自动化使用已有的翻页键和回到底部控件。

行索引和版号以当前控件为准，例如 `desk_toggle_12` 和 `desk_version_2`。对话中也可以用 `ui_key` 发送 `UP`、`DOWN` 小步滚动，`PAGE_UP`、`PAGE_DOWN` 大步滚动，或用 `END` 回到最新进度。例如 `{"name":"ui_key","arguments":{"key":"END"}}`。

研究桌的附件操作仅限本机玩家。`desk_attach` 打开本篇附件，`desk_files` 多选文件，`desk_attach_view_<行>` 查看，`desk_attach_<行>` 移除。`desk_attach_prev`、`desk_attach_next` 翻页，`desk_attach_back` 返回清单，`desk_attach_clear` 清空，`desk_attach_done` 关闭。`project_zip` 导出私人论文工程，`project_status` 查看本机保存位置，`project_dismiss` 收起提示，不取消导出。自动化不能替玩家发送附件、读取剪贴板或导出文件。

研究桌的输入、引用和发送控件 `desk_input`、`desk_uncite`、`desk_send`、`desk_cite` 只接受桌面输入。研究对话上的 `auto_start`、`pause`、`desk_resume`、`desk_retry`、`desk_receipt` 和 `desk_decide` 也限桌面操作。等待核验决定时，玩家可用 `desk_reference_retry` 再试一次、用 `desk_reference_next` 保留未核记录进入第 7 步，或在原输入框发出自己的做法。按钮不会发送输入框里的草稿。两项选择和发送均限本机。独立「研究记录」页的 `pause`、`resume` 以该页的 `nativeOnly` 标记为准。既有 `instruct` 命令可在未自动研究的可写最新笔记上保存本地指令，调用本身不会发送请求。

## 用合成题目验证

使用[独立测试档案](desktop.md#windows-验收)。状态不含研究对话正文，但成功事件会保留原始参数，截图可能显示题卡和论文内容。仅使用合成材料。

1. 用 `press` 打开 `pool`，用 `add_topic` 传入合成的 `title` 和 `question`，再按 `start`。确认 `deskConversation=true`、`autoResearch=false`、`versions=0`。
2. 按 `desk_step_0` 查看选题，确认 `deskStep=0` 且 `step` 未变。用 `END` 恢复 `deskStep=-1`。按 `reader` 查看空 PDF 页，再按 `reader_close`。
3. 用 `save_draft` 传入合成的 `title` 和 `body`，再按 `reader`、`reader_whole`。核对 `deskPdf=true`、`edition=1`、`page=1`、`readOffset=0`。
4. 用 `engine_events` 核对成功操作顺序，用 `engine_screenshot` 检查显示结果。验收时分别记录无窗口和真实引擎窗口的结果。
