# 发布游戏

公开发行请执行[三渠道发行手册](release-channels.md)。在 Actions 只填 tag 可验证草稿。正式发布还需要在同一发行窗口核对 itch.io 与 Steam，并提供 channels 回执。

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

每版须发布该版本的独立 Devlog。Steam 正式发布时同步发布更新公告。渠道回执的 `announcements` 对象包含 `version`、生成器输出的 `sha256`、`itch` 和 `steam` 两个公开公告链接。链接和摘要由发行脚本写入。CI 核对版本、摘要和链接归属。上述检查不代表第三方已实际展示全文，发行者仍须确认公开内容。不得填入草稿、测试应用或上一版的链接。

旧版本依据公开的 GitHub Release 补录，保留旧标签和原始发布页。该规则由仓库的发行流程执行。具备仓库写权限的人员仍能绕开工作流手工操作，禁止以此规避验收。
