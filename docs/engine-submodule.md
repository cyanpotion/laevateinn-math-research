# 游戏与 Cyan Potion 联调

游戏通过 `engine/cyan_potion` 固定 [Cyan Potion](https://github.com/cyanpotion/cyan_potion) 的提交。执行 `git submodule update --init --recursive` 检出对应版本。根 POM 聚合引擎 parent、i18n、base、engine-mcp 和本游戏。

两仓都使用 master。需要修改引擎时先在子模块中切换到 master 并快进到 origin/master。联调后先推送引擎，再在游戏仓库验证、提交和推送子模块指针。日常构建跟随记录的提交。其他游戏可以独立选择引擎版本。上游推送不会自动改动本仓的引擎版本。更新只需提交新的子模块指针并重建，开发和发包都无需等待引擎的 Maven 或 GitHub Release。

## 语言包与升级检查

从 [76c0f7e6](https://github.com/cyanpotion/cyan_potion/commit/76c0f7e6baa3dcf4e9a28be7aa6502c4ba96af26) 起，本作启用引擎的新语言包读取器。现有的 [X8L 启动设置](../settings/LaevateinnSettings.x8l) 显式指定 [语言清单](../resources/i18n/languages.json)。窗口标题按系统语言选用简体中文或英语，缺省英语。游戏正文仍为简体中文。开发和发行都读取同一组 JSON 文件。

1. 快进子模块后，从游戏仓库根目录运行 [构建脚本](../scripts/build-laevateinn.ps1)。Maven 会一起构建三个引擎 JAR。只换同名 SNAPSHOT 后也要重建。
2. 运行 `node scripts/laevateinn-smoke.mjs --headless` 和有桌面时的 `node scripts/laevateinn-smoke.mjs`，检查研究室、对话、书架和恢复。确认窗口标题显示对应的文字。
3. 依赖变动时按[打包说明](../src/laevateinn-math-research/packaging/README.md)核对许可、两平台原生库和安装包文件清单。按[源码附包流程](../src/laevateinn-math-research/packaging/game-sources.md)核对游戏与引擎的锁定提交和四个 JAR。

本仓承接原游戏合集的游戏源码、专属资源和开发历史。原仓基线为 `5a198e2769109e705de87be437640834c695947f`。旧版开发记录中的短提交号来自原仓。私有研究材料、玩家档案和现场交接记录不随公开仓库提供。
