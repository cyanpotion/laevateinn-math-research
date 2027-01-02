# 三渠道发行手册

GitHub Releases、itch.io 与 Steam 共用一份版本号、一枚 master 提交和一组经过验收的 Windows、Linux 归档。版本负责人在同一发行窗口操作三个渠道，并在每个渠道实际取回游戏后核对。三个平台各自生效，无法保证同一秒可见。

| 渠道 | 准备 | 完成条件 |
| --- | --- | --- |
| [GitHub Releases](https://github.com/cyanpotion/laevateinn-math-research/releases) | vX.Y.Z 草稿、两个安装包、对应源码和校验文件 | 最新正式版标签、提交和附件均匹配，匿名下载成功 |
| [itch.io](https://xenoamess.itch.io/laevateinn-math-research) | 免费、原生托管、系统标志、截图和 AI 披露 | 匿名下载两个平台包，SHA-256 与 GitHub 草稿一致 |
| Steam | 正式 AppID、免费产品、双平台 depot、启动项、云存档、商店和构建审核 | 默认分支 BuildID 与实测一致，普通玩家可获取，Windows 客户端下载安装并游玩 |

## 当前边界

0.1.3 的发行窗口经项目负责人单独确认，先在 GitHub Releases 和 itch.io 公开。仍须通过推送构建和 GitHub 草稿验证，核对 itch.io 两个平台包，再公开同一份 GitHub 草稿，并复核公开下载。Steam 只暂存两个 depot 的上传包，等正式 AppID 分配后再推进。记录 Steam 待发布，不填写未发生的验收，也不向三渠道工作流提交不完整的回执。此例外仅适用于 0.1.3。

0.1.2 已在 GitHub 与 itch.io 公开。现有 Steam 应用仅用于测试和准备商店素材，禁止在此应用送审、申请转免费或公开发行。正式 AppID 待另行分配。包内不放 steam_appid.txt。启动器无须写死 AppID。测试的安装、游玩时间、审核记录、商店配置与云存档不会随着复制文件转移。请在正式应用重复验收。

在正式应用创建时选择免费产品。核对归属后，在 GitHub 仓库 Actions 的 Variables 创建 `STEAM_RELEASE_APP_ID`，只填写正式数字 ID。未分配期间可准备草稿和验证构建，保持变量为空。Steam 后台的登录信息、确认码、合同、内部截图和玩家资料不可提交。每次更新前，核对[商店物料](store/steam-materials.md)、[客户端图像规格](https://partner.steamgames.com/doc/store/assets/standard)、[审核](https://partner.steamgames.com/doc/store/review_process)和[免费产品设置](https://partner.steamgames.com/doc/store/freetoplay)。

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

## 同一发行窗口

先通过草稿验证，上传并准备好两个商店。在一个发行窗口内切换 itch.io 两个下载项和正式 Steam 构建，最后用回执触发 GitHub 的发布步骤。首次 Steam 发行还需要在正式应用执行专门的发行操作。设置默认分支仅更新构建。准备阶段的草稿验证可重复运行。

从 itch.io 的匿名页面下载到另一个空目录，保留原文件名。不要从本机草稿复制。以下命令会校验两个文件，随后把摘要写回 `stage.json`。

```bash
receipt="$work/depots/stage.json"
python3 -I -B scripts/distribution.py record-itch "$receipt" "$work/from-itch" "${common[@]}"
```

检查回执中由安装核验命令写入的数字 `app_id` 和 `build_id`。仅在确认客户端测试通过且正式渠道已向普通玩家开放后，将 `client_verified` 与 `public` 标为 true。核对以下命令中的变量来自已确认的正式应用。

```bash
python3 -I -B scripts/distribution.py check --receipt "$receipt" "${common[@]}"
gh workflow run release.yml --ref master -f tag="$tag" -f channels="$(cat "$receipt")"
```

流水线复核草稿、双平台摘要、版本、正式 AppID 及操作者提供的回执，然后公开未变动的草稿。它没有第三方商店的登录权限，不能独立证明外部上线状态。不要将密钥放进工作流输入。确认工作流成功后，匿名复下载 GitHub 两包，核对 itch.io 和 Steam 的实际版本。保留该版本的回执、三方链接、时间、测试范围和回滚版本，完成后回收临时副本。

## 异常和回滚

记录哪些渠道已生效和还差哪一步，暂停其余切换。短时故障重试原有文件，禁止为同一版本替换不同内容。需要回退时，Steam 将先前通过验收的 BuildID 设回默认分支，itch.io 恢复上一版下载，GitHub 将上一版设为最新并在受影响版本标注问题。保留历史标签、源码、校验文件和存档。首发没有旧版本时先停止推广，在可用渠道说明现状，修复后用新版本重新验收。
