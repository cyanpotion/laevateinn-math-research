# 五十排座位，一种巧思 / Fifty rows, one idea

[简体中文](seats-30s.zh-CN.mp4) · [English](seats-30s.en.mp4) · [渲染程序](seats-trailer.cjs)

两支 30 秒短片取自游戏 0.2.1 的无窗口 MCP 操作，界面按真实状态截图，画面旁的圆点演示补成矩形的计数方法。第 14 秒代入 50 排，第 18 秒转到「一勺糖」的分支对话。两种界面下均保留原有英文论文。音乐取自随游戏提供的 `office.ogg`，不含语音。输出为 1920 × 1080、30 fps、H.264 与 AAC。

The game footage consists of in-game captures with an animated counting diagram. The screenshots come from the two language runs of the same game journey. The sample paper stays in English. Music comes from the game. There is no spoken dialogue.

## 复现

从仓库根目录构建游戏，准备 Chrome、FFmpeg 和本地安装的 playwright-core。用 `PLAYWRIGHT_CORE` 指向该模块的目录。脚本启动独立的无界面浏览器，只读取本地画面，不接入已有的 Chrome 会话。Windows 示例使用同一工作区的任务临时目录。

```powershell
foreach ($language in 'en','zh-CN') {
    $target = Join-Path $env:TEMP "seats-$language"
    node scripts/laevateinn-smoke.mjs --headless --language $language --artifacts-dir $target
    if ($LASTEXITCODE) { throw 'Game journey failed' }
    $captures = Get-ChildItem -LiteralPath $target -Directory | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    node docs/store/video/seats-trailer.cjs $env:PLAYWRIGHT_CORE $language $captures.FullName "$env:TEMP/exports"
    if ($LASTEXITCODE) { throw 'Render failed' }
}
```

先核对两组取景、语言、时长、声画与片尾，再把两份 MP4 放入本目录。游戏场景、浏览器字型和编码器版本会影响像素与摘要。网站校验语言文件名，发布时应一并核对播放器是否可用。
