# Kokoro 中文旁白在桌面端的成本

2027 年 1 月 1 日，Windows x64。本次测试使用 0.1.1 [《第三片叶子》预告片](../../store/README.md)的台词和初版声线 `zf_043`。现行成片已改用轻柔的 `zf_044`，下文保留原始测试数据和复测参数。游戏内的[本地朗读](../../../src/laevateinn-math-research/docs/companion.md)采用独立 JVM 和 sherpa-onnx，下面的早期测试使用了不同的运行环境。

## 选择建议

在 Ryzen 9 9950X3D 上，建议先试 **单会话、4 线程、FP32、按短句合成**。模型常驻后，第一句「每棵树，都恰好有两片叶子吗？」用约 0.60 秒生成 4.23 秒的音频。播放这一句时足以生成后面一句。若让玩家等整段回答生成完再听，开头会明显拖长。

测试的是从音素到整句单声道 PCM 的耗时。首次出声还要加上等文本到达、分句、转读音、裁掉开头静音及声卡排队的时间。实测不代表低配机、笔记本、Linux 或游戏与本地研究工具同时满载时的表现。

| CPU 推理方案 | 暖机后样本数 | 合成耗时中位数 | P95 | 实时率 | Java 进程峰值工作集 |
| --- | ---: | ---: | ---: | ---: | ---: |
| FP32 · 2 线程 | 57 | 875 ms | 2,677 ms | 0.220 | 880 MiB |
| FP32 · 4 线程 | 57 | 580 ms | 1,685 ms | 0.139 | 880 MiB |
| FP32 · 8 线程 | 57 | 464 ms | 1,272 ms | 0.114 | 880 MiB |
| sherpa-onnx 导出的 INT8 · 4 线程 | 38 | 2,116 ms | 5,773 ms | 0.497 | 683 MiB |
| ONNX Community INT8 · 4 线程 | 19 | 7,230 ms | 19,486 ms | 1.778 | 463 MiB |

实时率按所有热身后推理总耗时除以生成的总时长计算，包含原始波形中的句首、句尾静音。小于 1 表示合成速度快于播放。分别对每个配置启动一个新 JVM。峰值工作集包含 JVM 和原生运行库，按 25 毫秒轮询进程峰值计数，未计入游戏、中文前端或系统音频。FP32 4 线程进程的峰值专用内存约 1,052 MiB。工作站有其他进程，部分采样期间同时做了视频处理。各组轮数不同，P95 用最近秩，19 条组的 P95 等于最大值。结果供选型，不能据此断言所有量化模型都更慢。

## 玩家需要等多久

4 线程 FP32 配置在进入 Java 主程序后约 1.54 秒完成加载，第一次推理另用 0.63 秒。文件系统可能已有缓存。这个约 2.17 秒不含 JVM 启动和中文前端。

| 单句或整段输入 | 汉字数 | 热身后推理中位数 | 原始音频时长 |
| --- | ---: | ---: | ---: |
| 我想到了。 | 4 | 251 ms | 1.98 s |
| 每棵树，都恰好有两片叶子吗？ | 12 | 601 ms | 4.23 s |
| 如果一棵树恰好有两片叶子…… | 24 | 931 ms | 6.73 s |
| 每棵至少有两个顶点的有限树…… | 44 | 1,800 ms | 11.60 s |

另测了制片用的中文前端。Python 3.12 加 Misaki 0.9.4，使用 1.1 版中文映射。一次带分词缓存的独立启动中，模块导入约 0.84 秒，词典初始化约 7.40 秒，第一句约 0.40 秒。19 条输入再跑 10 轮，中位数 0.88 毫秒，P95 约 3.05 毫秒。建议在玩家开启语音时后台加载，加载期间仍可正常阅读。制片时人工校正了「最长」中「长」的读音。实际接入要处理公式、代码、引用、英文名和多音字，不能直接用这份预先转好的输入替代中文前端。

## 包体、授权和工期

- 本地离线合成没有按字计费的服务调用。FP32 模型 339,369,442 字节，单声线 522,240 字节，跨平台 Java 运行库 JAR 54,400,660 字节，合计约 **376 MiB**。另计中文前端、词典和发行包许可材料。推荐做成可选语音包。只打包对应平台的本地库还有压缩空间。
- [Kokoro 中文原模型](https://huggingface.co/hexgrad/Kokoro-82M-v1.1-zh)标注 Apache-2.0，并说明中文专业数据来源。实际分发时按[许可](https://www.apache.org/licenses/LICENSE-2.0)保留适用的许可、声明和变更说明，分别核对词典和运行库。这次仅交付合成后的预告片和测试代码，未将模型或声音库写进游戏包。
- 工程估算按一位熟悉项目的开发者计算。约 **2–3 人日**可做 Windows 原型，验证中文分句、语音开关、后台合成及中途停止。做到普通聊天、单独讲解和研究桌共用，包含打断、重连去重、切换稿件、音频设备变化、按需安装、跨平台验收，估计累计 **7–12 人日**。不含大规模数学公式语音规则和低配机专项优化。

建议只朗读新确认的公开回复。界面先显示文本，收到短句后异步合成，首句播放时预取下句。插话或切换对话立即停掉旧播放，丢弃迟到的旧音频。语音失败时继续显示原文，不影响研究进度，也不重发模型请求。论文内容默认只在本机处理，不持久化朗读缓存。

## 如何复测

使用 Temurin 25.0.5.1+2、[ONNX Runtime Java 1.29.0](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.29.0/onnxruntime-1.29.0.jar) 的 CPU 提供程序和 `zf_043`。推理时固定 speed 为 1，采样率 24 kHz。影片混音另行调整了语速和停顿，表中使用未剪辑波形。

| 保存名 | 固定版本下载 | SHA-256 |
| --- | --- | --- |
| `model.onnx` | [FP32](https://huggingface.co/onnx-community/Kokoro-82M-v1.1-zh-ONNX/resolve/6cc0f0d2ebe369a68b0df87c2b65c1af8c0ac3e3/onnx/model.onnx) | `94b973941b1852754f979be5d5e20be666d5c81d9bb886b88ae1dc85c9b895ca` |
| `model_int8.onnx` | [Community INT8](https://huggingface.co/onnx-community/Kokoro-82M-v1.1-zh-ONNX/resolve/6cc0f0d2ebe369a68b0df87c2b65c1af8c0ac3e3/onnx/model_int8.onnx) | `58b9b997faeaf42b427bac24c8a6246b236b0561311f6b118318cd9d2f47acb1` |
| `sherpa.onnx` | [sherpa-onnx INT8](https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_1/resolve/43751e81af0e17d31305a1c723e295f43175b6ef/model.int8.onnx) | `6fecfd4acbca77f759df4236dfd67b029942147cc04c033999e794d950cad467` |
| `zf_043.bin` | [中文声线](https://huggingface.co/onnx-community/Kokoro-82M-v1.1-zh-ONNX/resolve/6cc0f0d2ebe369a68b0df87c2b65c1af8c0ac3e3/voices/zf_043.bin) | `7d257954b651436e354712738b22e8365ed908923a5d0f154690188b2c73ea78` |
| `ort.jar` | [ONNX Runtime](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.29.0/onnxruntime-1.29.0.jar) | `5933bbc0c6c4d89afc04bf7c11011de23a947509c1352e5bf5936e62a84e4d10` |

把选定的模型、声线、JAR、[测试程序](KokoroBench.java) 和[输入](script.tsv)放到同一独立测试目录。以下示例在 Windows PowerShell 运行，替换末尾的线程数和轮数可复查其他组合。

```powershell
javac -cp ort.jar KokoroBench.java
java --enable-native-access=ALL-UNNAMED "-Djava.io.tmpdir=$env:TEMP" -Xms48m -Xmx256m -cp "ort.jar;." KokoroBench model.onnx zf_043.bin script.tsv 4 3
```

[各次测量原始数据](results.csv)中，pass 为 0 的行是首轮推理。每行对应一次完整输入，耗时覆盖张量创建、推理和将音频复制到 Java 数组。程序验证音频有限且有信号，不会播放或上传音频。测试数据只含本片文案与三句测试文本。
