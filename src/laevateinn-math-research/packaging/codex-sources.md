# Codex 0.180.0 语音库源码附包

[游戏打包](README.md) · [Codex 随包声明](licenses/codex/SOURCES.md) · [上游语音库说明](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/third_party/voice/NOTICE.md)

Windows x64 和 Linux x64 共用一份 `codex-0.180.0-voice-sources.zip`。将 ZIP 作为主包旁的独立下载文件，保留源归档和各自的许可。校验时不启动或重编任何程序，不改动主包、Codex 安装或缓存。

## 制作与验收

在仓库根目录使用 Python 3.11 或更新版本。以下示例从本模块已安装的原版 Codex 读取清单。也可以把 `$runtime` 改为指定候选包的 `runtime/codex/0.180.0`。输出目录必须已存在，文件名必须是全新的。

```powershell
$work = 'Z:\cyan_potion\tmp\codex-voice-sources'
New-Item -ItemType Directory -Force -Path $work | Out-Null
$env:TEMP = $work
$env:TMP = $work
$env:TMPDIR = $work
$game = 'src/laevateinn-math-research'
$tool = "$game/packaging/codex_sources.py"
$runtime = "$game/runtime/codex/0.180.0"
$zip = "$work/codex-0.180.0-voice-sources.zip"
py -3 -B -X utf8 $tool build --runtime $runtime --output $zip --download
py -3 -B -X utf8 $tool verify $zip --runtime $runtime
```

- `build` 默认离线。已有源码时，将 `--download` 换成 `--cache <缓存目录>`。可以用上一份已验 ZIP 解出的目录。也可在缓存根目录放入原下载文件和同版构建脚本。工具优先读取 ZIP 内的相对路径，再尝试清单指定的文件名和下载地址末尾的原文件名。
- 同时给出 `--cache` 和 `--download` 时，只从上游获取缺项。文件存在但长度或 SHA-256 不符时立即停止，不覆盖缓存，不用网络绕过错误。下载仅接受清单固定的 HTTPS 地址和代码列明的上游重定向。临时 ZIP 在输出目录所在卷写入，验收后才以目标文件名发布。
- `verify <ZIP>` 离线校验整包固定摘要、文件集合、每项长度和摘要、GVDB 源文件及索引。须保留仓库的 `packaging/licenses/codex/` 以比对声明。加 `--runtime` 时还会核对这一平台的原版语音清单和清单中每个文件，包括 Codex 主程序。发行时在两平台各执行一次。此项不覆盖语音清单以外的其他 Codex 文件。
- 离线单元测试使用 `py -3 -B -X utf8 "$game/packaging/test_codex_sources.py"`。

## 对应版本和内容

已核对 [OpenAI 构建提交 cc8ab2e](https://github.com/openai/codex/tree/cc8ab2ea5654c15673ca3095fee461c88429a0c3/third_party/voice)。先固定两平台各自的 `voice/manifest.json`，再固定共用的 [sources.json](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/third_party/voice/sources.json)，后者 SHA-256 为 `5613f37012effc3e28cdad52a7c88b9098aaaf7aae43f3cb7199f55ffbb15908`。工具只选择其中的 9 项 `native-library`，保留原包字节。`archives/` 下的 `.tar` 文件名遵循上游构建脚本约定，内容仍使用各自的 gzip 或 xz 压缩。

| 源码 | 附包内容 |
| --- | --- |
| GLib 2.88.3 | 含 GVDB `2b42fc75f09dbe1cd1057580b5782b08f2dcb400`。在 `subprojects/gvdb/gvdb/` 检查 `gvdb-builder.c` 和 `gvdb-reader.c`。 |
| GStreamer 1.28.6 | `gstreamer`、`gst-plugins-base`、`gst-plugins-good` 三份原包。 |
| 其他原生库 | proxy-libintl 0.5、libffi 3.8.0、PCRE2 10.48、Opus 1.6.1、zlib 1.3.2。 |
| 同版构建材料 | `third_party/voice/` 下有 `sources.json`、`README.md`、`prepare_sources.py`、`build_native.py`、`windows_build_inputs.py` 和 `opus-toolchain.cmake`，另附 OpenAI 许可和 NOTICE 及 Ratatui 许可。 |

同一份 ZIP 从 Linux 清单制作、用 Windows 清单离线重建，两次都是 32,833,807 字节，SHA-256 为 `60dfdc42ad867c1fc6e95c5ba0c655e7f54bd97749ec0df01f47aff2191b6887`。ZIP 中的 `SHA256SUMS` 逐项列出其余 19 个文件。更新上游发布版时需重新核对两个目标、来源、构建脚本、地址、长度与摘要，然后独立复验。仅修改候选包内的清单不能授权新来源。

## 尚未覆盖的交付项

- [上游准备脚本](https://github.com/openai/codex/blob/cc8ab2ea5654c15673ca3095fee461c88429a0c3/third_party/voice/prepare_sources.py)还使用 Meson 1.12.0 和 Ninja 1.13.2。`sources.json` 保留这两项构建工具的地址与摘要，本附包不含它们的归档、平台 SDK、完整构建环境、Rust 宿主源码或运行库投影流程。未进行二进制重建和替换库测试。
- 本附包不含 Linux 的 bubblewrap、Rust 入口及 libcap 重链接材料，也不含 Windows 的 Microsoft CRT。对应来源见[随包组件清单](licenses/codex/SOURCES.md)。发行方须另行核对这些材料及适用的再分发依据。
- 通过校验表示已取得指定的上游原件。各归档内的独立许可、实际使用的修改、同址获取渠道和发行方的分发资格仍需按实际发布方式复核。本工具不验证这些条件，也不代替正式发行审核。
