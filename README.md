# 与莱雯婷博士一起的快乐数学研究时光

**Mathematical Days with Dr. Lævateinn** · Windows 和 Linux x64 · [AGPL-3.0-only](LICENSE)

[![Build](https://github.com/cyanpotion/laevateinn-math-research/actions/workflows/build.yml/badge.svg)](https://github.com/cyanpotion/laevateinn-math-research/actions/workflows/build.yml)

在研究室和莱雯婷一起选题、写作、阅读 PDF，或者只聊聊天。可以离线体验书架、手动选题和笔记。联网研究需要自行登录 ChatGPT 并核对授权和用量。

## 下载与运行

从 [GitHub Releases](https://github.com/cyanpotion/laevateinn-math-research/releases) 下载一个与系统匹配的完整游戏压缩包。解压到有写权限的新目录。保留旧版本和论文库，避免覆盖已有档案。

| 平台 | 完整游戏 | 解压后启动 |
| --- | --- | --- |
| Windows x64 | Laevateinn-windows-x64.zip | 双击 `Laevateinn.cmd` |
| Linux x64 | Laevateinn-linux-x64.tar.gz | 在图形桌面运行 `./Laevateinn.sh` |

游戏自带 Eclipse Temurin JDK 25、原版 Codex 0.180.0、字体和运行库。无需单独安装 Java、Codex 或 Python。特定论文的编译、形式化和实验可能需要另行安装 TeX、Lean 或研究工具。详细要求见[游戏说明](src/laevateinn-math-research/README.md)与包内 README.txt。

## 从源码开发

使用 Git、Temurin JDK 25、Node.js 和 Python 3.11+。设置 JAVA_HOME 并将其 bin 目录加入 PATH。

```sh
git clone --recurse-submodules https://github.com/cyanpotion/laevateinn-math-research.git
cd laevateinn-math-research
```

Windows PowerShell 下运行 `./scripts/build-laevateinn.ps1` 做完整游戏测试，随后用 `./scripts/run-laevateinn.ps1 -SkipBuild` 启动。Linux 下用 `bash scripts/run-laevateinn.sh` 构建并启动。开发模式使用独立的玩家目录，避免用真实论文做自动化测试。

[游戏设计](src/laevateinn-math-research/docs/design.md) · [开发交接](src/laevateinn-math-research/docs/handoff.md) · [引擎联调](docs/engine-submodule.md) · [打包与验收](src/laevateinn-math-research/packaging/README.md) · [发布流程](docs/release.md) · [贡献者授权](CLA.md)

Copyright (C) XenoAmess. 游戏自有代码采用 GNU Affero General Public License version 3 only。Cyan Potion 引擎、素材和第三方组件按各自许可提供，详见[发行许可](src/laevateinn-math-research/docs/distribution-license.md)。
