# Git 与 pdfLaTeX 来源

各工具作为独立程序由游戏调用。以下链接提供原版组件、上游源码和构建资料。原始下载和展开清单的 SHA-256 固定在对应版本的 [prepare_tools.py](https://github.com/cyanpotion/laevateinn-math-research/blob/v0.1.2/src/laevateinn-math-research/packaging/prepare_tools.py)。版本包附有许可证及安装文件校验清单。

- Windows x64 使用 [Git for Windows v2.56.1.windows.2 的 MinGit](https://github.com/git-for-windows/git/releases/tag/v2.56.1.windows.2)。[Git 源码](https://github.com/git-for-windows/git/tree/v2.56.1.windows.2)、[构建与组件清单](https://github.com/git-for-windows/build-extra)、[额外组件源码](https://github.com/git-for-windows/git-sdk-64)。保留 runtime/git/LICENSE.txt 及发行包内依赖声明。
- Linux x64 使用 Debian git 2.39.5-0+deb12u3 的 usr/bin/git。仅随附执行本机版本管理所需的主程序和 copyright，见 runtime/git/COPYING。系统需要 glibc、zlib 和 PCRE2 8-bit。[源码描述](https://deb.debian.org/debian/pool/main/g/git/git_2.39.5-0+deb12u3.dsc)、[Git 源码](https://deb.debian.org/debian/pool/main/g/git/git_2.39.5.orig.tar.xz)、[Debian 补丁及构建规则](https://deb.debian.org/debian/pool/main/g/git/git_2.39.5-0+deb12u3.debian.tar.xz)。
- [TinyTeX-1 v2027.01](https://github.com/rstudio/tinytex-releases/releases/tag/v2027.01) 提供 TeX Live 2026 的 pdfTeX、格式、字体和宏包子集。保留 runtime/texlive/LICENSE.TL、LICENSE.CTAN 及 tlpkg/texlive.tlpdb 上游目录，实际收录文件见 SHA256SUMS。Linux 的 pdftex 按入口名称 pdflatex 分发。未包含包管理器。[TeX Live 源码与构建](https://tug.org/texlive/build.html)、[年度源码归档](https://tug.org/historic/systems/texlive/)、[宏包与单项许可](https://ctan.org/pkg)、[TinyTeX 构建脚本](https://github.com/rstudio/tinytex-releases/tree/v2027.01)。

如需查找特定组件的对应源码，请在 [项目 Issues](https://github.com/cyanpotion/laevateinn-math-research/issues) 提供版本、平台及相对文件名。
