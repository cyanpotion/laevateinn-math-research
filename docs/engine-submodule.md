# 游戏与 Cyan Potion 联调

游戏通过 `engine/cyan_potion` 固定 [Cyan Potion](https://github.com/cyanpotion/cyan_potion) 的提交。执行 `git submodule update --init --recursive` 检出对应版本。根 POM 聚合引擎 parent、i18n、base、engine-mcp 和本游戏。

两仓都使用 master。需要修改引擎时先在子模块中切换到 master 并快进到 origin/master。联调后先推送引擎，再在游戏仓库验证、提交和推送子模块指针。日常构建跟随记录的提交。其他游戏可以独立选择引擎版本。上游推送不会自动改动本仓的引擎版本。更新只需提交新的子模块指针并重建，开发和发包都无需等待引擎的 Maven 或 GitHub Release。

## 语言包与升级检查

从 [76c0f7e6](https://github.com/cyanpotion/cyan_potion/commit/76c0f7e6baa3dcf4e9a28be7aa6502c4ba96af26) 起，本作启用引擎的新语言包读取器。现有的 [X8L 启动设置](../settings/LaevateinnSettings.x8l) 显式指定 [语言清单](../resources/i18n/languages.json)。窗口标题和游戏界面共用引擎的 `I18n` 实例。未手动选择时按引擎的 Steam 或系统语言匹配，缺省英语。序章和「研究设置」的语言按钮即时切换简体中文与英语，在玩家档案中写入 `language.txt`。重启优先读这份选择。切换不重写论文、研究证据、聊天记录或草稿。

开发、无窗口验收和发行包均自动读取[英文](../resources/i18n/en/)与[简体中文](../resources/i18n/zh-CN/)目录中的 JSON 词典。新增功能可在两个目录中各放一份同名词典，打包时按[双语词典规范](../src/laevateinn-math-research/packaging/README.md#双语词典和书架登录)检查。界面使用稳定的键和 ICU 具名参数。剧情与游戏逻辑共用的内置文案在显示时按原文匹配 `caption.*`，勿将玩家输入或模型输出送入此映射。新增文案时同步更新两种语言，并运行 `StudioLanguageTest` 核对键、格式参数、剧情和保存恢复。

研究报告和研究助手在只读展示入口用 `ReportText.display` 绑定当前房间的语言。只将游戏内置的标题、提示和状态交给 `reportText`，在 `report.*` 中维护译文。动态计数和位置优先用 `ReportText.format` 的具名参数。保留玩家输入、历史记录、模型答复、私人摘录和原文引句。用于校验和保存的字段保持原值，在报告中生成供讨论使用的摘录时通过 `ReportText.canonical` 暂停翻译。运行 `ReportLanguageTest` 检查随包研究规范、研究助手和异常恢复，运行 `StudioOpeningPagesTest` 检查跨页换行。

托盘、退出确认、编辑器和文件选择器标题随游戏语言切换。已有窗口可能需要重新打开，文件选择器内的系统按钮和导航文字由操作系统提供。运行 `NativeLanguageTest` 核对游戏提供的文案，Windows 桌面验收时另检查托盘菜单和退出后的研究状态。

1. 快进子模块后，从游戏仓库根目录运行 [构建脚本](../scripts/build-laevateinn.ps1)。Maven 会一起构建三个引擎 JAR。只换同名 SNAPSHOT 后也要重建。
2. 运行 `node scripts/laevateinn-smoke.mjs --headless` 和有桌面时的 `node scripts/laevateinn-smoke.mjs`，检查研究室、对话、书架和恢复。通过 MCP 的 `press` 操作触发 `id=language`，检查 `state.language` 在 `zh-CN` 与 `en` 之间切换，重启后保持。核对两种设置页截图和原生窗口标题。
3. 依赖变动时按[打包说明](../src/laevateinn-math-research/packaging/README.md)核对许可、两平台原生库和安装包文件清单。按[源码附包流程](../src/laevateinn-math-research/packaging/game-sources.md)核对游戏与引擎的锁定提交和四个 JAR。

本仓承接原游戏合集的游戏源码、专属资源和开发历史。原仓基线为 `5a198e2769109e705de87be437640834c695947f`。旧版开发记录中的短提交号来自原仓。私有研究材料、玩家档案和现场交接记录不随公开仓库提供。
