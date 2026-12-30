# Codex 0.180.0 的 V8、Rust 依赖和 OpenSSL

本页补充 [OpenAI 的 Codex 0.180.0 发行版](https://github.com/openai/codex/releases/tag/rust-v0.180.0)中原生组件的来源。程序路径相对于 `runtime/codex/0.180.0/`，许可文件与本页同目录。各文件直接取自下表所列上游提交，保留原始字节。SHA-256 按许可文件本身计算。

| 组件和许可 | 随附文件 | 上游原文 | SHA-256 |
| --- | --- | --- | --- |
| V8 15.2.124.1，BSD 三条款，另列独立维护的组件 | [V8-LICENSE.txt](V8-LICENSE.txt) | [v8/v8 的 LICENSE](https://github.com/v8/v8/blob/d848a2b3d3aedda62fd825ce5326e5c9d32db96f/LICENSE) | `6ab33af8774a0f396ee3aeeb761e3229057682d6f9fa7f572e390c2cb3a6e509` |
| Rust 包 `v8` 152.2.0，MIT | [rusty_v8-LICENSE.txt](rusty_v8-LICENSE.txt) | [OpenAI 锁定的 rusty_v8 分支提交](https://github.com/openai-oss-forks/rusty_v8/blob/90a65f887a0c0f048f3784afbcb320b373c8a2e0/LICENSE) | `1c6356fb751d45f0c53093ebf8a7f5e580e802f51999178e19d60f3ec39e147d` |
| OpenSSL 3.6.4，Apache 2.0 | [OpenSSL-LICENSE.txt](OpenSSL-LICENSE.txt) | [openssl/openssl 的 LICENSE.txt](https://github.com/openssl/openssl/blob/d3c1b1169b3569ff3069e5b399f47b2b28e03d79/LICENSE.txt) | `7d5450cb2d142651b8afa315b5f238efc805dad827d91ba367d8516bc9d49e7a` |

## 程序和版本依据

**Windows x64 和 Linux x64 的代码模式宿主。** [宿主](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/code-mode-host/Cargo.toml)通过[运行模块](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/code-mode-runtime/Cargo.toml)使用 V8。[Codex 的版本记录](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/third_party/v8/README.md)列出引擎和 Rust 包的版本，[Cargo.lock](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/Cargo.lock)固定绑定源码提交。Windows 的 `bin/codex-code-mode-host.exe` 可见版本标记 `15.2.124.1-rusty`，Linux 的 `bin/codex-code-mode-host` 可见 `15.2.124.1`。独立维护的第三方代码另适用各自条款，参见 V8 许可开头的说明。

**Linux x64 的 OpenSSL。** `bin/codex`、`bin/codex-exec-server` 和 `bin/codex-code-mode-host` 均可见 `OpenSSL 3.6.4` 标记。该目标使用 [Codex 同版 musl 构建脚本](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/.github/scripts/install-musl-openssl.sh)，脚本单独选用 [OpenSSL 3.6.4 源码归档](https://github.com/openssl/openssl/releases/download/openssl-3.6.4/openssl-3.6.4.tar.gz)，并指定归档 SHA-256 为 `9bffaa1ad1e07b354c21bd3324ec02fa15579f45a7d0494b3e74bc449b7333ef`。

## Rust 包的许可与版权原文

[RUST-NOTICES.txt](RUST-NOTICES.txt) 收录了 Windows x64 和 Linux x64 成品中可从源码路径识别、且包清单仅声明 MIT 的 109 个包版本。Windows 命中 94 个，Linux 命中 99 个，两端共有 84 个。表内的 `windows_binaries` 和 `linux_binaries` 以发行目录为起点，多个路径用逗号分隔。空栏表示未在该平台发现对应路径。编译时可能移除或改写路径，表格只记录可核实的对应关系。

- [RUST-SOURCES.tsv](RUST-SOURCES.tsv) 列出 103 个 crates.io 包版本。`archive_sha256` 对应 [Codex 锁文件](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/Cargo.lock)或 [ripgrep 锁文件](https://github.com/BurntSushi/ripgrep/blob/669cb4c755db20b26c3af3d923c042ae224c7496/Cargo.lock)中的归档校验值。`license_path` 通常为归档成员路径。base64-simd、tonic-prost、tracelogging、tree-sitter 和 vtparse 归档缺少包级许可原文，该栏给出归档内 `.cargo_vcs_info.json` 所记提交的仓库许可网址。
- [GIT-SOURCES.tsv](GIT-SOURCES.tsv) 列出 Codex 锁定到 Git 提交的 6 个包版本。`manifest_sha256` 对应各包的 `Cargo.toml`，`license_path` 指向同一提交的许可文件。`mxc-sdk` 从[工作区清单](https://github.com/microsoft/mxc/blob/d666552e8d88074f337ac522973341221f5f15cb/src/Cargo.toml)继承版本与许可。

两个表共 112 行记录。cached、glib、gstreamer-sys 各自另有一份 COPYRIGHT。字节相同的文件共用一段，合计 85 段。按 `notice_start_byte` 从零起定位，在 [RUST-NOTICES.txt](RUST-NOTICES.txt) 中读取 `notice_bytes` 个原始字节即可复核 `license_sha256`。请保留上游换行及行尾空格。
