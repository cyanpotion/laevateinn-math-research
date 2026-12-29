# LWJGL 3.4.3 与原生库

本发行包使用 [LWJGL 3.4.3](https://github.com/LWJGL/lwjgl3/releases/tag/3.4.3)。框架许可见 [LICENSE.md](../script/LWJGL3/LICENSE.md)。[依赖表](../dependencies.tsv)按 JAR 列出随包许可和来源。[SOURCES.json](SOURCES.json) 中的路径以发行目录为起点。两个平台各使用 31 个 Java JAR 和 26 个本平台原生 JAR。表中同时列出 Windows 和 Linux 的 SHA-256，便于在两端复核。

- `jars` 的文件来自 [Maven Central](https://repo.maven.apache.org/maven2/org/lwjgl/)。下载路径为 `org/lwjgl/<artifact>/3.4.3/<jar>`，其中 `artifact` 是文件名中 `-3.4.3` 之前的部分。各摘要已与对应的 `.jar.sha256` 核对。
- `notices.common` 对所有 LWJGL 文件适用，其他项按 Maven 构件名对应 Java 及原生 JAR。每个文件的 `sha256` 对应随包原件。来源为头文件摘录时，另列来源行和完整源文件摘要。
- [LWJGL 模块目录](https://github.com/LWJGL/lwjgl3/tree/30fac9b95f99cda97312232be25ba55297bf9951/modules/lwjgl)中的 28 份 `*_license.txt` 均按模块保留。绑定项目的附本和所用库的上游文件可能不同，下面列出补充原件及核查范围。

## 音频与压缩

- 本游戏使用 OpenAL Soft 1.25.2。GNU Library General Public License 第 2 版原文见 [COPYING](openal/COPYING)，具体源码和适用版本见 [OpenAL Soft 声明](openal/NOTICE.md)。相同目录内含 LWJGL-CI 构建提交 `b874cc3` 的完整源码快照、构建脚本和替换动态库的方法。该库与 Codex 语音组件分开提供。
- [LZ4 1.10.0](lz4/lz4-1.10.0-LICENSE.txt) 的版权年份截至 2020 年，LWJGL 绑定目录的附本截至 2016 年。两份原件均保留。[Zstandard 1.5.7](zstd/zstd_license.txt) 的 BSD 许可与 LWJGL 附本逐字节相同，来源表同时列出两个地址。两个版本均按两端库内的版本标记核对。

## 其他绑定

- `lwjgl-assimp` 同时含 Assimp 和 Draco。两端 JAR 内 Assimp 的 `.git` 标识对应 [Assimp 6.0.5](https://github.com/assimp/assimp/tree/392a658f9c271be965271f45e7521a1b80ea4392)，另附其许可。Windows DLL 版本资源写作 6.0.2.0 和提交 [02087824](https://github.com/LWJGL-CI/assimp/commit/02087824e6e7ac4f22e7e5ad0c1a3d2e79f749fa)。该提交的 [CMakeLists.txt](https://github.com/LWJGL-CI/assimp/blob/02087824e6e7ac4f22e7e5ad0c1a3d2e79f749fa/CMakeLists.txt) 标记 6.0.2，另附该树中的 Assimp 和 zlib 许可。两份源码树中的 Draco 版本头均标记 1.5.7，许可与 [Draco 1.5.7 原件](assimp/draco-1.5.7-LICENSE.txt)逐字节一致，另附 AUTHORS。JAR 未为 Draco 单列提交号。Assimp 的构建记录和传递依赖仍需复核。
- [头文件记录](headers.tsv)列出 Nuklear、par 和 stb 原文行号、版本、摘要。Nuklear 4.13.3 项目与头文件的声明年份不同，两份均附。内嵌 ProggyClean 的声明见 [字体来源](../font/ProggyClean-SOURCES.md)。par 保留三份头文件中的 MIT 声明。stb 九份源文件中的许可正文相同，合并为一份。
- JAWT 和 ODBC 在这里仅含 LWJGL Java 绑定，无独立原生 JAR。Java 运行时声明见 `runtime/java/legal/`。模块许可清单不代表所有平台都启用了每个可选后端。
