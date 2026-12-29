# 论文主笔的命令权限和工作目录

2026 年 12 月 29 日 · [接入清单](access-inventory.md) · [两种推理通道](agent-runtime.md) · [Windows 工具验收](codex-isolation.md)

**首版采用方案 A，按论文保留工作目录。** 玩家授权后，原版 Codex 和 Responses 直连的主笔都可以读写稿件、执行命令、联网查资料、运行 Lean，读到错误后继续修订。游戏不申请管理员权限。请用普通用户启动游戏。

## 文件存在哪里

```text
<游戏安装目录>/
  researches/                              默认正式论文库
  research-workspaces/
    paper-<第一篇的标识>/
      request.txt                          当前轮所附材料
      manuscript/main.tex                  工作稿
      lean/                                证明源码和清单
      history/                             换版前留存的工作稿
      previous/                            游戏更新的上版参考和索引
      .workspace-state/                    版本记录和同篇互斥锁
      .author-tmp/                         本篇命令使用的临时目录
    paper-<第二篇的标识>/
```

- 目录按需创建。默认库的标准论文编号直接沿用 UUID。其他形式的标识使用摘要，外部库还会计入库路径，避免两套库里的同号论文互相覆盖。迁移外部库后路径会改变，原工作目录仍保留。
- 改题名、切步骤、换账号或重启沿用本篇目录。程序会更新 `request.txt`。同版已有工作稿和证明优先保留，未提交的编辑也能在下一轮接着用。自己保存的脚本和笔记请放在自建文件夹里。换版后核对新正文和旧证明，旧验收结论不能自动沿用。
- 同篇用文件锁避免两个游戏进程同时写入。不同论文可以并行。结束一轮会收回本轮命令会话，保留目录。恢复研究需要重新授权。外部编辑器不受游戏文件锁约束。
- 正式稿和验收证据仍由游戏单独核对并写入论文库。换安装包时一起备份论文库、玩家档案和 `research-workspaces`。Git 只能恢复纳入版本记录的内容。

## 主笔能接触什么

**工作目录方便整理稿件，不提供系统级隔离。** 命令拥有启动游戏的系统用户权限，可访问目录外的文件、本机服务和外站。误操作、网页或下载脚本里的恶意指令都可能导致资料外发或丢失。工具结果会回传模型。换号续作时，新账号的主笔仍可读取工作目录里的旧文件。不要把凭据或无关私人材料放进工作目录。

两种主笔通过游戏的 `run_shell` 和 `exec_command` 运行命令。Windows 使用 `cmd.exe`，Linux 使用 `/bin/sh`。交互命令使用管道。主笔命令已去掉旧版 120 秒时限，可在当前轮次内持续运行，直到退出、取消或撤权。游戏按需设置工具搜索路径、用户目录和代理变量，不主动转交登录令牌。程序仍能访问当前用户有权读取的本机配置和凭据。

手动设置无凭据 HTTP 代理后，游戏向命令传入 `http_proxy` 和 `https_proxy`。能否生效取决于工具。系统和直连模式不复制宿主代理环境。登录、检索和文献服务各自读取网络配置。需要检索证据的步骤仍要使用 `web_search`，Shell 下载网页不能替代服务返回的检索记录。

独立审稿和复核没有 Shell。正式核验在独立离线环境中重放 Lean 和比较器，Windows 仍用 AppContainer。它们不能防止有用户权限的其他进程篡改宿主工具链。游戏保留原版 Codex，不更改玩家日常 CLI 的权限和配置。

## 新版 Windows 验收

- 12 月 29 日，`9228843ac` Windows 成品以普通用户运行。`run_shell` 和 `exec_command` 分别通过 `curl -q` 访问 `example.com` 与 `example.org`，使用正常 TLS 校验。四次均返回 HTTP 200 和退出码 0。两种工具也都能读写工作目录外的相邻测试文件。工作目录只负责组织文件，主笔可以访问当前用户能读写的其他位置。
- 两种工具分别启动含嵌套命令在内的三个进程。撤销授权后，即使不继续轮询也不关闭工作区，两组进程均退出，实测耗时 741 和 727 毫秒。尾部写入未执行，原稿仍在。另以[两个独立 JVM](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/AuthorRestartTest.java)确认突然退出后同一篇保留正文与证明草稿，换版归档一次，其他论文不受影响。
- [主笔工作目录测试](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/AuthorWorkspaceTest.java)在两篇论文中同时运行短命令工具与交互命令工具，各执行 122 秒并正常返回。另一项测试让两种工具分别通过同机回环代理访问合成地址，代理收到两个请求，游戏读回相同正文和退出码 0。未访问外部模型。
- [原版 Codex 工具联测](../src/test/java/com/xenoamess/cyan_potion/laevateinn/provider/workspace/CodexShellJourneyTest.java)使用随包程序、脚本化的模型响应与本机 Lean 4.37.1。先提交类型错误的证明，读到诊断后修复，再开同篇确认修复后的解答仍在。另有独立的旧版隔离测试。
- [直连工具联测](../src/test/java/com/xenoamess/cyan_potion/laevateinn/inference/ResponsesInteractiveJourneyTest.java)使用本机模拟服务与真实命令进程，确认断流续接不重复输入，终止阻塞的读取后可再发命令。
- 上述结果不计入真实订阅整篇验收。Linux 主笔需在 Linux 实机复测。

## Windows 11 对照实测

使用合成目录、公开示例网页和无认证测试代理。未更改系统防火墙、回环豁免、个人 Codex 或真实账号配置。旧版主笔使用 AppContainer。普通命令行和旧版命令环境在进程权限和环境变量两方面都有区别。

| 操作 | 普通用户 | 旧容器 | 增加 `internetClient` |
| --- | --- | --- | --- |
| `curl.exe` 查询 `https://example.com/` 响应头 | HTTP 200 | 超时 | HTTP 200，另测 `example.org` 也返回 200 |
| 通过同一台机器的 HTTP 代理请求 HTTPS | HTTP 200 | 未测 | 超时，curl 退出码 28 |
| `dir /b` 列目录 | 成功 | 拒绝访问 | 拒绝访问 |
| `curl --version` | 8.13.0 | 成功 | 成功。`where curl` 却未找到 |
| Git、Python、Windows PowerShell | Git 2.55.0、Python 3.13.2，PowerShell 计算成功 | 未测 | 按名称未找到。绝对路径下 Python、PowerShell 拒绝访问，Git 因 `/dev/null` 权限失败，退出码 128 |

宿主也找不到 `pwsh`，不能归因于容器。按名称未找到受游戏自设的 `PATH` 影响。即使改成绝对路径，程序还要能访问自身、运行库、用户配置、缓存及临时文件。公网能下载不代表可以安装、调用或持久保存依赖。未实际安装软件。当前主笔直接使用已安装的 Lean，正式核验另行准备。

**时间成本。** Temurin 25 单 JVM，预热 5 次，各测 50 次 `cmd /d /s /c "echo test"`。普通用户平均 32.84 毫秒，重复使用同一离线容器平均 87.93 毫秒。每次新建、运行、回收合计平均 121.33 毫秒，三部分分别为 16.86、78.57、25.90 毫秒。三种方式的总耗时中位数分别为 28.90、86.41、115.19 毫秒。这里包含进程启动和游戏封装，不含文件准备、联网、模型推理或 Lean 编译。不能把论文形式化的全部等待时间归因于容器。
