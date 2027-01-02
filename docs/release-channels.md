# 三渠道发行手册

GitHub Releases、itch.io 与 Steam 共用一份版本号、一枚 master 提交和一组经过验收的 Windows、Linux 归档。版本负责人在同一发行窗口操作各启用渠道，并在每个公开渠道实际取回游戏后核对。三个平台各自生效，无法保证同一秒可见。

| 渠道 | 准备 | 完成条件 |
| --- | --- | --- |
| [GitHub Releases](https://github.com/cyanpotion/laevateinn-math-research/releases) | vX.Y.Z 草稿、两个安装包、对应源码和校验文件 | 最新正式版标签、提交和附件均匹配，匿名下载成功 |
| [itch.io](https://xenoamess.itch.io/laevateinn-math-research) | 游戏免费，手记单独定价，核对系统标志、截图和 AI 披露 | 匿名下载两个 ZIP，逐文件核对 GitHub 原包、itch 启动清单和 Linux 可执行位 |
| Steam | 正式 AppID、免费产品、双平台 depot、启动项、云存档、商店和构建审核 | 默认分支 BuildID 与实测一致，普通玩家可获取，Windows 客户端下载安装并游玩 |

## 当前发行规则

从 0.2.0 起以 GitHub 仓库变量 `STEAM_RELEASE_APP_ID` 自动选择模式。[发行脚本](release.md)和 Actions 独立核对，操作者无法通过传参关闭一个已有正式 AppID 的渠道。

- 尚未配置时，每版按期公开 GitHub 和 itch.io，使用 Butler 双平台发布并匿名验收，发布独立 Devlog。Steam 两个平台的 depot、摘要和 BBCode 公告留在本版目录。`steam_delivery` 为 `staged`，应用和构建编号为空，客户端验收和已公开状态均为 false。
- 配置正式 AppID 后，每版自动恢复三渠道同窗发行。必须提供正式应用的客户端核验、公开构建和 Steam 公告。测试 AppID 或无效值一律报错。
- 切换规则不自动向 Steam 发布历史版本。首发时使用已通过验收的当前版本，按正式应用重新走商店和构建审核。

0.1.3 经单独授权在两渠道公开，保留该版实际记录。

[0.1.3 发行记录](store/release-0.1.3.md)包含两个已公开渠道的版本和验收结果。现有 Steam 应用仅用于测试和准备商店素材，禁止在此应用送审、申请转免费或公开发行。正式 AppID 待另行分配。包内不放 steam_appid.txt。启动器无须写死 AppID。测试的安装、游玩时间、审核记录、商店配置与云存档不会随着复制文件转移。请在正式应用重复验收。

在正式应用创建时选择免费产品。核对归属后，在 GitHub 仓库 Actions 的 Variables 创建 `STEAM_RELEASE_APP_ID`，只填写正式数字 ID。未分配期间可准备草稿和验证构建，保持变量为空。Steam 后台的登录信息、确认码、合同、内部截图和玩家资料不可提交。每次更新前，核对[商店物料](store/steam-materials.md)、[客户端图像规格](https://partner.steamgames.com/doc/store/assets/standard)、[审核](https://partner.steamgames.com/doc/store/review_process)和[免费产品设置](https://partner.steamgames.com/doc/store/freetoplay)。

每个正式版本都要完成[《研究室手记》](bulletin.md)。团队和买家使用相同的中英文 PDF，游戏页是手记唯一的购买和下载入口。手记和试读分别使用独立的 Butler 渠道，按[交付表](bulletin.md)验收。公开操作指南保持免费，刊物不进入游戏包。

## 准备与验收

1. 按[构建手册](release.md)冻结版本、提交和引擎指针。保存上一个版本的归档、哈希与 Steam BuildID。用 Actions 的 Verify and publish a release 指定 tag，留空 channels，单独验证草稿。核对 Windows 和 Linux 均附带 Temurin 25、Git、pdfLaTeX、Codex、许可及对应源码。Linux 在完成人工验收前保留提示。
2. 从已验证草稿取回附件。Windows 用 MinGW-w64 在空目录编译图标与启动器，使用当前版本的源代码。将草稿 Windows ZIP 中的 `windows/resources/www/icon/laevateinn.ico` 复制到编译目录。以下为 Bash 示例，路径按工作区调整。工作目录和临时文件均须隔离。启动器等待游戏退出，让 Steam 能记录游玩时间并在退出后同步。

   ```bash
   mkdir "$work/launcher"
   cp scripts/steam/{launcher.c,launcher.rc,build.sh} "$work/launcher/"
   unzip -p "$downloads/Laevateinn-windows-x64.zip" windows/resources/www/icon/laevateinn.ico > "$work/launcher/laevateinn.ico"
   (cd "$work/launcher" && bash build.sh)
   commit=$(git rev-parse "$tag^{commit}")
   common=(--downloads "$downloads" --tag "$tag" --commit "$commit")
   python3 -I -B scripts/distribution.py stage "$work/depots" "$work/launcher/Laevateinn.exe" "${common[@]}"
   ```

3. 在 Steamworks 将两个 depot 绑定不同系统，确认测试、开发者和商店包都包含两者。将 `windows.zip` 和 `linux.zip` 分别按标准模式上传，在同一个构建中提交。两包根目录分别为 `Laevateinn.exe`（内置云参数）与 `Laevateinn.sh`（启动参数 `--steam-cloud`）。校验 Linux 的可执行位。根据 [Auto-Cloud 清单](store/steam-autocloud.json) 录入八个非递归文件，使用跨平台根与 Linux 重定向。禁止扩大到账号、论文、命令日志和对话。验证过配置才勾选商店云存档支持。
4. 首发前在未发行应用的默认分支测试。更新时先用私有分支。在 Steam 客户端下载，核对 BuildID、安装文件和运行时间。检查序章、研究室、退出、重启、升级和云冲突，不使用真实论文或在线额度。Windows 可在未占用游戏会话时运行 `steam.exe -applaunch APPID --steam-smoke "绝对空目录"`，该模式把游戏存档、用户目录和临时目录定向到预先创建的测试目录。此模式不能验证真实云同步。另用专门的测试账户验证 Steam Cloud 的退出上传和其他设备下载。至少游玩五分钟，复查后台，记录人工验收范围。
5. 首发单独完成商店、内容问卷和生成版本审核，满足 Steam 的候场条件。确认发行窗口、授权、可回退版本、版本说明和免费状态后再切换公开版本。

在 Windows 完成安装并退出游戏后，可在 Bash 中从同一工作区运行下列命令。把 steamLibrary 指向包含 steamapps 的库根目录，appId 和 buildId 取自本次候选。脚本只读取安装清单和发行文件，核验原始 ZIP、启动器及源码，忽略额外的玩家文件。重新执行会清空游玩与公开状态，避免把前一个版本的结论带过来。

```bash
python3 -I -B scripts/distribution.py verify-client "$work/depots/stage.json" "$steamLibrary" --app-id "$appId" --build-id "$buildId" "${common[@]}"
```

## itch.io 默认使用 Butler

在同一发行窗口运行下列命令。发行机安装 [Butler](https://itch.io/docs/butler/) 并用 `butler login` 完成一次授权。将可执行文件所在目录加入当前进程的 PATH，或在两个发行子命令中传入 `--butler /path/to/butler`。自动化运行使用保密的 `BUTLER_API_KEY`。禁止把凭据、授权链接、签名下载地址或浏览器会话写进仓库、回执或日志。

游戏固定使用 `xenoamess/laevateinn-math-research` 的 `windows-x64` 和 `linux-x64`。在草稿验收后先试运行。每次推送都从同一份已验证下载目录重新生成根目录平铺的 ZIP，保留 Linux 执行权限，不携带 Steam 启动器或本地存档。`--userversion` 来自发行标签，须与包内版本一致。

itch 专用 ZIP 在根目录加入 [`.itch.toml`](https://itch.io/docs/itch/integrating/manifest.html)。每个平台只有一个 `play` 动作，分别执行 `Laevateinn.cmd` 和 `Laevateinn.sh`。Windows 的 `Create-Shortcut.cmd` 仍可在安装目录手动使用。推送前和匿名回下载后，分别校验启动清单与原包 `SHA256SUMS` 中的全部文件。不要把启动清单加入 GitHub 原包、Steam depot 或手记。

在 itch 客户端先检查只装游戏的情况，再检查同时安装手记的情况。后者在项目页启动时可能会列出多个安装项。进入「资源库 → 已安装」，点击对应操作系统的游戏条目旁的启动按钮，应直接启动游戏。单独打开手记，确认仍能阅读 PDF。

```bash
python3 -I -B scripts/distribution.py push-itch --dry-run "${common[@]}"
```

[推送到已有渠道](https://itch.io/docs/butler/pushing.html)会在处理后更新公开下载。等到允许玩家获取的发行窗口再执行实际推送。单个平台失败时先查状态，再用 `--platform windows` 或 `--platform linux` 只补传未成功的一端。首次建立新渠道才考虑 `--hidden`，它不能将已公开的渠道用作草稿。

```bash
python3 -I -B scripts/distribution.py push-itch "${common[@]}"
butler status xenoamess/laevateinn-math-research:windows-x64 --json
butler status xenoamess/laevateinn-math-research:linux-x64 --json
```

两个渠道的 `head.state` 均为 `completed` 且 `head.userVersion` 匹配后，运行匿名回下载。`--fetch` 以匿名访客身份走游戏页的跳过付款流程，不提交订单。若没有免费入口、试读消失或付费全文出现在免费列表，验收失败。变更手记渠道时同时更新 `scripts/distribution.py` 中的上传编号及测试。目标目录应尚不存在。脚本复核前后两次查询的构建和上传编号。itch.io 会重新压缩 ZIP，逐文件校验使用 GitHub 原包内的 `SHA256SUMS`，另核对 Linux 执行权限并记录两个实际 ZIP 的哈希。

```bash
receipt="$work/depots/stage.json"
python3 -I -B scripts/distribution.py record-itch "$receipt" "$work/from-itch" --fetch "${common[@]}"
```

下载更新使用 Butler。独立 Devlog 通过 itch.io 编辑器发布。版本由渠道显示，商店页链接到更新日志及最新发行。仅需修改页面、分类、可见性等 Butler 不支持的设置时才进入后台。如果公开下载表单调整，先修正下载工具，必要时使用匿名下载的 `windows-x64.zip`、`linux-x64.zip`，省略 `--fetch` 校验独立目录。`--legacy` 仅用于历史原样上传的两个归档。

## 正式 AppID 配置后的发行窗口

先完成草稿和 Steam 候选验证，再切换 itch.io 与正式 Steam 构建，最后用回执触发 GitHub 发布。首次 Steam 发行还需要在正式应用执行专门的发行操作。设置默认分支仅更新构建。

检查回执中由安装核验命令写入的数字 `app_id` 和 `build_id`。仅在确认客户端测试通过且正式渠道已向普通玩家开放后，将 `client_verified` 与 `public` 标为 true。核对以下命令中的变量来自已确认的正式应用。

```bash
python3 -I -B scripts/distribution.py check --receipt "$receipt" "${common[@]}"
gh workflow run release.yml --ref master -f tag="$tag" -f channels="$(cat "$receipt")"
```

流水线复核草稿、双平台摘要、版本、正式 AppID 及操作者提供的回执，然后公开未变动的草稿。它没有第三方商店的登录权限，不能独立证明外部上线状态。不要将密钥放进工作流输入。确认工作流成功后，匿名复下载 GitHub 两包，核对 itch.io 和 Steam 的实际版本。保留该版本的回执、三方链接、时间、测试范围和回滚版本，完成后回收临时副本。

## 异常和回滚

记录哪些渠道已生效和还差哪一步，暂停其余切换。短时故障重试原有文件，禁止为同一版本替换不同内容。需要回退时，Steam 将先前通过验收的 BuildID 设回默认分支，itch.io 用上一版已核验文件与原版本号重新推送两个渠道（从 0.1.3 退到 0.1.2 时可恢复保留的手动上传项并隐藏新渠道），GitHub 将上一版设为最新并在受影响版本标注问题。保留历史标签、源码、校验文件和存档。首发没有旧版本时先停止推广，在可用渠道说明现状，修复后用新版本重新验收。
