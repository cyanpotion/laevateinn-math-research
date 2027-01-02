# Steam 商店物料与新应用迁移

[中英文案、名称、玩法、AI 说明与链接](steam-copy.json) · [八项云存档配置](steam-autocloud.json) · [渠道管理](../release-channels.md)

## 重新准备商店页

- 用新分配的正式应用创建免费产品，开发者和发行商均署名 XenoAmess。先将《与莱雯婷博士一起的快乐数学研究时光》与 Mathematical Days with Dr. Lævateinn 分别写入简体中文及默认名称，再检查商店名、程序包和客户端名称。外部日期可用「即将推出」。不要沿用测试应用的预计日期、内部编号、定价或分支。
- 商店使用中英文短描述与长描述。JSON 文件供编辑时取材。长描述以 HTML 段落保存，供富文本编辑器使用。它没有包含 Steam 后台记录。0.1.3 对应版本勾选简体中文和英语界面，保留键盘、鼠标及单人标签。部分技术说明仍有中文。预告片配音仅用于宣传，游戏没有全程语音。主类型为模拟，辅以休闲和独立。建议标签包括模拟、教育、逻辑、文字游戏、休闲、单人、放松和动漫。
- 系统需求按 x64 双核、8 GB RAM、4 GB 安装空间和兼容 OpenGL 3.3 的图形设备预留，实际最低硬件尚未量测。Windows 10 或 11。Linux 需要 glibc、Bash、zlib、PCRE2-8 和中文字体。清楚注明 Linux 仅做自动化验证。论文与可选工具另占空间。
- 将[客户端图标](../../resources/www/icon/laevateinn.ico)同时用于应用和快捷方式。上传游戏原画排版的宣传图，每种带文字的资源分别设英语与简体中文，库主页背景不放文字。库徽标停靠左下方，预览时检查博士面部无遮挡。
- [双语实机对照](README.md)提供两种语言的选题、论文预览与离线草稿界面，按商店语言取用。预览页没有联网回复。旧版截图均出自演示档案，从 [tree](screenshots/tree.png) 开始，依次展示研究桌、改稿、讲解、书架和对话。将选卡面归类为游戏内菜单。按内容确认适龄。上传[《第三片叶子》60 秒版](video/third-leaf-60s.mp4)，类别选玩法展示，语言选简体中文。该片基于 0.1.1 录制，发行前应复核画面与配乐差异。
- 在正式应用重新填写内容调查，核对预制美术、音乐、文案、宣传片配音、辅助编程及在线实时生成的文字和代码。说明自有 ChatGPT 授权与用量、命令权限、网络访问和现有防护边界。核验使用条款和实际运行行为。校对[中文许可及隐私说明](../../src/laevateinn-math-research/packaging/EULA.md)与[英文草案](steam-eula.en.bbcode)，按当前版本更新日期、源码链接和 Steam 的专用存档路径。
- 配置与验收安装包的流程见[三渠道发行手册](../release-channels.md)。测试应用的后台配置和内容调查无法充当正式应用的验收凭据。

## 排版文件

复用[研究室原画](../../src/laevateinn-math-research/src/main/resources/art/studio.png)，脚本只排版游戏名称和装饰线条。源图和文字分开维护。以下 PowerShell 示例在隔离目录执行，工作目录中需安装 Playwright Core。生成环境为 Windows、Node 24、Chromium、Georgia 和楷体。

```powershell
$script = (Resolve-Path scripts/steam/storefront.mjs).Path
$env:PLAYWRIGHT_BROWSERS_PATH = Join-Path $env:TEMP 'chromium'
$env:npm_config_cache = Join-Path $env:TEMP 'npm'
$work = New-Item -ItemType Directory -Path (Join-Path $env:TEMP 'store-layout') -Force
Push-Location $work
try {
    npm install --no-save --no-audit --no-fund playwright-core@1.66.1
    node node_modules/playwright-core/cli.js install chromium --only-shell
    node $script (Join-Path $work 'png')
} finally {
    Pop-Location
}
```

| 文件前缀 | 尺寸 | 对应位置 |
| --- | --- | --- |
| header | 920 × 430 | 商店形象图与库形象图分别上传 |
| small | 462 × 174 | 小宣传图 |
| main | 1232 × 706 | 主宣传图 |
| vertical | 748 × 896 | 竖向宣传图 |
| library | 600 × 900 | 库宣传图 |
| hero | 3840 × 1240 | 无文字的库主页 |
| logo | 1280 × 720 | 透明库徽标 |

脚本输出 13 张 PNG。提交前检查英文标题的 Æ/æ 字形、简体中文首行与底部文字是否完整，透明徽标在深色和浅色背景下是否都能辨认。
