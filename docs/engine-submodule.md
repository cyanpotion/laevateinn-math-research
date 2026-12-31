# 游戏与 Cyan Potion 联调

游戏通过 `engine/cyan_potion` 固定 [Cyan Potion](https://github.com/cyanpotion/cyan_potion) 的提交。执行 `git submodule update --init --recursive` 检出对应版本。根 POM 聚合引擎 parent、base、engine-mcp 和本游戏。

两仓都使用 master。需要修改引擎时先在子模块中切换到 master 并快进到 origin/master。联调后先推送引擎，再在游戏仓库验证、提交和推送子模块指针。日常构建跟随记录的提交。其他游戏可以独立选择引擎版本。

本仓承接原游戏合集的游戏源码、专属资源和开发历史。原仓基线为 `5a198e2769109e705de87be437640834c695947f`。旧版开发记录中的短提交号来自原仓。私有研究材料、玩家档案和现场交接记录不随公开仓库提供。
