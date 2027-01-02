# 直连例题与双通道实测

这是 Windows 上的本机开发验收。脚本调用游戏的[方案测试](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioPlanCheck.java)所用的 [Advisor](../src/main/java/com/xenoamess/cyan_potion/laevateinn/advisor/Advisor.java) 接口。它只核验服务、登录和完整答复。游戏界面、断线接续、抽卡、论文研究及计费需要单独验收。

## 2027 年 1 月 3 日双通道实测

**两路均通过。** 在 Windows 上使用 Temurin 25 独立编译本轮游戏源码。通过普通桌面窗口完成游戏自身的浏览器登录与方案授权，退出后从专用验收档案恢复登录。随后在无窗口模式调用游戏的方案测试接口，沿用同一授权、网络设置、默认模型和推理强度。

两路收到的例题都是「只回答一个整数。三行四列共有多少格？」。Responses 直连先返回完整答案 `12`。通过发行校验的原版 Codex 0.180.0 在独立只读会话里也返回完整答案 `12`。两路共耗时约 15.6 秒，包含程序校验和模型目录请求。没有使用历史对话、附件或论文资料。

此次只验证真实服务能完成该例题。未测量各通道的独立耗时、服务端实际请求次数或订阅扣量，也未验证断线恢复、工具、检索、抽卡、整篇论文研究和通道切换界面的端到端操作。

## 在专用档案中登录

用仓库的 Temurin 25 在根目录运行。下例使用一个**新的**本机验收档案和空游戏目录。已有专用档案可以直接复用，勿指定日常玩家档案。不要复制任何账号文件或向脚本提供令牌、验证码和登录网址。

```powershell
.\scripts\build-laevateinn.ps1 -SkipTests
$profileDir = 'F:\cyan_potion\profiles\laevateinn\direct-check'
$gameDir = 'Z:\cyan_potion\tmp\laevateinn-direct-check\game'
.\scripts\run-laevateinn.ps1 -SkipBuild -ProfileDir $profileDir -HomeDir $gameDir
```

在桌面按 Esc 跳过序章，按 F4 打开「研究设置 → 账号管理」。点「登录」，选择登录方式，在浏览器完成登录和方案授权。首次添加无需填写别名。确认游戏已记住登录，核对首选账号与网络代理。用「退出游戏」或托盘「保存并退出」释放登录锁。在账号行点「退出」并确认会清除登录。自动化窗口不记住登录。

## 先本机检查，再选择一次测试

下面两条命令均不联网。第二条额外校验游戏目录下随包 Codex 的固定路径和发行摘要。可加 `-GameDir` 指向已有完整游戏安装目录。请勿指定个人 Codex 目录。

```powershell
.\scripts\test-laevateinn-direct.ps1 -ProfileDir $profileDir
.\scripts\test-laevateinn-direct.ps1 -ProfileDir $profileDir -CompareCodex
```

只有 **`-SendExample`** 会联网，可能消耗订阅用量。二选一执行。脚本使用游戏按顺位选出的首位可用账号、原代理和新获取的模型目录。按游戏默认策略解析模型与推理强度。它不会取消用量暂停、换号重试或回退通道。

```powershell
# 仅 Responses 直连
.\scripts\test-laevateinn-direct.ps1 -ProfileDir $profileDir -SendExample
# 同题对照。仅在直连通过后，才以同一授权、模型和推理强度启动独立的原版 Codex
.\scripts\test-laevateinn-direct.ps1 -ProfileDir $profileDir -CompareCodex -SendExample
```

例题为「只回答一个整数。三行四列共有多少格？」。Codex 另带游戏固定指令「只回答一个整数。」。没有历史、附件、论文、网页搜索或本机命令。两路各执行一次方案检查，沿用游戏的同轮恢复规则，不能根据轮次推算服务端请求数或费用。

| 输出中的状态 | 判定 |
| --- | --- |
| `LOCAL_READY` | 仅本机检查通过，尚未确认服务器接受授权或推理成功 |
| `PASSED` | 直连收到完整答复，去掉首尾空白后恰好为 `12` |
| `BOTH_PASSED` | 两路均通过上述完整答复检查 |
| `NO_ROSTER`、`ACCOUNT_UNAVAILABLE`、`ACCOUNT_BUSY`、`ROUTE_UNAVAILABLE`、`CODEX_UNVERIFIED` | 未发送例题，分别核对档案、登录与方案权限、登录锁、代理或原版程序 |
| `CATALOG_FAILED`、`MODEL_UNAVAILABLE` | 未发送例题，核对服务授权、目录与默认模型 |
| `WRONG_ANSWER`、`REPLY_UNCONFIRMED` | 直连答案不符或结果未确认，未启动对照通道 |
| `DIRECT_PASSED_CODEX_WRONG_ANSWER`、`DIRECT_PASSED_CODEX_UNCONFIRMED` | 直连已通过，Codex 答案不符或结果未确认 |

只有本机就绪或所选实测通过时脚本返回 0。中断或未确认时先核对用量，脚本不会另开一轮。验收记录只需版本、运行方式和结果代码，不附账号、原答或日志。脚本用临时用户目录运行，退出后清理本次编译和原生会话目录。验收档案保留在原位，登录续期和服务确认的用量暂停由游戏照常保存。

自动化回归 [DirectPlanProbeTest](../src/test/java/com/xenoamess/cyan_potion/laevateinn/DirectPlanProbeTest.java) 只用合成账号、回环服务和对照替身。真实服务检查须由操作人显式选择，不能用回归结果代替。
