# 从本机文件创建发行目录

[首版范围与验收平台](../docs/release-scope.md) · [桌面使用说明](../docs/desktop.md)

在 Windows 仓库根目录运行。打包需要 Python 3.11 或更新版本及 `py` 启动器。先备好同一次构建的游戏和引擎 jar、运行时依赖及许可、干净的 Temurin 25 x64 运行时。**正式发行目录必须包含原版 Codex 0.180.0。** 从[官方发行页](https://github.com/openai/codex/releases/tag/rust-v0.180.0)取得目标平台的原始压缩包，按实际存放位置调整下方示例。打包阶段不运行 Maven，不下载依赖，也不会启动游戏或 Codex。

0.1.2 起必须预先准备 [Git 和 TinyTeX](tool-sources.md)。在 Windows 安装 7-Zip 并将 7z 放入 PATH。按目标平台各运行一次下列命令，把 windows 换为 linux 可准备 Linux 输入。默认目录位于 Z 盘，没有 Z 盘时用游戏模块 target 下的 runtimes，或传入 -ToolsDir。打包只解压经过校验的文件，不运行安装器。工具版本变动时同步核对 prepare_tools.py 的输入、文件清单、verify-inventory.mjs 的固定摘要和来源记录。

    py -3 -I -B -X utf8 src/laevateinn-math-research/packaging/prepare_tools.py windows Z:\cyan_potion\runtimes\laevateinn-toolchain --download

两个平台均需准备 [LWJGL-CI 的 OpenAL Soft 源码快照](https://codeload.github.com/LWJGL-CI/openal-soft/tar.gz/b874cc37a1ea0c094e7d369d892d37d2cda29239)，本地文件名为 `OpenAL-Soft-1.25.2-LWJGL-b874cc3-sources.tar.gz`。可放入 `runtimes\openal-soft-1.25.2` 缓存，或通过 `-OpenALSources` 指定其他位置。下载和核验在打包前完成，原件为 1,409,699 字节，SHA-256 为 `85435a0804ed6c27ef3dcb5064944749087c592641f2296a48997bee66dfa9ac`。打包只读取本地原件，不解压。归档和[许可、构建及替换说明](licenses/lwjgl/openal/NOTICE.md)放在发行目录的 `licenses/lwjgl/openal/` 下。缺失或内容改变时停止。

两平台共用上述归档和 [Adobe 思源黑体简体中文 Normal 2.000R](licenses/font/source-han-sans/SOURCES.md)。首次打包前执行以下准备命令。各命令先核对缓存，缺少缓存时才下载对应的固定版本。已有原件时，可在相应准备命令后加 `--source '本地文件路径'` 离线写入缓存。

```powershell
py -3 -I -B -X utf8 .\src\laevateinn-math-research\packaging\prepare_font.py
py -3 -I -B -X utf8 .\src\laevateinn-math-research\packaging\prepare_openal.py
```

也可跳过准备步骤，直接把本地原件路径传给打包命令的 `-SourceHanFont` 和 `-OpenALSources`。缓存损坏时保留原文件并报错。以下示例使用已准备好的缓存。

```powershell
.\scripts\package-laevateinn.ps1 -Platform windows `
    -JreDir 'Z:\cyan_potion\runtimes\OpenJDK25U-jdk_x64_windows_hotspot_25.0.5.1_2.zip' `
    -CodexArchive 'Z:\cyan_potion\runtimes\codex-0.180.0\codex-package-x86_64-pc-windows-msvc.tar.gz'
```

默认在 `Z:\cyan_potion` 下保存打包产物。没有 Z 盘时，脚本改用仓库内的 `src\laevateinn-math-research\target`。Windows 成品放在这个目录下的 `releases\Laevateinn-windows-x64`，Linux 成品放在 `releases\Laevateinn-linux-x64`。**独立玩家包可解压到其他位置，启动时不依赖 Z 盘。**

打包临时目录默认为同一主目录下的 `tmp\laevateinn-package`。指定过专用目录时，脚本依次检查 `TEMP`、`TMP`、`TMPDIR`，沿用第一个位于当前仓库或任一盘符根目录的 `cyan_potion` 下的子目录。脚本在输出位置的同一卷暂存成品，校验后才发布。缺件或目标已存在时会停止，保留原有文件。请使用干净可信的安装介质与构建输入。

| 参数 | 用途 |
| --- | --- |
| `-OutputDir` | 可选。显式指定当前仓库或任一盘符根目录的 `cyan_potion` 下的新目录，如 `Z:\cyan_potion\releases\Laevateinn-test`。 |
| `-GameJar` | 默认为本模块 `target` 下唯一的游戏 jar。指定时可使用另一份预构建成品。 |
| `-ClassPathFile` | 默认为本模块 `target/runtime-classpath.txt`，内容为 Windows 上用分号分隔的绝对路径。保留 Maven 仓库目录结构和下文所列的同版源码包。 |
| `-JreDir` | 正式版传入官方 Temurin JDK 25.0.5.1+2 x64 原始压缩文件路径。开发测试可以传本地运行时目录。 |
| `-CodexArchive` | 必填。对应 Python 参数 `--codex-archive`。脚本按[安装器](../tools/install_codex.py)记录核对目标平台的压缩包和原版程序，缺失或校验失败时停止。 |
| `-SourceHanFont` | 可选。对应 Python 参数 `--source-han-font`。默认读取上述主目录下的 `runtimes\source-han-sans-2.000R\SourceHanSansSC-Normal.otf`。 |
| `-OpenALSources` | 可选。对应 Python 参数 `--openal-sources`。默认从上述主目录下的 `runtimes\openal-soft-1.25.2` 读取上文所列源码归档。 |

源码版或需要修复缺失组件的安装仍可按[安装说明](../docs/getting-started.md)手动补装。打包脚本只接受本机原始压缩包，不复制已有安装目录或登录数据。

## 双语词典和书架登录

将同名的功能词典分别放在 `resources/i18n/en/` 与 `resources/i18n/zh-CN/`，例如 `capabilities.json`。文件名以英文字母或数字开头，其余可用英文字母、数字、下划线或连字符，扩展名为 `.json`。词典使用 UTF-8 编码，键和值都是字符串，同一语言内的键不可重复。保留 `game.json` 和 `forms.json`。打包脚本自动收录成对的词典，核对中英文键集合。两平台验收脚本依据当前检出目录要求全部词典，源码附包另按发行提交逐一核对两平台的词典与语言清单原件。

书架登录可选用 `src/main/resources/itch-oauth-client-id.txt`，文件中只填 itch.io 分配的公开客户端 ID。不要写入密钥或登录令牌。打包时核对游戏 JAR 与源码中的这份文件。未注册时可省略文件或留空，玩家仍可离线阅读本地图书。

## 准备依赖源码和许可

两平台读取使用 `JBIG2Decode` 的扫描 PDF 时共用 `org.apache.pdfbox:jbig2-imageio:3.0.3`。更新依赖后需重新生成 `target/runtime-classpath.txt`，检查其中含有 `jbig2-imageio-3.0.3.jar`。保留完整 JAR，打包脚本会核对 ImageIO 服务注册、读取器类及文件摘要。许可与声明保存在 JAR 的 `META-INF/LICENSE` 和 `META-INF/NOTICE`，由 `licenses/dependencies.tsv` 索引。

打包时只修改暂存副本里的默认字体路径，保留工作区设置和引擎原件。两平台的发行目录都附带官方 OTF 及 `licenses/font/source-han-sans/` 下的许可和来源。打包和发行验收都会核对字体路径、原件及许可摘要。发行包无需引擎仓库中的 TTC 文件。

[来源表](licenses/dependencies/SOURCES.tsv)列出了 11 个需要另附许可的 Java 依赖。请先按表中 `source_url` 准备同版 `-sources.jar`，放在本地 Maven 仓库相应运行库旁边。例如，`commonx-0.13.1.jar` 旁应有 `commonx-0.13.1-sources.jar`。源码包无需加入 `runtime-classpath.txt`。

Markdown 解析使用 CommonMark 0.24.0 及同版表格、删除线、自动链接和任务列表扩展。五个 JAR 均保留 `META-INF/LICENSE.txt`，另附[项目根许可和来源](supplemental-licenses/commonmark/PROVENANCE.txt)。自动链接还需 `org.nibor.autolink:autolink:0.11.0`，请将 `autolink-0.11.0-sources.jar` 放在运行库旁边。两平台运行时类路径应包含上述六个二进制 JAR。

二维码使用 `com.google.zxing:core:3.5.1`。更新依赖后重新生成 `target/runtime-classpath.txt` 并确认包含 `core-3.5.1.jar`。两平台将 `core-3.5.1-sources.jar` 和[上游声明与许可](licenses/dependencies/zxing-core-LICENSE.txt)放在 `licenses/dependencies/`，运行时只加载完整的 Core 二进制 JAR。

发行设置为 `runWithSteam=0`，引擎启动仍需加载客户端回调接口。请准备 Maven 原件 `steamworks4j-1.10.0.jar` 和 `steamworks4j-1.10.0-sources.jar`。打包脚本核对原件后，仅将客户端 Java 类写入 `steamworks4j-1.10.0-java.jar`，保留 MIT 声明和原源码包，排除 Steam 原生库、服务器包及其源码包。两平台的清单验收会核对精简包的固定摘要和许可索引。

打包时逐一检查运行库与源码包的 SHA-256，附上[许可和来源说明](licenses/dependencies/SOURCES.md)，并补上 commonx 源码包缺少的两个 Java 9 变体。文件放在发行目录的 `licenses/dependencies/`，不加入游戏类路径。缺少文件、版本或摘要不符时停止。升级依赖时同步复核上游许可、源码和来源表。

## Linux 发行目录

```powershell
.\scripts\package-laevateinn.ps1 -Platform linux `
    -JreDir 'Z:\cyan_potion\runtimes\OpenJDK25U-jdk_x64_linux_hotspot_25.0.5.1_2.tar.gz' `
    -CodexArchive 'Z:\cyan_potion\runtimes\codex-0.180.0\codex-package-x86_64-unknown-linux-musl.tar.gz'
```

提前在本地 Maven 仓库的相同版本目录准备 `natives-linux` 分类的 LWJGL jar。脚本按目标平台选择原生库，缺少对应文件时停止。复制运行时请保留其目录结构、模块许可及版权声明。Windows 文件系统可能无法保留 Linux 可执行权限，传输后按发行目录内 `README.txt` 恢复权限，在发行目录执行 `bash Laevateinn.sh`。**未在 Linux 测试验收。**

## 交付两平台的源码附包

将同一版本的两份干净发行目录分别放在交付根目录的 `windows` 和 `linux` 下。在根目录按以下说明准备四份独立的 ZIP，保留文件名。已有同版附包时也可直接核验复用。打包器不会另行下载或代发这些文件。

- [游戏与引擎源码](game-sources.md)对应本次发布的游戏提交及其引擎子模块指针。将 `Laevateinn-game-sources.zip` 放在玩家可直接取得的同版下载位置，不能只给出私有仓库链接。
- [Temurin 源码与构建脚本](temurin-sources.md)供两个平台共用，包含两端的 `runtime/java/release` 原件。
- [Codex 语音库源码](codex-sources.md)供两个平台共用。另请核查 Windows CRT 的分发条件。
- [Codex bwrap 源码与重链接材料](bwrap-sources.md)仅用于 Linux。

以下命令在构建此版本的游戏仓库根目录运行，使用本地已有的 Git 对象。首次制作时在外层目录中放好两端成品和上述三份第三方附包。按实际构建提交设置 `$commit`，验证已有发行物时不要改写原[交付说明](SOURCE-MATERIALS.md)或重新制作游戏源码包。先核验两平台目录，再离线核验游戏 JAR 一致性、Temurin 版本记录、两端的 Codex 语音库及来源、Linux bwrap 与两端随包的 OpenAL Soft 源码归档。脚本不会启动游戏、解压到发行目录或覆盖清单。

```powershell
$packaging = '.\src\laevateinn-math-research\packaging'
$root = 'Z:\cyan_potion\releases\Laevateinn-test'
$commit = git rev-parse --verify HEAD
if ($LASTEXITCODE) { throw 'Game commit' }
$engine = git rev-parse --verify "$($commit):engine/cyan_potion"
if ($LASTEXITCODE) { throw 'Engine commit' }
# 仅首次制作执行以下五行
$note = Join-Path $root 'SOURCE-MATERIALS.md'
if (Test-Path -LiteralPath $note) { throw 'Source note already exists' }
[IO.File]::WriteAllText($note, [IO.File]::ReadAllText("$packaging\SOURCE-MATERIALS.md") + "`n游戏提交 $($commit)，引擎提交 $($engine)。`n", [Text.UTF8Encoding]::new($false))
py -3 -I -B -X utf8 "$packaging\game_sources.py" bundle --commit $commit --release-root $root --output "$root\Laevateinn-game-sources.zip"
if ($LASTEXITCODE) { throw 'Game source kit' }
node "$packaging\verify-inventory.mjs" windows "$root\windows"
if ($LASTEXITCODE) { throw 'Windows inventory' }
node "$packaging\verify-inventory.mjs" linux "$root\linux"
if ($LASTEXITCODE) { throw 'Linux inventory' }
$sums = py -3 -I -B -X utf8 "$packaging\verify_source_kits.py" --release-root $root --commit $commit
if ($LASTEXITCODE) { throw 'Source kits' }
$sums | Out-File -LiteralPath "$root\SHA256SUMS" -Encoding ascii -NoClobber
```

根清单记录说明文件、四份 ZIP 和两份平台清单的摘要。已有根清单时，用 `Compare-Object (Get-Content -LiteralPath "$root\SHA256SUMS") $sums -CaseSensitive` 替代最后一行，输出应为空。仅检查分散存放的第三方材料时，将 `--release-root $root --commit $commit` 换成 `--windows $windows --linux $linux --sources $sources`，分别传入两平台目录和三份 ZIP 的共同目录。此模式仅输出三份第三方 ZIP 的摘要，不能用来核对完整的发行根清单。

将根清单、交付说明和对应 ZIP 与两平台包放在同一发布页或离线介质，逐个验证可下载、可核验。内部文件核对无法确认收件人的可访问性、库的重新构建能力或适用的分发条件。

## Windows 验证

在专用 PowerShell 窗口中设置测试目录。使用自选发行目录时，将 `$release` 改为实际路径。先运行离线打包、启动参数和清单测试。

```powershell
$packaging = '.\src\laevateinn-math-research\packaging'
$base = if (Test-Path -LiteralPath 'Z:\') { 'Z:\cyan_potion' } else {
    Join-Path $PWD 'src\laevateinn-math-research\target'
}
$release = Join-Path $base 'releases\Laevateinn-windows-x64'
$env:TEMP = $env:TMP = $env:TMPDIR = Join-Path $base 'tmp\laevateinn-package'
[void][IO.Directory]::CreateDirectory($env:TEMP)
$env:JAVA_TOOL_OPTIONS = ("$env:JAVA_TOOL_OPTIONS " + '"-Djava.io.tmpdir=' + $env:TEMP + '"').Trim()
py -3 -I -B -X utf8 "$packaging\test_package.py" -v
py -3 -I -B -X utf8 "$packaging\test_dependency_licenses.py" -v
py -3 -I -B -X utf8 "$packaging\test_verify_source_kits.py" -v
py -3 -I -B -X utf8 "$packaging\test_launch.py" -v LaunchTest
node --test --test-concurrency=1 "$packaging\test_verify_inventory.mjs" "$packaging\test_verify_cleanup.mjs" "$packaging\test_verify_paper_command.mjs"
```

打包完成后，在同一窗口中分别运行真实窗口和无窗口验证。

```powershell
node "$packaging\verify-windows.mjs" $release
node "$packaging\verify-windows.mjs" $release --headless
```

验证脚本使用 Node.js 和仓库的引擎 MCP 客户端。在测试目录内按 `SHA256SUMS` 校验并另存一份启动文件，只运行该副本。它从其他工作目录启动 `Laevateinn.cmd`，使用含中文、空格和 `æ` 的独立安装路径与测试档案，离线手录一道题并保存第一版，打开本步规范，检查事件、截图与存档。查看 `rules.png` 中规则包的就绪提示。加 `--headless` 时使用英文安装目录，验证无窗口启动路径。

每种模式用同一份隔离档案启动两次。第二次通过 F3 进入书架，再从原题卡打开论文。核对版数、步骤和权限，确保未新增论文或自动发起委托。

验收结束后，脚本按本次复制记录逐项回收身份和摘要均未变化的发行文件，保留清单、截图、论文和档案。每次启动只在验证或退出失败时保存引擎日志。排查正常退出时，可在该命令的环境中设置 `LAEVATEINN_KEEP_LOGS=1`。进程退出未确认时会保留副本。临时排查可加 `--keep-copy`，排查完毕后请核对并回收。

### Windows 离线升级与回滚

在上述测试环境中，将 `$oldRelease` 和 `$release` 分别指向未游玩、可信、游戏 JAR 不同的旧版和新版 Windows 发行目录。只有旧端可使用已核验的 `0ecdfafdd`、`61d8bbdc2`、`f4972d7ce` 或 `66489587d` 原始 Windows 清单，摘要须完全相同。其他旧端和全部新端均按当前规则核验。临时目录应位于两份发行目录之外，并能同时容纳两份副本。

0.1.2 升级时只允许旧端使用已核对的原版 Windows 清单。该版自带双语界面，尚无独立的表单词典。新端和其他清单必须同时包含简体中文与英语的 `forms.json`。聊天历史出现恢复草稿后，回退到 0.1.2 前请还原升级前的档案备份。

从 0.1.2 至 0.3.0 升级时，只有旧端的原版 Windows 清单可省略后来加入的功能词典。重写清单或缺失文件会使验证失败。

```powershell
node "$packaging\verify-upgrade.mjs" $oldRelease $release
```

脚本从各自副本的 `Laevateinn.cmd` 启动，另建测试档案和自选论文库。旧包保存两版合成稿，锁住该篇的 Git 分支后检查新包提交失败的现场。分别用旧包直接重开、还原完整备份，再正常升级保存第三版，最后用两个包分别重读。运行目录内的 `result.json` 记录包清单、游戏 JAR、合成论文提交、TeX、PDF 和阅读截图的摘要。

2026 年 12 月 29 日从 `0ecdfafdd` 升至 `61d8bbdc2`，Windows x64 无窗口下完成 8 次冷启动、70 条 MCP 事件和 16 张阅读截图核对。提交失败后第三稿保留在暂存区，旧包两种回退均能读到第二版 `39dc02f323`。正常升级只增加一次提交 `c38ef100c9`，前两版 TeX 和 PDF 的摘要均未改变，两个包都能重读第三版。阅读页显示纯文本预览。本次未验证真实窗口、默认论文库搬迁或断电恢复。

## 交付前核对

用 `node "$packaging\verify-inventory.mjs" windows $release` 校验 Windows 目录，Linux 目录使用平台参数 `linux`。清单检查要求 Windows 的 `jli.dll`、Linux 的 `libjli.so` 和 `libjava.so`、Linux 权限恢复说明中的八个程序，以及两平台各七份 Codex 语音许可均存在且非空。打包和清单检查同时排除混入 Java 运行时的常见 Python 动态库与脚本。公开规范中的四份 Python 文件作为资料保留。

- `runtime/codex/0.180.0/` 随包提供原版程序、辅助程序和资源。清单核对 Windows 的 46 个文件和 Linux 的 44 个文件，其中 Linux 语音运行时含 19 个共享库和 7 个 GStreamer 插件。两个平台共用的游戏 JAR 必须完整保留[两份主程序摘要](../src/main/resources/codex-0.180.0.properties)。Windows 验收在启动游戏前另核对主程序固定摘要和 `codex.exe --version` 输出。
- `app/classpath.args` 使用有序相对路径，`lib/` 存放对应依赖。引擎启动需要 `settings/` 中的窗口设置、`resources/` 中的文字、图标与着色器和引擎字体。
- 游戏 jar 必须包含三张研究室插画、序章和五段配乐与一段暮钟音效，六个音频文件均为双声道 16 位 PCM。自动化不验证扬声器播放效果。
- 十套题卡皮肤各保留一张横排六格的 1344×278 图集，并配一张同名的 F 废牌 `art/topic-cards/discard/<key>.png`。废牌为 224×278 的非隔行 RGBA 图。打包时逐张核对文件名、PNG 签名、IHDR 和头部校验码。
- 按 `LICENSE`、`licenses/dependencies.tsv`、Java 的 `release`、`NOTICE` 及 `legal/` 核对来源和随附声明。Windows 验收检查每个运行库是否列入许可索引、索引引用的外部文件是否在清单内。正式分发前仍须复核原生库的再发行条件和第三方源码交付，尤其是 Temurin 和 Codex 随附组件。
- 只分发尚未游玩、核对过摘要的发行目录。个人档案、旧安装、桌面设置、日志、论文及研究经验均不作为打包输入。维护公开规范时，先审查具体文件再增补白名单。

### LWJGL 许可和来源

两平台各有 57 个 LWJGL 3.4.3 JAR，含 26 个平台原生 JAR。打包和验收分别按仓库中的[固定来源表](licenses/lwjgl/SOURCES.json)核对运行库、许可原文、源码归档及依赖表。升级库时，复核 [Maven Central 摘要及模块许可](licenses/lwjgl/SOURCES.md)，同步更新来源表和 `package.py`、`verify-inventory.mjs` 中的来源表摘要。保留原件字节，两份 pugixml 许可使用上游 CRLF，其他文件按本目录的 `.gitattributes` 处理。

旧候选需按本版来源表重新打包。两平台 [Assimp 版本](licenses/lwjgl/assimp/NOTICE.md) 不同，Windows 随库 Git 标识和 DLL 不符，Linux 库内修订值为零。上游升级时按实际版本复核传递依赖声明。

[OpenAL Soft](licenses/lwjgl/openal/NOTICE.md) 已用 Windows 本机工具离线编译原始源码并独立验证 LWJGL 加载和恢复。公开发行前仍需按[许可](licenses/lwjgl/openal/COPYING)复核链接及源码交付，在 Linux 验证构建和替换，并分别验证实际修改后的库与游戏音频输出。
