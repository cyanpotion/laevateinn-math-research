# LWJGL 3.4.3 与原生库

本发行包使用 [LWJGL 3.4.3](https://github.com/LWJGL/lwjgl3/releases/tag/3.4.3)。框架许可见 [LICENSE.md](../script/LWJGL3/LICENSE.md)。[依赖表](../dependencies.tsv)按 JAR 列出随包许可和来源。[SOURCES.json](SOURCES.json) 中的路径以发行目录为起点。两个平台各使用 31 个 Java JAR 和 26 个本平台原生 JAR。表中同时列出 Windows 和 Linux 的 SHA-256，便于在两端复核。

- `jars` 的文件来自 [Maven Central](https://repo.maven.apache.org/maven2/org/lwjgl/)。下载路径为 `org/lwjgl/<artifact>/3.4.3/<jar>`，其中 `artifact` 是文件名中 `-3.4.3` 之前的部分。各摘要已与对应的 `.jar.sha256` 核对。
- `notices.common` 对所有 LWJGL 文件适用，其他项按 Maven 构件名对应 Java 及原生 JAR。每个文件的 `sha256` 对应随包原件。来源为头文件摘录时，另列来源行和完整源文件摘要。
- [LWJGL 模块目录](https://github.com/LWJGL/lwjgl3/tree/30fac9b95f99cda97312232be25ba55297bf9951/modules/lwjgl)中的 28 份 `*_license.txt` 均按模块保留。绑定项目的附本和所用库的上游文件可能不同，下面列出补充原件及核查范围。

## 音频与压缩

- 本游戏使用 OpenAL Soft 1.25.2。GNU Library General Public License 第 2 版原文见 [COPYING](openal/COPYING)，具体源码和适用版本见 [OpenAL Soft 声明](openal/NOTICE.md)。相同目录内含 LWJGL-CI 构建提交 `b874cc3` 的完整源码快照、构建脚本和替换动态库的方法。该库与 Codex 语音组件分开提供。
- [LZ4 1.10.0](lz4/lz4-1.10.0-LICENSE.txt) 的版权年份截至 2020 年，LWJGL 绑定目录的附本截至 2016 年。两份原件均保留。[Zstandard 1.5.7](zstd/zstd_license.txt) 的 BSD 许可与 LWJGL 附本逐字节相同，来源表同时列出两个地址。两个版本均按两端库内的版本标记核对。

## 其他绑定

- `lwjgl-assimp` 的 Windows x64 原生库为 Assimp 6.0.2，Linux x64 为 6.0.5。两者随附的 Git 标识相同，Windows DLL 的实际版本与标识不符。版本依据、Draco 和传递依赖声明见 [Assimp 来源说明](assimp/NOTICE.md)。
- [头文件记录](headers.tsv)列出 Assimp 相关代码、Nuklear、par 和 stb 原文行号、版本、摘要。Nuklear 4.13.3 项目与头文件的声明年份不同，两份均附。内嵌 ProggyClean 的声明见 [字体来源](../font/ProggyClean-SOURCES.md)。par 保留三份头文件中的 MIT 声明。stb 九份源文件中的许可正文相同，合并为一份。
- JAWT 和 ODBC 在这里仅含 LWJGL Java 绑定，无独立原生 JAR。Java 运行时声明见 `runtime/java/legal/`。模块许可清单不代表所有平台都启用了每个可选后端。
