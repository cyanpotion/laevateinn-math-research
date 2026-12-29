# LWJGL 3.4.3 的 Assimp 与 Draco

两平台的 `lwjgl-assimp` 原生 JAR 都带有 Assimp、Draco 和一份 Assimp 的 `.git` 标识。两个标识相同，但 Windows 与 Linux 的 Assimp 库版本不同。下表依据各库导出的 `aiGetVersionMajor`、`aiGetVersionMinor`、`aiGetVersionPatch`、`aiGetVersionRevision` 的静态返回值。文件与 [LWJGL 发布归档](binaries.tsv)及 [Maven Central 原生 JAR](https://repo.maven.apache.org/maven2/org/lwjgl/lwjgl-assimp/3.4.3/) 比对过，版本核查无需启动游戏。

| 平台 | 库 | 版本 | 修订值 | 许可 |
| --- | --- | --- | --- | --- |
| Windows x64 | `assimp.dll` | 6.0.2 | `0x02087824` | [LWJGL-CI 02087824](assimp-LWJGL-CI-02087824-LICENSE.txt) |
| Linux x64 | `libassimp.so` | 6.0.5 | `0x00000000` | [Assimp 6.0.5](assimp-6.0.5-LICENSE.txt) |

- **Windows** 的文件版本资源为 `6.0.2.0 (Commit 02087824)`，与[对应的源码](https://github.com/LWJGL-CI/assimp/tree/02087824e6e7ac4f22e7e5ad0c1a3d2e79f749fa)及库内版本函数一致。在 Maven Central 的 LWJGL 3.4.0 至 3.4.3 中，四份 `assimp.dll` 的 SHA-256 均为 `18e54a812eebcf1370d945e8d260be52d25b4ff8f63e721c44efa6efc94ac529`。3.4.3 随库的 Git 标识指向 [392a658f](https://github.com/assimp/assimp/commit/392a658f9c271be965271f45e7521a1b80ea4392)，与该 DLL 的版本不符。
- **Linux** 的版本与上述 Git 标识一致。[LWJGL-CI 的发布提交](https://github.com/LWJGL-CI/assimp/commit/34f99dd81d93f2759d57c6c4dbfc85aa40a4b3d9)包含 CI 配置和 zlib 更新。[构建工作流](https://github.com/LWJGL-CI/assimp/blob/34f99dd81d93f2759d57c6c4dbfc85aa40a4b3d9/.github/workflows/lwjgl.yml) 使用 `HEAD~3..HEAD~2` 写入上游标识。库内修订值为零，无法从库本身确认完整构建提交。
- **Draco** 在两份源码树中均标记 1.5.7，许可与 [Draco 1.5.7 原件](draco-1.5.7-LICENSE.txt)逐字节一致，另附 [AUTHORS](draco-1.5.7-AUTHORS.txt)。JAR 未单列 Draco 的 Git 提交。

## 源码树中的其他声明

[来源表](../SOURCES.json)中 `notices.lwjgl-assimp` 按文件列出地址、摘要和摘录行号。[摘录表](../headers.tsv)另列原文件的 Git 对象和 SHA-256。相同原文只保留一份。两个平台都附上两份源码树涉及的声明。构建配置、格式支持和可选功能会影响实际编入的内容。

- Clipper、earcut、OpenDDLParser、Poly2Tri、pugixml、RapidJSON 和 utf8cpp 的原件与内嵌声明见本目录。两个版本的 pugixml 1.15 声明截止年份分别为 [2025](pugixml-02087824-LICENSE.txt) 和 [2026](pugixml-LICENSE.txt)。
- 两端库均含 zlib 1.3.1 的版本标记。随源码的 [LICENSE](zlib-LWJGL-CI-02087824-LICENSE.txt) 截至 2022 年，[zlib.h](zlib-1.3.1-NOTICE.txt) 截至 2024 年。另附 MiniZip、zip、miniz、Open3DGC、stb_image、pstdint、SuperFastHash、libb64 和 PicoModel 的声明。
- `CreateAnimMesh` 的两个源码版本各保留一份声明。[Assimp2Json](assimp2json-NOTICE.txt) 与 [fast_atof](fast_atof-NOTICE.txt) 引用其他许可文件，另附 [Assimp2Json 项目许可](assimp2json-LICENSE.txt) 和 [irrXML 历史许可](irrXML-LICENSE.txt)供查阅。
