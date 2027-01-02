# 技能、插件与应用

[English](#skills-plugins-and-apps) · [扩展与协作](codex-extensions.md)

在设置的扩展页选择技能、插件或应用。先刷新目录，核对来源与用途，再按需安装、启用和选用。安装或启用只更改目录。选用后，原版 Codex 才能在当前授权范围的聊天或论文主笔会话中使用相应扩展。取消选用、停用、卸载或切换账号会使旧选择失效。独立复核不接收这些扩展。

| 入口 | 操作与边界 |
|---|---|
| 技能 | 刷新随包技能，或加入包含技能子目录的本地目录。例如在所选目录下放置 `abacus/SKILL.md`。目录授权限本次使用。随轮发送的是所选技能在独立会话中的路径。原生进程能读取同目录的配套文件，添加前请检查其中是否包含无关资料。 |
| 插件 | 本地目录可添加包含 `.agents/plugins/marketplace.json` 的绝对目录，联网来源可填写无凭据的 HTTPS Git 仓库地址。联网目录使用原生 Codex 登录。安装后查看需要另外连接的应用。只选用可信插件，插件可能包含 MCP 服务、启动本地程序或向外部服务发送内容。选用插件不会同时授权关联应用或钩子。 |
| 应用 | 刷新联网目录。需要连接时，在确认后到 ChatGPT 的应用页面完成授权，再刷新并选用。只有当前线程实际报告了该应用的可用工具才能继续。停用或取消选用会阻止之后的使用。撤销服务端连接请到对应账号的 ChatGPT 设置操作。 |

目录和安装缓存位于玩家档案的 `codex-addons/<registration>/catalog`。游戏不会导入电脑上其他 Codex 的登录、技能或插件配置。目录的启停设置保留在当前注册下。聊天与论文使用各自的隔离目录，已选技能的内容、工具的输入及结果可能进入原生上下文。授权前请检查会话中的私密资料。

原生应用与远端插件使用独立设备登录。每次需要登录的新进程都会请玩家完成设备验证并确认账号，邮箱须与当前注册一致。此路径使用 Codex 原生后端，不转交游戏的订阅令牌。缺少可核对的邮箱、账号或工作区不支持、服务未连接、网络不可用以及撤权时，相应操作可能失败。安装、授权页面和原生通知都不能证明工具已经执行。

## Skills, plugins and apps

Open the extension panel in Settings, refresh a catalog, check the source and enable the items you need. Select an item to make it available to the current native Codex chat or paper writer. Installing or enabling an item only changes the catalog. Deselecting, disabling, uninstalling or changing accounts invalidates the previous selection. Independent reviews run without these grants.

- **Skills.** Refresh the bundled list or add a local folder containing a skill such as `abacus/SKILL.md`. This folder grant lasts for the current visit. Review the entire skill folder before selecting it, including companion files.
- **Plugins.** Add an absolute local marketplace directory containing `.agents/plugins/marketplace.json`, or enter a credential-free HTTPS Git repository URL. The online catalog uses native Codex login. Check any additional app connections after installation. A selected plugin can include MCP services, start local programs or send content to outside services. Apps need separate selection. Hooks stay disabled.
- **Apps.** Refresh the online catalog. If a connection is required, approve opening the ChatGPT app page, connect the app, then refresh and select it. The native thread must report matching tools. Disable or deselect the app to stop future use. Revoke a server-side connection in the corresponding ChatGPT account settings.

The game keeps catalog settings and installed packages in the profile's `codex-addons/<registration>/catalog`. It does not import the system Codex login or catalog. Chat and paper sessions use their own directories. Skill contents, tool inputs and results can enter the native context. Check the conversation for private material before approving access.

Apps and remote plugins use a separate native device login for each process that needs it. Complete verification and confirm the account with the same email as the current registration. This route uses the native Codex backend and receives no game subscription token. A missing email, unsupported account or workspace, failed connection or revoked permission can prevent use. Installation, a login page and progress notices alone do not confirm that a tool ran.

## 协议与验证 / Protocol and verification

- Codex 0.180.0 的 `app-server generate-ts --experimental` 提供目录与输入协议。技能使用 `skills/list`、`skills/extraRoots/set`、`skills/config/write` 和 `skill`。插件使用 `marketplace/add`、`plugin/list`、`plugin/install`、`plugin/uninstall`。应用使用分页 `app/list`。插件和应用通过 `config/value/write` 设定启停，使用 `mention` 和 `mcpServerStatus/list` 对照本线程的工具。
- [CodexAddonProbeTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAddonProbeTest.java) uses the pinned native executable and a local fixture marketplace. The loopback Responses stream requests one plugin tool call, verifies its MCP result on the next request and returns the final answer. A separate native configuration check confirms that a selected app receives no game subscription token. [CodexAddonsTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/codex/CodexAddonsTest.java) covers synthetic app discovery, connector filtering, grant revocation and invalid catalog entries. These tests do not sign into a real account or activate external services.
- [Sign in with ChatGPT limitations](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) · [Codex configuration](https://developers.openai.com/codex/config-reference)
