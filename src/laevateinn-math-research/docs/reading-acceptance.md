# 阅读室功能验收表

## R01 书架、阅读和下载

[本机使用指南](reading-local.md) · [Codex 功能验收表](codex-acceptance.md)。本表记录当前源码新增的阅读室，与 0.3.0 的协议承诺分开统计。

| 类型 | 输入或操作 | 支持状态 | 预期结果与条件 | 复验入口 |
|---|---|---|---|---|
| 操作 | 打开阅读室 | 完整支持 | 从论文书架打开阅读室，不创建论文、不把书籍自动加入论文材料 | 离线 `StudioBookshelfTest` |
| 操作 | 自动发现已安装读物 | 条件支持 | 识别默认目录、客户端登记目录和本体相邻安装。按安装收据列出的文件读取，损坏或缺失收据可手动导入 | 离线 `ReadingShelfTest` |
| 操作 | 添加本机文件与文件夹 | 完整支持 | 手动选择多个文件或目录。普通目录只读取当前层，不复制原件 | 离线 `ReadingShelfTest`<br>离线 `StudioBookshelfTest` |
| 操作 | 《研究室手记》与双语分册 | 完整支持 | 按上传、期号、语言和格式区分版本。试读单列，合集拆为各期，优先界面语言 | 离线 `ReadingShelfTest`<br>离线 `StudioBookshelfTest` |
| 操作 | 检索、翻页和收藏 | 完整支持 | 按书名筛选、翻页和收藏，重复扫描不重复列出同一安装 | 离线 `StudioBookshelfTest`<br>离线 `ReadingShelfTest` |
| 操作 | 断点续读与重开 | 完整支持 | 按版本保存页码，切换语言、移动相同安装后保持进度。失败读取不登记进度 | 离线 `StudioBookshelfTest`<br>离线 `ReadingShelfTest` |
| 操作 | PDF | 完整支持 | 按页渲染可打开的 PDF，允许长书 | 离线 `BookReaderTest` |
| 操作 | EPUB | 条件支持 | 按书脊顺序读取可见正文，不加载图片和外链。拒绝外部实体、外部章节与受保护的内容 | 离线 `BookReaderTest` |
| 操作 | CBZ | 条件支持 | 按自然顺序显示受支持的静态图片，跳过元数据，不执行或解压任意归档成员 | 离线 `BookReaderTest` |
| 操作 | TXT 与 Markdown | 条件支持 | 按 UTF-8 文本分页，缩放不改变页号，Markdown 按文本阅读 | 离线 `BookReaderTest` |
| 操作 | 打开加密或损坏书籍 | 明确不支持 | 受密码或 DRM 保护的文件、错误格式、不可读文件不给出成功状态 | 离线 `BookReaderTest` |
| 操作 | 连接 itch.io 账号 | 条件支持 | 需配置 itch.io 桌面客户端标识。从本机浏览器发起授权，核对回调、账号与授权范围。取消后拒绝迟到结果 | 回环 `ItchAccountServiceTest` |
| 操作 | 记住登录并恢复 | 条件支持 | 选择记住且 Windows DPAPI 或 Linux Secret Service 可用时才保存。恢复时重验账号，失效要求重新授权 | 回环 `ItchAccountServiceTest`<br>人工 在对应系统核对保存、退出与重新授权 |
| 操作 | 同步购买和赠送的读物 | 条件支持 | 只列出账号获准的 itch.io 托管文件或 Butler 构建，合并分页、重复授权和赠送。单项失败不阻断其余书籍 | 回环 `ItchLibraryTest` |
| 操作 | 以无关凭据领取付费附件 | 明确不支持 | 只有服务实际授予的文件才可下载。单凭安装、捐赠、试读或其他作品授权不能解锁付费合集 | 回环 `ItchLibraryTest` |
| 操作 | 下载、更新与缓存 | 条件支持 | 需仍有有效授权。按账号和上传分开缓存，核对版本、文件及可用摘要，同一文件并发只完成一次 | 回环 `ItchBookDownloadsTest` |
| 操作 | 导入下载合集 | 条件支持 | 检查 ZIP 内可读分册，拒绝目录越界、链接与无效内容。单件最多 2 GiB，展开最多 4 GiB、8192 项。文本与 PDF 另受内存限制 | 回环 `ItchBookDownloadsTest`<br>离线 `StudioBookshelfTest` |
| 操作 | 取消下载、失效与安全错误 | 完整支持 | 中断不保留半成品，后续下载可重新获取。错误不泄露认证或临时地址 | 回环 `ItchBookDownloadsTest`<br>回环 `ItchLibraryTest` |
| 操作 | 断开和离线阅读 | 完整支持 | 断开时清理本地会话。同一玩家档案可继续阅读已完整下载的文件 | 回环 `ItchAccountServiceTest`<br>离线 `ReadingShelfTest` |
| 操作 | 远程读取私有文件 | 明确不支持 | 自动化不能通过远程点击代替本机选择私有目录、登录或获取正文 | 离线 `StudioBookshelfTest` |

## 复验范围

离线检查使用临时玩家档案、合成安装收据及书籍。回环检查使用本机模拟登录、文件授权、分页与下载服务。测试类名为复验入口，真实 itch.io 授权和付费文件访问仍需另行核实。未配置客户端标识时可用本地书架，不能据此声称已验证真实购买和下载。

在仓库根运行 `python -I -B -X utf8 scripts/check_codex_acceptance.py --batch R01 --tests` 可列出相关测试。真实窗口验收时用 `-Dlaevateinn.reading.apps=独立安装根的绝对路径` 指向合成安装，另设独立玩家档案和用户目录。
