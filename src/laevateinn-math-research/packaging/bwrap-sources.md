# Linux x64 的 Codex bwrap 源码与重链接材料

[游戏打包](README.md) · [随包组件说明](licenses/codex/SOURCES.md) · [独立的语音库附包](codex-sources.md)

`codex-0.180.0-bwrap-sources.zip` 配套 [Codex 0.180.0](https://github.com/openai/codex/releases/tag/rust-v0.180.0) 的 `x86_64-unknown-linux-musl` 包。保留游戏和原版 Codex 目录不变，单独提供这份 ZIP。Windows 版本没有这项运行组件。

## 制作与离线核验

在仓库根目录运行 Python 3.11 或更高版本。将 `$runtime` 指向待核对的 Linux 发行目录内的 Codex 根目录。脚本只读取目标文件，不运行游戏、Codex 或下载的脚本。

```powershell
$work = 'Z:\cyan_potion\tmp\bwrap-sources'
New-Item -ItemType Directory -Force -Path $work | Out-Null
$env:TEMP = $work
$env:TMP = $work
$env:TMPDIR = $work
$runtime = 'Z:\cyan_potion\releases\Laevateinn-linux-x64\runtime\codex\0.180.0'
$tool = 'src/laevateinn-math-research/packaging/bwrap_sources.py'
$zip = "$work/codex-0.180.0-bwrap-sources.zip"
py -3 -B -X utf8 $tool build --runtime $runtime --output $zip --download
py -3 -B -X utf8 $tool verify $zip --runtime $runtime
py -3 -B -X utf8 src/laevateinn-math-research/packaging/test_bwrap_sources.py
```

- `build` 默认离线。将 `--download` 换成 `--cache <已验 ZIP 解出目录>` 即可用其中的 `original/` 和 `archives/` 复建，另从仓库读取本版声明和[重链接脚本](bwrap-relink.sh)。输出文件名必须全新，放在缓存和运行目录之外。
- 显式给出 `--download` 时只会获取缺失的固定上游文件。长度或摘要不符时立即停止，不改缓存。整包摘要通过后才发布 ZIP。
- `verify` 离线核对 ZIP 整包固定摘要。加 `--runtime` 会额外检查 `codex-package.json`、`bin/codex`、`codex-resources/voice/manifest.json` 和 `codex-resources/bwrap`。所用四个摘要也列在附包的 `RUNTIME.sha256`。语音清单能确认构建提交，自身未覆盖 bwrap。
- 本版共 34 项、1,985,190 字节。ZIP 的 SHA-256 为 `0b5a464db6d385a23caaa228b42a555f4e49158a84324581cd8685d492f3c135`。解开后，`SHA256SUMS` 对应其余 33 项，`SOURCES.tsv` 给出 23 份上游输入的来源、长度和 SHA-256。

## 版本依据

[Codex 构建提交 cc8ab2e](https://github.com/openai/codex/tree/cc8ab2ea5654c15673ca3095fee461c88429a0c3) 的[发行工作流](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/.github/workflows/rust-release.yml)单独构建 bwrap、剥离符号后取摘要。[打包布局](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/scripts/codex_package/layout.py)对应原包的 `codex-resources/bwrap`。本版该文件为 492,984 字节，SHA-256 为 `91a245ea678a7ae642f383a22576c3c476d0d6d3e2321a553f3ed8d4d487ed74`。

| 附包内容 | 核对方式 |
| --- | --- |
| `original/codex-rs/vendor/bubblewrap/` | 四个 C 源文件、三个头文件及 COPYING 均与 [bubblewrap 0.11.2 的提交 1b80120](https://github.com/containers/bubblewrap/tree/1b80120ef26a28e065e67f89bfef873f13bdd317) 逐字节相同。 |
| `original/codex-rs/bwrap/` | [Rust 入口](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/bwrap/src/main.rs)、[构建脚本](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/bwrap/build.rs)和包清单取自同一 Codex 提交。脚本生成 `config.h`、将 C 入口改名为 `bwrap_main`，支持指定替换源码目录。 |
| `archives/libcap-2.75.tar.xz` | [上游原包](https://github.com/openai/codex/releases/download/libcap-v2.75/libcap-2.75.tar.xz)的 SHA-256 与 [musl 安装脚本](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/.github/scripts/install-musl-build-tools.sh) 中的 `de4e7e064c9ba451d5234dd46e897d7c71c96a9ebf9a0c445bc04f4742d83632` 一致。保留包内许可和附包 `licenses/` 声明。 |
| `archives/*.crate` | 按已验 [Cargo.lock](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/codex-rs/Cargo.lock) 的版本和摘要取得 cc 1.2.55、find-msvc-tools 0.1.9、libc 0.2.186、pkg-config 0.3.32 和 shlex 1.3.0。 |

`original/` 保留上游工作区清单、锁文件、Rust 工具链记录及发行脚本供查对。原始锁文件中 `codex-bwrap` 仍记作 `0.0.0`，该包实际继承工作区版本 `0.180.0`。附包的 `workspace.toml` 只纳入 bwrap，使用五份本地 Rust 依赖，离线生成一份独立锁文件。上游大工作区合并的可选依赖不会全部启用。

## 在 Linux 上重建和替换验证

在干净的 x86_64 Linux 环境准备 Rust 和 Cargo 1.99.1、`x86_64-unknown-linux-musl` 标准库、musl-gcc、GCC、GNU make、binutils、Linux UAPI 头文件、pkg-config、Bash、Perl、tar、xz 和 coreutils。使用普通用户。先核对 ZIP 摘要，再解压到空目录。仅构建自己信任的源码。

在解出目录运行以下命令。`work` 的父目录要存在，路径不要有空白字符。重建脚本只写入新的工作目录，保留目标文件及静态库供检查。不要运行 `original/` 中的联网安装脚本。

```bash
work="$PWD/local-check"
mkdir -m 700 "$work"
bash relink.sh "$work/original"
"$work/original/bwrap" --version
cp -R original/codex-rs/vendor/bubblewrap "$work/modified"
```

在 `modified` 副本中做可观察的修改，例如改变 `bubblewrap.c` 的版本提示，再执行第二次构建。脚本通过上游的 `CODEX_BWRAP_SOURCE_DIR` 选择副本。比较输出及两次生成的摘要，不覆盖原版运行目录。

```bash
bash relink.sh "$work/relinked" "$work/modified"
"$work/relinked/bwrap" --version
sha256sum "$work/original/bwrap" "$work/relinked/bwrap"
```

已在 Windows 对照 Codex 提交归档和固定原始 URL，另从解出的 ZIP 离线复建，三份 ZIP 完全相同。用 Cargo 1.99.1 在空缓存执行离线锁定及 Linux musl 目标元数据解析，得到 bwrap 和上述五个依赖。已检查 Bash 语法，尚未在 Linux 编译或实测替换。附包不含原版目标文件、整个 CI 环境、Rust 标准库或编译工具链。重建脚本未复刻上游 Zig 包装器及发行专用链接优化，不能据此认定二进制逐字节相同。发布方仍需独立核对源码交付范围和收件人获取方式。
