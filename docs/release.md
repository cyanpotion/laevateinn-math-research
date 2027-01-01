# 发布游戏

公开发行请执行[三渠道发行手册](release-channels.md)。在 Actions 只填 tag 可验证草稿。正式发布还需要在同一发行窗口核对 itch.io 与 Steam，并提供 channels 回执。

1. 在 `master` 的同一个提交完成 [Windows、Linux 制包与源码复建](../src/laevateinn-math-research/packaging/README.md)，分别用官方 Temurin JDK 25.0.5.1+2 的 Windows ZIP 和 Linux TAR.GZ 作输入。两端分别保留 windows/ 和 linux/ 顶层目录。Linux 启动器、JDK 工具和 Codex 程序应有执行权限。
2. 用 `python scripts/archive-release.py <发行目录> <下载目录>` 创建两份压缩包、四份源码 ZIP、说明、平台摘要与下载摘要。用 `python scripts/verify-release.py <下载目录> <完整提交号>` 检查实际下载内容。按打包说明在 Windows 离线验收签出版本与升级。
3. CI 通过后，将版本标签 `vX.Y.Z` 指向同一提交，推送标签并建立带全部九个文件的 GitHub 草稿。填写版本说明和测试范围。
4. 运行 Actions 中的 Verify and publish a release，输入已通过推送构建的版本标签。允许选择 master 中已通过构建的历史提交，以便发布候选冻结后继续维护工作流。流水线核对标签、成功构建、下载清单、平台内容、引擎指针和源码包。发布任务只接受通过验证且附件未更换的草稿，草稿下载步骤使用具备草稿访问权限的令牌，源码校验程序不接收令牌，也不执行下载物。
