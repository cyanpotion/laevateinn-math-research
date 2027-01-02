# 开发交接

[2027-01-03 交接记录](../../../docs/handoff.md)列出了本轮提交、功能入口、验收结果和未完成项。

[项目入口](../../../README.md) · [版本验收](first-release-status.md) · [研究对话方案](research-conversation-comparison.md) · [引擎联调](../../../docs/engine-submodule.md)

研究工作区、玩家登录信息和真实论文分别保存在玩家本机。开发时通过测试会话隔离用户目录、档案、论文库与命令工作区。使用模拟应答检查研究流程，避免调用玩家的真实订阅。保持旧存档可读，保留对话原文及未完成操作的回执。独立仓库继续使用原游戏模块路径。

运行 `scripts/build-laevateinn.ps1` 完成 Windows 游戏回归。使用 `node scripts/laevateinn-smoke.mjs --headless` 做无窗口 MCP 验收。真实窗口与离线升级测试见[打包说明](../packaging/README.md)。
