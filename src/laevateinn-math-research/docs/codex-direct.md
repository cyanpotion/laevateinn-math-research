# Responses 直连使用指南 · Direct mode

[English](#english) · [订阅与账号设置](client.md#选择推理通道)

## 简体中文

1. 按 **F4** 打开「研究设置」。在「账号管理」选择要使用的账号，确认已授权使用 ChatGPT 方案，等模型目录加载完毕。
2. 打开「推理通道」。新档默认使用随包 Codex。可以单独切换「和莱雯婷聊聊」「选题抽卡」「新论文」「测试方案连接」，也可选择「全部直连」或「全部 Codex」。本机自动保存选择。网络代理另行设置。
3. 要先试一道题，点「测试方案连接」。看到选项时可点「直连 Responses」再点「测试所选通道」，临时选择只用于本次测试。如果已选择直连且本机没有 Codex，点击测试就会进入用量提醒或发送。例题不附论文、聊天记录或研究规范。测试会使用真实方案用量。
4. 发送前核对账号、模型、推理强度和材料。若通道、登录或授权已变化，请重新预览。服务拒绝、程序损坏或请求失败时，游戏不会自动改用另一条通道。

### 测试真实服务前

在游戏里可直接测试例题。开发者使用独立档案复验时，见[直连例题与双通道实测](direct-live-check.md)。

- 在游戏内使用本人账号完成登录和方案授权。若只显示「待授权」、登录正由其他窗口占用、用量已暂停，或模型目录没有所选型号和推理强度，请先处理对应状态。切勿复制令牌或账号文件给他人。
- 两条通道都需网络可用。直连不依赖 Codex 程序。若要对照原生通道，先点「检查 Codex」核对随包程序。这个检查不会发送例题。
- 使用同一账号、模型和推理强度，分别为两条通道各测试一次。游戏只核对完整回复是否为整数 12。一次通过仅验证该次例题，无法据此确认附件、工具、搜索、整篇论文或计费结果。部分账号或模型可能支持例题，但拒绝特定工具和参数。

### 已有论文

开题时固定的通道跟随论文。修改「新论文」只影响之后开题的论文。已绑定直连的旧稿可继续在原通道研究。打开旧稿、修改设置和查看记录都不会自动发送研究请求。尚无绑定的旧研究笔记首次打开时按「新论文」偏好登记。打开已归档论文不会补写通道。伴读无法核对研究稿通道时会停止，导入 PDF 则按「新论文」偏好翻译。

自动研究的主笔、独审、盲核及修正沿用各自的工具和材料授权。投稿和预印本对话也使用论文绑定的通道，无绑定时使用「新论文」的偏好。投稿对话只发送核对过的材料，模型可以提问，没有网页搜索或本机命令工具。填写网页、上传文件、保存预印本草稿和发布仍由作者分别确认。

### 等待回复时

- 直连聊天支持回答提问卡。追加消息会排到下一轮。需要原生同轮插话时，在开始聊天前选择 Codex。
- 网络中断后，直连可以在本轮内重新发送请求，并复用已经执行的工具结果。看见预览或进度提示时，请等完整答复。请求受理不明时，先查用量和[本机记录](client.md#直连自动研究中断后怎样核对)。
- 直连的自动研究和伴读按每次实际发送核算本机请求预算，工具回传与重连也会占用预算。每次发送都可能消耗方案用量。实际用量请在「管理用量」核对。

## English

1. Press **F4**, choose an account and authorize the game to use your ChatGPT plan. Wait for the model list to load.
2. Open **AI routes**. New profiles use the bundled Codex by default. Set **Chat with Lævateinn**, **Draw topics**, **New papers** and **Test connection** separately, or choose **All direct** or **All Codex**. Choices are saved locally. Network proxy settings are separate.
3. To try a sample problem, select **Test connection**. If the route picker appears, select **Responses direct**, then **Test selected route**. This choice applies only to the test. If direct mode is already selected and Codex is missing, the test button opens the usage notice or sends the sample immediately. The test uses your plan and includes no manuscript, research rules or chat history.
4. Review the account, model, reasoning effort and materials before sending. If the route or authorization has changed, review them again. A rejected request or missing executable never switches your route automatically.

### Before testing a live connection

For a developer check using a separate profile, see the [Windows test instructions in Chinese](direct-live-check.md).

- Sign in through the game and authorize plan usage. Resolve a pending grant, a login held by another window or a usage pause first. Check that your model and reasoning effort are available. Keep tokens and account files private.
- Both routes require network access. Direct mode works without a Codex executable. To compare both routes, use **Check Codex** to verify the bundled program first. That local check sends no sample.
- Test once per route using the same account, model and effort. The game checks whether the complete reply is the integer 12. A pass covers that sample only. An account or model may still reject specific tools or parameters. The test cannot verify attachments, search, an entire research workflow or actual billing.

### Existing papers

A paper keeps the route chosen when research started. Changing **New papers** leaves existing bindings in place. Older direct papers can continue on their original route. Opening a paper, changing settings or reading its history does not send a research request. Opening older working notes without a route records the current **New papers** preference. Opening an archived paper leaves its records unchanged. Companion reading requires a verified route for research papers and uses **New papers** for imported PDFs.

Writing, independent review, blind checks and corrections keep their separate permissions. Journal and preprint conversations use the paper’s route, or **New papers** when there is no binding. The model can ask questions about the materials you reviewed. It has no search or command tools in these conversations. Filling forms, uploading files, saving preprint drafts and publishing each require separate approval.

### While you wait

- Direct chats support question cards. Follow-ups queue for the next turn. Choose Codex before chatting if you want to steer a live turn.
- After an interruption, direct mode can reconnect within the same turn and reuse completed tool results. Wait for the final answer before relying on a preview. If delivery is uncertain, check usage and the local request log first.
- Automated research and companion reading count each direct request against the local request budget, including tool follow-ups and retries. Each may use your plan. Check the plan’s usage page for actual consumption.
