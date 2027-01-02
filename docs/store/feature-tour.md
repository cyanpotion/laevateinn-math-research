# 从研究桌到窗边 · 功能图册

**[浏览中文版](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html)　·　[Illustrated guide in English](https://cyanpotion.github.io/laevateinn-math-research/en/tour.html)**

不需要开游戏或登录账号。用左右方向键翻页，点击图片可查看原图。切换语言会留在同一页。底部可选「打印整册 / 存为 PDF」。金色标框只在图册里显示，可以关掉。

## 在原研究对话里，哪里能看到提问？

| 1　原研究桌 | 2　右上角出现「博士来信 · 1」 |
| --- | --- |
| [![研究对话和底部输入框](screenshots/tour-0.3.0/zh-CN/desk.png)](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#desk) | [![更多功能左侧多出金色按钮](screenshots/tour-0.3.0/zh-CN/arrival.png)](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#arrival) |
| **3　点开卡片，博士仍在继续工作** | **4　点「稍后再看」，可以先打字问进展** |
| [![异步提问给出路径和星形树两个选项，也可以自由输入](screenshots/tour-0.3.0/zh-CN/async.png)](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#async) | [![普通消息仍在草稿中，问题也还在](screenshots/tour-0.3.0/zh-CN/aside.png)](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#aside) |
| **5　研究桌提交后，输入框里的话还在** | **对照　普通聊天会把问答附在气泡里** |
| [![来信按钮消失，问进度的草稿保留](screenshots/tour-0.3.0/zh-CN/answered.png)](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#answered) | [![普通聊天气泡带有题目和选择，下一封是计划](screenshots/tour-0.3.0/zh-CN/chat-return.png)](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#chat-return) |

0.3.0 的题目和选项只在来信卡片上。点右上角的按钮就能在原画面上答题，**不用退回研究室或进入私人信箱**。直接在底部打字会走普通对话。回答问题不会自动修改研究要求。

### 看到不同来信怎么办？

- [博士仍在继续工作](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#async)　原轮还在运行时可以送回答案。[请回复博士](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#wait)需要答复或跳过，「稍后再看」只会收起问题。
- [进度通知](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#notice)　读完就能关掉。[核对计划](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#plan)时可以准备草稿，自己核对后发送。
- [本轮已结束](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#late)　看底部提示和按钮。顶部仍可能写着「博士仍在继续工作」。原对话有文字时会阻止覆盖。[晚答草稿](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#draft)还会露出内部字段，发送前请检查。待处理卡片仅在本次运行期间保留。
- [本轮活动](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#activity)　能看到等待和计划进度。送达回执只表示服务已收到消息。长命令可能仍在运行。送达状态不明时，先核对原对话。[更多恢复说明](../../src/laevateinn-math-research/docs/codex-inbox.md)

### 0.2.0 起还有什么可看？

| 版本 | 直接跳到画面 |
| --- | --- |
| 0.2.0 | [书签的两种回答](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#bookmark) · [博士的二十种表情](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#faces) · [本地语音设置](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#voice) |
| 0.2.1 | [双语稿件对照](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#diff) · [官网和历史版本](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#web) |
| 0.3.0 | [研究桌](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#desk) · [普通聊天](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#chat) · [晚答保护](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#occupied) · [检查 Codex](https://cyanpotion.github.io/laevateinn-math-research/zh-CN/tour.html#check) |

图册演示玩家能看到的操作。后台兼容性与异常处理见[版本日志](../../CHANGELOG.md)和[协议清单](../../src/laevateinn-math-research/docs/codex-roadmap.md)。0.3.0 英文研究记录中仍有中文，来信来源可能显示内部编号。图册保留了这些现状。

## 维护图册

每种语言有 21 张 0.3.0 无窗口游戏截图、1 张按 0.2.1 构建的官网截图和 1 张共用的游戏表情原图。版本号表示功能引入或改进的版本。题目和回复由本地脚本提供。截图不使用真实玩家资料、订阅或论文。语音页展示设置，未播放音频。

1. 用仓库的 Temurin 25 和该版验证过的 Codex 可执行文件，在独立临时目录采集。以下 PowerShell 示例中，`$run` 是全新的绝对目录，`$codex` 是已校验的本地可执行文件绝对路径。
2. [演示测试](../../src/laevateinn-math-research/src/test/java/com/xenoamess/cyan_potion/laevateinn/StudioFeatureTourTest.java)通过临时档案、本机回环服务和桌面输入路径拍摄答题、通知、计划、草稿和设置。它只在显式指定输出目录时运行，拒绝覆盖截图。真实玩家问答不通过自动化接口公开。
3. 引擎无窗口冒烟测试拍摄更多功能、窗边书签、回应和源码对照。各语言目录下的 `01h-daily`、`01j-moment`、`01j-bookmark-reply`、`03b-diff` 对应图册中的 `more`、`bookmark`、`reply`、`diff`。
4. 核对截图与隐私后，把选用的原图放入 [截图目录](screenshots/tour-0.3.0)，在 [tour.json](preview/tour.json) 中同时填写两种语言的说明。标框按 1440 × 900 原图给出左上角坐标、宽、高。网站构建会检查步骤、尺寸和资源。下一版继续使用相同的步骤链接。
5. 在两种语言、桌面和窄屏下确认前后翻页、直达链接、原图、同页切换语言、打印预览。官网根据已发行版本决定是否公开图册。

```powershell
$env:TEMP = $env:TMP = $env:TMPDIR = $run
$env:JAVA_TOOL_OPTIONS = "-Djava.io.tmpdir=$run"
$env:JAVA_HOME = (Resolve-Path .jdk/temurin-25).Path
$env:PATH = "$env:JAVA_HOME/bin;$env:PATH"
./scripts/invoke-maven-wrapper.ps1 -B -ntp -pl src/laevateinn-math-research -am test `
    "-Dtest=StudioFeatureTourTest" "-Dsurefire.failIfNoSpecifiedTests=false" `
    "-Dlaevateinn.codex.executable=$codex" "-Dlaevateinn.featureTour=$run/screens" `
    "-DargLine=-Duser.home=$run/home"
if ($LASTEXITCODE) { throw 'Capture failed' }
foreach ($lang in 'zh-CN','en') {
    node scripts/laevateinn-smoke.mjs --headless --language $lang --artifacts-dir "$run/engine-$lang"
    if ($LASTEXITCODE) { throw "Smoke failed for $lang" }
}
python -I -B -X utf8 docs/store/preview/build.py "$run/site" --published v0.3.0
```
