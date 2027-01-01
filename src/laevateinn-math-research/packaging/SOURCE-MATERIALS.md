# Lævateinn 平台包与源码材料

先按根目录的 `SHA256SUMS` 核对本页、四份源码 ZIP 和两份平台清单。再按 [Windows 清单](windows/SHA256SUMS)或 [Linux 清单](linux/SHA256SUMS)核对对应目录。启动和版本说明见 [Windows README](windows/README.txt) 和 [Linux README](linux/README.txt)。

## 同一发布页或离线介质上的独立下载

| 源码附包 | 平台 | 包内材料 |
| --- | --- | --- |
| [Laevateinn-game-sources.zip](Laevateinn-game-sources.zip) | Windows 和 Linux x64 | 对应版本的游戏与引擎源码、构建脚本、许可及游戏和引擎 JAR 的重建说明。见包内 `README.md`，使用此下载无需访问开发仓库。 |
| [Temurin-25.0.5.1+2-sources.zip](Temurin-25.0.5.1+2-sources.zip) | Windows 和 Linux x64 | OpenJDK 源码、构建脚本、两份 `release`、上游元数据和摘要，来源见 `ORIGINS.txt`。 |
| [codex-0.180.0-voice-sources.zip](codex-0.180.0-voice-sources.zip) | Windows 和 Linux x64 | 九份原生语音库源码、部分构建脚本、声明和来源表，见 `README.md` 和 `third_party/voice/sources.json`。未收录完整的 Codex 宿主、平台 SDK、Microsoft CRT、Meson 和 Ninja。 |
| [codex-0.180.0-bwrap-sources.zip](codex-0.180.0-bwrap-sources.zip) | Linux x64 | Codex 的 bwrap 入口及构建脚本、bubblewrap、libcap 和五个 Rust 依赖。来源与运行文件摘要见 `SOURCES.tsv` 和 `RUNTIME.sha256`。按 `README.md` 使用 `relink.sh`，生成的程序不会自动切换到游戏中。 |

四份 ZIP 均可单独保存，无需解压到游戏目录。仅取得平台包时，请在取得同版游戏的位置查找配套文件。若缺件或摘要不符，请向提供方索取同批材料。

## 各平台包内的材料

以下路径以对应平台目录为起点。试验替换库前请退出游戏，保留原件，在独立副本中操作。变更版的文件摘要会与原件不同。

- 游戏和引擎的许可分别见 `LICENSE` 和 `licenses/cyan_potion/`。`licenses/dependencies.tsv` 列出运行库与许可位置，部分 Java 依赖另附源码，见 `licenses/dependencies/SOURCES.md`。
- LWJGL 原生库见 `licenses/lwjgl/SOURCES.md`。游戏音频使用 OpenAL Soft，配套源码归档在 `licenses/lwjgl/openal/` 内。按同目录 `NOTICE.md` 构建并指定替换库的绝对路径，核对实际加载的路径。关闭本次临时环境，重新按原方式启动即可恢复默认库。
- Java 版本与声明见 `runtime/java/release`、`runtime/java/NOTICE` 和 `runtime/java/legal/`。字体材料见 `licenses/font/`。
- Codex 声明与上游来源见 `licenses/codex/`。语音组件独立于游戏音频，见 `runtime/codex/0.180.0/codex-resources/voice/` 下的 `NOTICE.md`、`manifest.json` 和 `runtime.json`。替换试验需使用同平台、架构和接口的库，保留相对路径和文件名。修改后的语音库能否加载尚未验证。
