# 发布游戏

遵守[双语规范](store/localization.md)。更新三份 README（英文首页与 README.en.md 内容一致）、双语条款、安装指南、CHANGELOG、pom 和 settings。每条公告明确标记 `**EN**` 或 `**中文**`。GitHub Release 和 itch.io Devlog 标题使用英文，首屏链接当前版本中文日志。Steam 分别使用 `steam.bbcode` 和 `steam.zh-CN.bbcode`。核对官网、商店、发布页、两套图与下载包后再开始下一版。已有授权的 itch.io 编辑连接应复用，后台操作，禁止自动反复申请调试或激活玩家的 Chrome 窗口。

公开发行请执行[三渠道发行手册](release-channels.md)。在 Actions 只填 tag 可验证草稿。正式发布还需要在同一发行窗口核对 itch.io 和 Steam 交付状态，并提供 channels 回执。

冻结提交前按[《研究室手记》出刊规范](bulletin.md)制作中英文 PDF，检查并提交本版回执。打包时从同一份定稿取文件，回读商品核对校验值。

## Windows 发行命令

在已推送、无未提交改动的 master 使用 Temurin 25、Python 3.11+、Node.js、Git、GitHub CLI、已授权的 Butler、7-Zip 和 MinGW-w64。使用能返回工作流 URL 的新版 gh。安装后给当前进程配置 PATH，或将 BUTLER_PATH 指向可执行文件。修改标签后按阶段调用。

```powershell
$tag = 'v0.3.0'
py -3.13 -I -B -X utf8 scripts/ship.py --tag $tag
py -3.13 -I -B -X utf8 scripts/ship.py prepare --tag $tag
```

默认仅打印计划。prepare 自动复用经过验证的输入，构建、准备独立安装包，执行 Windows 无窗口、实机和跨版本验证，生成源码和清单，暂存 Steam 两个 depot。随后等待相同提交的 CI，打标签，创建 GitHub 草稿，上传缺失附件，发起云端复核并等待结果。运行期间保留桌面会话。日志或附件有冲突会报错。相同命令可重跑，已有成品会复验。仅需重试草稿时使用 `draft`。不重置已有标签或覆盖不同内容的附件。

发行目录默认在 `Z:\\cyan_potion\\releases\\Laevateinn-X.Y.Z`。`--base` 可指定其他项目根目录。运行前确保上一版的 downloads 在相邻目录中。Git 和 TeX 的获取与[工具清单](../src/laevateinn-math-research/packaging/tool-sources.md)一致。上一版本的 Temurin 和 Codex 源码包仅在工具版本相同时复用，变更依赖时按打包手册重新准备对应的源码。临时下载与构建目录独立，缓存位于 runtimes。运行结束保留 downloads、depots、notes 和核对回执。

## 从 0.2.0 起按正式 AppID 自动选择渠道

在 GitHub 仓库变量中尚未设置 `STEAM_RELEASE_APP_ID` 时，先执行下列命令。脚本保留 Steam 两个 depot、启动器摘要和公告草稿。核实 Butler 下载后，将 notes 中的 itch.md 发成独立 Devlog，传入实际的公开地址。不得填 Steam 公告、BuildID 或 Steam 已上线标记。

```powershell
py -3.13 -I -B -X utf8 scripts/ship.py distribute --tag $tag
py -3.13 -I -B -X utf8 scripts/ship.py publish --tag $tag --devlog $devlog
```

脚本每次都读取仓库变量。正式 AppID 就绪后自动要求下列三渠道流程，拒绝仅暂存的回执。配置查询失败、值格式错误或使用测试 AppID 都会阻止发布。发布脚本与流水线可以在打标签后更新，核对的包、日志和提交仍固定为已通过 CI 的原标签。

### 已配置正式 AppID

确认进入发行窗口后按[渠道手册](release-channels.md)完成正式 Steam 安装验证与商店操作。下面的命令会影响公开发行。`distribute` 会推送公开 Butler 渠道，遇到中断先查询构建状态，仅补发尚未更新的渠道，完成后自动匿名下载。独立发布 notes 中的两份商店公告，再将实际公开链接传给 `publish`。Steam 客户端验证和首次发行的后台操作不可由回执代替。

```powershell
py -3.13 -I -B -X utf8 scripts/ship.py distribute --tag $tag
py -3.13 -I -B -X utf8 scripts/ship.py publish --tag $tag --devlog $devlog --steam-news $news
```

publish 校验构建及渠道回执，调用仓库发行工作流，等待完成并验证公开正文和匿名下载。网络中断后若 Release 已公开，运行 `verify` 单独复查。第三方公告发帖、商店审核和 Steam 客户端游玩不做自动确认。

## 分步执行与排错

1. 在 `master` 的同一个提交完成 [Windows、Linux 制包与源码复建](../src/laevateinn-math-research/packaging/README.md)，分别用官方 Temurin JDK 25.0.5.1+2 的 Windows ZIP 和 Linux TAR.GZ 作输入。两端分别保留 windows/ 和 linux/ 顶层目录。Linux 启动器、JDK 工具和 Codex 程序应有执行权限。
2. 用 `python scripts/archive-release.py <发行目录> <下载目录>` 创建两份压缩包、四份源码 ZIP、说明、平台摘要与下载摘要。用 `python scripts/verify-release.py <下载目录> <完整提交号>` 检查实际下载内容。按打包说明在 Windows 离线验收签出版本与升级。
3. CI 通过后，将版本标签 `vX.Y.Z` 指向同一提交，推送标签并建立带全部九个文件的 GitHub 草稿。草稿和正式版正文从标签对应的更新日志生成。验收范围、兼容限制和已知问题写在对应版本下。
4. 运行 Actions 中的 Verify and publish a release，输入已通过推送构建的版本标签。允许选择 master 中已通过构建的历史提交，以便发布候选冻结后继续维护工作流。流水线核对标签、成功构建、下载清单、平台内容、引擎指针和源码包。发布任务只接受通过验证且附件未更换的草稿，草稿下载步骤使用具备草稿访问权限的令牌，源码校验程序不接收令牌，也不执行下载物。

## 每版必写的更新日志

在 [CHANGELOG.md](../CHANGELOG.md) 顶部按版本号倒序新增一节。标题使用 `## X.Y.Z · 中文标题 / English title`。沿用已有的五个三级标题和顺序。每节至少一条中文列表项和一条英文列表项。没有该类变更时写清楚实际情况，拒绝空段、重复版本、占位文字和缺失译文。更新根 pom.xml、settings/LaevateinnSettings.x8l 和打包模板 README-runtime.txt 中的版本。

```bash
python3 -I -B -X utf8 scripts/release_notes.py --tag "$tag" --commit "$commit" --out "$work/notes"
```

常规 CI 与发行工作流都会验证。发行读取已验证提交的文件，禁止使用之后的 master 内容替换日志。`github.md` 包含完整日志、下载和权限说明，`itch.md` 用于独立 Devlog，`steam.bbcode` 用于正式 Steam 更新公告。正式发布时 GitHub 工作流重新生成并写入 Release 正文。

每版须发布该版本的独立 Devlog。Steam 正式发布时同步发布更新公告。渠道回执的 `announcements` 对象包含 `version`、生成器输出的 `sha256` 和 `itch` 公开链接。Steam 暂存时 `steam` 留空，正式发行时提供公告链接。链接和摘要由发行脚本写入。CI 核对版本、摘要和链接归属。上述检查不代表第三方已实际展示全文，发行者仍须确认公开内容。不得填入草稿、测试应用或上一版的链接。

旧版本依据公开的 GitHub Release 补录，保留旧标签和原始发布页。该规则由仓库的发行流程执行。具备仓库写权限的人员仍能绕开工作流手工操作，禁止以此规避验收。

## itch.io 后台与调试会话

仅在官方接口不支持 Devlog 时，才在已有的 itch.io 页面使用本地 [会话工具](../scripts/itch-session.cjs)。安装包始终交给 Butler。工具仅在显式启动时向本机 Chrome 请求一次连接，断线时报错并退出，不循环申请，不读取 Cookie 或调试其他标签。保持 Chrome 最小化即可，工具不激活窗口、不模拟系统按键。保持同一终端直到一批工作全部完成。

启动命令为 `node scripts/itch-session.cjs <playwright-core目录> <DevToolsActivePort路径>`，仅在当前浏览器已启用调试且用户允许时使用。终端内以一行输入 `draft 发行目录`，需要已经打开本项目空白的新文章页以及通过 CI 的草稿回执。此时只保存草稿。确认两个 Butler 包均已公开且回读通过，再对同一个目录输入 `publish 发行目录`，要求页面为同一版本私有草稿。工具核验标签、版本和正文，使用预先生成的英文日志和本版中文链接。提交后匿名核对页面，再将完整地址交给 `ship.py publish`。使用 `quit` 断开，不关闭 Chrome。请求中断先回读状态，不要盲目重发。
