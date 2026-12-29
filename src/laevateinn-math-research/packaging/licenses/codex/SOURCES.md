# Codex 0.180.0 随附组件和许可

本清单对应 Windows x64 和 Linux x64 的 [OpenAI 官方发布版 rust-v0.180.0](https://github.com/openai/codex/releases/tag/rust-v0.180.0)。两个平台的 `codex-resources/voice/manifest.json` 记录的构建提交均为 [cc8ab2ea5654c15673ca3095fee461c88429a0c3](https://github.com/openai/codex/tree/cc8ab2ea5654c15673ca3095fee461c88429a0c3)。下文的程序路径相对于游戏目录中的 `runtime/codex/0.180.0/`。

## Codex 与上游声明

- [Apache-2.0.txt](Apache-2.0.txt) 和 [NOTICE](NOTICE) 分别来自该提交的 [LICENSE](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/LICENSE) 和 [NOTICE](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/NOTICE)。
- NOTICE 提及的 Ratatui 使用 MIT 许可。[Ratatui-LICENSE.txt](Ratatui-LICENSE.txt) 取自 [ratatui 0.30.2 源码包](https://static.crates.io/crates/ratatui/ratatui-0.30.2.crate)的 `LICENSE`。包的 SHA-256 与 [Cargo.lock](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/Cargo.lock) 中的 `3274ba0a2c5e1bcad2a2005d20f4dc59dad26b2eb0940fb094500dba4099d57d` 一致。
- [WezTerm-LICENSE.txt](WezTerm-LICENSE.txt) 来自 [Codex 随附的 WezTerm MIT 许可](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/third_party/wezterm/LICENSE)。
- 两个平台的代码模式宿主使用 V8 15.2.124.1 和 Rust 绑定 152.2.0。Linux x64 另含 OpenSSL 3.6.4。各自的许可、源码提交和文件摘要见[原生组件索引](NATIVE-SOURCES.md)。

| 官方发行归档 | SHA-256 |
| --- | --- |
| [codex-package-x86_64-pc-windows-msvc.tar.gz](https://github.com/openai/codex/releases/download/rust-v0.180.0/codex-package-x86_64-pc-windows-msvc.tar.gz) | `d2a45511115ca306fe7827d55e202af3ac25a200962a6ac4cdbb35a621dcfa8b` |
| [codex-package-x86_64-unknown-linux-musl.tar.gz](https://github.com/openai/codex/releases/download/rust-v0.180.0/codex-package-x86_64-unknown-linux-musl.tar.gz) | `2cb8bcc392ab7d5a18e767bbd7350fbd88d499ada25d6ba7baaf33dc10b70cb2` |

## ripgrep 16.0.0

Codex 的[打包脚本](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/scripts/codex_package/ripgrep.py)通过 [rg 清单](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/scripts/codex_package/rg)选择平台归档。两个平台的可执行文件均与该清单指定的归档成员一致。

| 平台与上游归档 | 归档 SHA-256 | 随附文件及其 SHA-256 |
| --- | --- | --- |
| [Windows x64](https://github.com/BurntSushi/ripgrep/releases/download/16.0.0/ripgrep-16.0.0-x86_64-pc-windows-msvc.zip) | `f418ae83e63046a94a7b5f3a44bf3a169f66e689164856ecee02547131c73931` | `codex-path/rg.exe` · `a140ac0ec5346e6aa59e13bdb09f001237632bafcede54c13b885e08efcecf64` |
| [Linux x64](https://github.com/BurntSushi/ripgrep/releases/download/16.0.0/ripgrep-16.0.0-x86_64-unknown-linux-musl.tar.gz) | `54268ab4643c00a290a29b0086066d64b3f56236dd805ec64629a86f9bd29fd0` | `codex-path/rg` · `a60f4ad2206cb0234c077d9789231fd8a0f9895ff2e2dbbb3d2c944dc14b2613` |

- [ripgrep 源码](https://github.com/BurntSushi/ripgrep/tree/669cb4c755db20b26c3af3d923c042ae224c7496)根目录的 [COPYING](ripgrep-COPYING.txt)、[LICENSE-MIT](ripgrep-LICENSE-MIT.txt) 和 [UNLICENSE](ripgrep-UNLICENSE.txt) 说明两种许可可任选其一。
- [发布工作流](https://github.com/BurntSushi/ripgrep/blob/669cb4c755db20b26c3af3d923c042ae224c7496/.github/workflows/release.yml)启用静态 PCRE2。[Cargo.lock](https://github.com/BurntSushi/ripgrep/blob/669cb4c755db20b26c3af3d923c042ae224c7496/Cargo.lock) 指定的 [pcre2-sys 0.2.10](https://static.crates.io/crates/pcre2-sys/pcre2-sys-0.2.10.crate) 归档 SHA-256 为 `18b9073c1a2549bd409bf4a32c94d903bb1a09bf845bc306ae148897fa0760a4`。其 [MIT 许可](pcre2-sys-LICENSE-MIT.txt) 单独列出，COPYING 和 UNLICENSE 与上列 ripgrep 文件相同。
- 该源码包的 `src/bindings.rs` 标记 10.45，`upstream/include/pcre2.h` 标记 10.46。两份 rg 二进制均含版本字符串 `10.46 2025-08-27`。附上 [PCRE2 10.46 上游原文](https://github.com/PCRE2Project/pcre2/blob/b2bd4254b379b9d7dc9a3dda060a7e27009ccdff/LICENCE.md)的[许可副本](PCRE2-LICENCE.md)和 [SLJIT 许可](sljit-LICENSE.txt)。后者与该源码包中 `upstream/deps/sljit/sljit_src/sljitLir.c` 的首段版权声明一致。

## Linux x64 的 bubblewrap 与 libcap

`codex-resources/bwrap` 的 SHA-256 为 `91a245ea678a7ae642f383a22576c3c476d0d6d3e2321a553f3ed8d4d487ed74`。

- bubblewrap 0.11.2 · Copyright (C) 2016 Alexander Larsson · LGPL-2.0-or-later。许可见 [bubblewrap-COPYING.txt](bubblewrap-COPYING.txt)，原文来自 [Codex 内置源码](https://github.com/openai/codex/tree/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/vendor/bubblewrap)。其中 `bubblewrap.c`、`bind-mount.c`、`network.c`、`utils.c`、三个对应头文件及 COPYING 与 [bubblewrap v0.11.2](https://github.com/containers/bubblewrap/tree/1b80120ef26a28e065e67f89bfef873f13bdd317) 一致。
- [Codex 的构建脚本](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/bwrap/build.rs)编译四个 C 文件并将入口命名为 `bwrap_main`，由 [Rust 入口](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/bwrap/src/main.rs) 调用。[发行工作流](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/.github/workflows/rust-release.yml)先构建并校验 bwrap，[打包布局](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/scripts/codex_package/layout.py)将其放入资源目录。
- [musl 构建脚本](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/.github/scripts/install-musl-build-tools.sh)使用 [libcap 2.75 源码包](https://github.com/openai/codex/releases/download/libcap-v2.75/libcap-2.75.tar.xz)构建 `libcap.a`。源码包 SHA-256 为 `de4e7e064c9ba451d5234dd46e897d7c71c96a9ebf9a0c445bc04f4742d83632`。见归档根目录 [License](libcap-License.txt) 和从其中 `libcap/` 源文件摘录的[版权声明](libcap-NOTICE.txt)。

## 语音组件

原版运行包在 `codex-resources/voice/` 内保留 [NOTICE.md](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/third_party/voice/NOTICE.md)、`licenses/`、`sources.json`、`manifest.json` 和 `runtime.json`。该目录的授权文件、上游源码地址和摘要适用于随附的语音库。[构建脚本](https://github.com/openai/codex/tree/cc8ab2ea5654c15673ca3095fee461c88429a0c3/third_party/voice)与 Codex 同版。

Windows 的 `codex-resources/voice/bin/vcruntime140.dll` 另适用 Microsoft 条款。随附的 `windows-crt.json` 列出版本、来源、摘要及[运行库许可](https://visualstudio.microsoft.com/license-terms/vs2026-ga-visualcpp-v14-redist-runtime/)和[再发行清单](https://learn.microsoft.com/en-us/visualstudio/releases/2026/redistribution)。
