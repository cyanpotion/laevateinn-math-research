# 游戏与 Cyan Potion 源码附包

Windows 和 Linux x64 共用 `Laevateinn-game-sources.zip`。请从同一发布页或离线介质取得根目录的 `SHA256SUMS`、`SOURCE-MATERIALS.md` 和 ZIP。先用 `Get-FileHash -Algorithm SHA256 .\Laevateinn-game-sources.zip` 对照可信的根清单，再在独立短路径中解压。无需访问游戏或引擎的 Git 仓库。

## 使用源码

包内根目录 `README.md` 记录游戏与引擎的完整提交及相应仓库链接。`RUNTIME.sha256` 记录两平台共用的游戏、引擎 base、i18n 和 engine-mcp 四个 JAR 的 SHA-256，路径相对各自平台根目录。早期版本按锁定的引擎提交保留三个 JAR 的清单。

按交付说明中的游戏提交核对许可。切换到 AGPL-3.0-only 的版本在源码包根目录 `LICENSE` 中保留完整许可，游戏版权声明位于 `src/laevateinn-math-research/src/main/resources/META-INF/NOTICE`。这两份原件分别进入游戏 JAR 的 `META-INF/LICENSE` 和 `META-INF/NOTICE`。Cyan Potion 引擎及第三方组件保留各自许可。较早的 GPL-3.0-or-later 版本按当时的提交保留原有许可与文件布局。

在 Windows x64 上将 `JAVA_HOME` 和 `PATH` 设为同版 Eclipse Temurin JDK 25，在解压目录执行下列 PowerShell 命令。Maven Wrapper 首次运行需要下载 Maven 及依赖。使用已备齐的本机缓存时可以设置 `$env:MAVEN_ARGS = '-o'` 离线构建。

```powershell
.\scripts\build-laevateinn.ps1 -SkipTests
if ($LASTEXITCODE) { throw 'Maven build failed' }
py -3 -I -B -X utf8 .\verify_rebuild.py
if ($LASTEXITCODE) { throw 'Rebuilt JAR mismatch' }
```

根 `pom.xml` 只聚合引擎 parent、i18n、base、engine-mcp 和本游戏五个模块。游戏成品及运行类路径写入 `src/laevateinn-math-research/target/`，引擎成品分别写入 `engine/cyan_potion/src/base/target/`、`engine/cyan_potion/src/i18n/target/` 和 `engine/cyan_potion/src/engine-mcp/target/`。

脚本先比较四个 Maven JAR。部分候选的游戏主程序采用单独的编译与封装步骤。遇到游戏 JAR 摘要不同时，脚本在临时目录用 Temurin 25.0.5.1+2 的 `javac --release 25 -proc:none -encoding UTF-8 -g -parameters` 及 Maven 提供的运行类路径重建。它按候选顺序封装字节码与资源，比对完整 JAR 的摘要，随后删除临时副本。若仍有差异，请核对提交号、编译器和压缩库版本。修改源码后可直接构建，原件摘要只用于复核未改动的版本。

打包入口为 `scripts/package-laevateinn.ps1`，另需准备对应的运行时、字体、Codex 和第三方组件，详见[打包说明](README.md)。游戏、引擎与各组件分别保留原有许可和声明。包内提供素材及[来源记录](../docs/asset-provenance.md)。独立附包不含其他游戏、Java 测试、玩家目录、开发机类路径或第三方运行时。

## 从发行提交生成附包

在制作发行版的仓库根目录，先按[交付步骤](README.md#交付两平台的源码附包)准备同一发布批次的 `windows/`、`linux/`、各自的 `SHA256SUMS` 和根目录的 `SOURCE-MATERIALS.md`。其中需要单独一行 `游戏提交 <游戏提交>，引擎提交 <引擎提交>。`，两个占位符分别替换为实际的 40 位小写十六进制提交号。以下命令沿用交付步骤设置的 `$commit`、`$root` 和 `$packaging`。

```powershell
$zip = Join-Path $root 'Laevateinn-game-sources.zip'
# 首次生成
py -3 -I -B -X utf8 "$packaging\game_sources.py" bundle --commit $commit --release-root $root --output $zip
if ($LASTEXITCODE) { throw 'Game source kit failed' }
# 复核已有 ZIP
py -3 -I -B -X utf8 "$packaging\game_sources.py" verify --commit $commit --release-root $root --archive $zip
if ($LASTEXITCODE) { throw 'Game source kit mismatch' }
```

制作和复核均使用本机 Git 对象。工具按游戏提交读取 `engine/cyan_potion` 子模块指针，核对交付说明、两端三份 JAR 及平台清单，按指定范围导出已提交文件。它保留 Git 文件模式，固定 ZIP 顺序和时间戳，拒绝符号链接及已存在的输出路径。复核时用相同版本的工具重新生成 ZIP 并比较整包摘要。此过程不会编译程序或启动游戏。发行前请另在全新解压目录按上一节验证源码确能重建对应的程序。

工具同时核对同版游戏 POM 中的许可标识及根目录引用，并逐字节比对 JAR 中的 POM、许可和适用的版权声明。AGPL 版根 `LICENSE` 使用 LF 换行，SHA-256 为 `0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0`。版本或文件不一致时，先检查交付提交及实际构建目录，再重新制作配套文件。

## 旧版 GPL 候选复核记录

在 Windows x64 上用游戏 `02e70306e6aee590d885966e0d5ae72a2949a76c`、引擎 `9783f190cf400a636a5008352516daef89e48215` 的本地 Git 对象复核，使用 Temurin 25.0.5.1+2、Maven 3.10.2、Python 3.13.2 和 zlib 1.3.1。该次验证使用两份平台清单和各自指向的三个 JAR，未启动游戏。附包共 1,000 项、57,191,536 字节，生成和离线复算均得 `3864ed8709eb3fb296257ca95084b7bac7a613492aeee10f1b7336ce1549c873`。独立目录离线构建成功，两个引擎 JAR 经 Maven 重建、游戏 JAR 经单独编译和封装后，均与两端原件的摘要一致。

| 候选文件 | SHA-256 |
| --- | --- |
| `app/laevateinn.jar` | `89f33db21d82c40973e0fe37bab4679ff023baeca89fa70bb7e981d6b33a14d5` |
| `lib/base-0.167.3-SNAPSHOT.jar` | `c94736ed6c20d0ee2925ee7ada209a2a1a89bf03592bd0c192233eb6234369c2` |
| `lib/engine-mcp-0.167.3-SNAPSHOT.jar` | `a3c0aa903e5ef1f68ee08f187f8a8a4d260f354b24d90faaafdfe8b00dc41fd8` |
