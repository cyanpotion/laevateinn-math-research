# 《纸和笔都有》配乐生成器

这里保存本作音乐的原始分段、制作参数和可执行脚本。玩家只加载游戏 JAR 中的 8 首 Vorbis 和 5 个 WAV。制作工程不进入游戏 JAR。

## 离线重建

从游戏仓库根目录运行。需要 Python 3.11 或更高版本、NumPy、带 libvorbis 和 libmp3lame 的 FFmpeg。本次验证使用 Windows x64、Python 3.13.2、NumPy 2.5.2 和 FFmpeg 8.1.1 full build。离线重建不使用模型、账号或网络。独立输出目录可自行指定。

```powershell
$music = 'src/laevateinn-math-research/tools/music'
python "$music/render.py" --output "$env:TEMP/rebuilt-music" --verify
python "$music/render.py" --output "$env:TEMP/rebuilt-music" --album "$env:TEMP/album" --only office
node --test "$music/sound.test.mjs"
```

`--verify` 在生成后逐字节对比仓库资源。Ogg 序列号采用确定性编码。跨平台或使用不同的编码器、滤波器和浮点库版本时可能出现字节差异，请用上述工具链核对。去掉 `--only` 可输出全套，`--only cues` 可单独处理短曲与报时。修改正式资源时显式选择 `--output src/laevateinn-math-research/src/main/resources/laevateinn/music`，同时更新[来源表](../../docs/asset-provenance.md)和[场景说明](../../docs/music.md)。同名输出会覆盖，请选择空目录进行试制。

[render.py](render.py) 依次校验 PCM 摘要、拼接、剪除杂音和异常空白、平衡长短时响度、滤波、处理首尾并按游戏目标响度编码。长曲保留 48 kHz 母带的编辑精度，在游戏中输出 32 kHz 立体声。序章来自主题前段，抽卡取《午后答疑》开头，金卡取《窗帘拉开一半》开头。原暮钟从旧版六响混音无损转存，降低 3 dB。专辑输出采用独立响度，含八首长曲和四段事件音乐。

## 再制作和续写

[score.json](score.json) 的顺序即曲序。每首里的 a 为新生成，b 接 a，c 接 b。时长是各段新音频秒数。每个分段对应 [takes](takes) 中一份无损 FLAC 和一个解码后的双声道有符号 16 位小端 PCM 的 SHA-256。除原暮钟为 32 kHz 外，分段都是 48 kHz。续段仅含新增音频。素材保留自然停顿，音量尚未统一。

[sound.mjs](sound.mjs) 是 Sound 工具的调用适配器。传入支持 Sound 的宿主提供的 tools 和解析后的 score.json。调用一次只提交一个指定分段。plan 可在没有 Sound 的环境检查全部请求。以下示例只打印制作顺序。

```js
import { readFileSync } from "node:fs";
import { plan, submitSegment } from "./sound.mjs";
const score = JSON.parse(readFileSync("score.json", "utf8"));
console.table(plan(score).map(({id, previous, piece, input}) => ({id, previous, piece, seconds: input.seconds})));
```

在已启用 Sound 的环境中调用 `await submitSegment(tools, score, "01a")`。宿主负责按工具回执查询进度并保存配对的 WAV 与私有续写文件。完成后，下一步调用 `await submitSegment(tools, score, "01b", {"01a": absolutePrivateFile})`。每次只传对应前一段的绝对路径。不要把任务回执、下载链接或与账号绑定的续写文件提交到仓库。生成失败或状态不确定时，遵循 Sound 回执处理，不自动重发。

重新请求会得到不同演奏。精确恢复已发行音乐时使用离线流程。制作新版本时先在独立目录试听，确认扩展段只含新增录音，再将所选 WAV 无损转为同名 FLAC，核对帧数与解码后的 PCM 摘要，更新 score.json。每次替换应同时记录实际生成参数、音频和对应成品。
