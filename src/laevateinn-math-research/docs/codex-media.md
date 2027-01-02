# Codex 图片工具

[English](#images-with-codex) · [扩展与协作](codex-extensions.md)

在 **设置 → 工具与扩展 → 图片工具** 打开面板。每次请求都启动独立的 Codex 会话，使用当前所选模型。面板不自动带入论文、聊天或其他工具的授权。

1. 用 **添加图片** 选择本机的 PNG 或 JPEG。翻页检查所有图片，移除不想发送的图片。游戏保留选取时的像素快照，重新编码为 PNG。原件的路径、文件名和元数据不会随图片发送。请先遮挡图片中可见的私人信息。
2. 点 **编辑要求** 填写问题或图片描述。**看图** 使用当前游戏账号。**生图** 可以仅凭文字生成新图，也可用最多 5 张已选图片改图。两种操作都会先显示确认页，发送内容包括要求和**全部已选图片**。请求可能消耗方案用量。
3. 生图和改图需要临时登录原版 Codex。只在本人发起请求后，按游戏内提示到 [OpenAI 设备登录页](https://auth.openai.com/codex/device) 输入设备码。不要把设备码发给他人。回到游戏核对脱敏邮箱和方案，确认后才发送。该登录仅供本次进程使用，不更改游戏账号。能否生图取决于账号、模型及剩余额度。
4. 在 **生成结果** 翻页查看图片。选择 **保存 PNG 副本**，再选本机目录。每次另存一个新文件，保留原始 PNG 字节。离开面板会清空预览、草稿和回答，请先保存需要的副本。**取消** 可停止本机等待，服务端已受理的请求仍可能计入用量。

Codex 会在本机玩家档案的 `media` 目录下保留会话记录，可能包含要求和图片。看图始终发送内联图片。同时允许原生 [view_image](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/handlers/view_image.rs) 在独立只读目录打开编号副本。部分 Windows 沙盒无法执行这种受限读取，模型仍可使用内联图片。面板区分内联发送和已确认打开副本。结束后游戏只清理自己创建且身份与内容未变化的编号副本。

[OpenAI 的订阅令牌限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) 不允许使用游戏的直连令牌生图。生图进程使用单独的设备授权，遵循 [Codex 0.180.0 的工具可用条件](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/tools/spec_plan.rs) 和 [原版图片工具的改图限制](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/ext/image-generation/src/tool.rs)。改图只使用内联参考图。游戏仅接收当前线程、当前轮次成功完成的内联 PNG。同一结果只收一次。仅返回文件编号、链接、磁盘路径、其他格式或无效数据时，游戏不会据此下载或打开文件。

## Images with Codex

Go to **Settings → Tools & extensions → Image tools**. Each request starts a separate Codex conversation with the selected model. It starts without your paper, chat history or other tool grants.

1. Select **Add images** to choose local PNG or JPEG files. Review each preview and remove unwanted images. The game snapshots pixels on selection and re-encodes them as PNG, omitting the original path, name and metadata. Hide any private information visible in the images first.
2. Select **Edit prompt**. **Analyze** uses the selected game account. **Generate** can start from text alone or use up to five selected images for an edit. Review the request before sending. Both actions send your prompt and **all selected images** to OpenAI and may count toward plan usage.
3. Generation and editing require a temporary Codex sign-in. Only enter the code on [OpenAI’s device page](https://auth.openai.com/codex/device) after starting the request yourself. Keep the code private. Confirm the masked email and plan in the game before sending. This login expires with the process and leaves your saved game account unchanged. Availability depends on the account, model and remaining allowance.
4. Browse **Generated images** and select **Save PNG copy** to pick a local folder. Each save creates a new file with the original PNG bytes. Leaving clears the previews, draft and response, so save any copies first. **Cancel** stops local work. The service may still count an accepted request.

Codex keeps local session records under `media` in your player profile. These records may include prompts and images. Analysis always sends inline images. The native `view_image` tool can also open numbered copies in a private read-only workspace. Some Windows sandbox configurations block this restricted read. The model can still use inline images and the panel reports which route Codex confirmed. On exit the game removes only its own unchanged numbered copies.

[Subscription token restrictions](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) require separate authorization for image generation. Edits use inline references only. The game accepts each successful inline PNG once from the current thread and turn. It never follows links, opens reported paths or downloads remote file IDs from image events.

## 离线验证 / Offline coverage

- `StudioMediaTest` covers bilingual previews, local approval, cancellation, stale picker callbacks, private device prompts and screenshot masking.
- `CodexMediaTest` covers native turn input, workspace and event validation, malformed results, usage limits, duplicate events, snapshot cleanup and byte-preserving export.
- `CodexMediaProbeTest` runs the pinned CLI with a loopback Responses fixture, checks inline input and the workspace boundary, and verifies the generation launch configuration. The tests use synthetic pixels and simulated events. They do not sign in to a live account or exercise paid image generation.
