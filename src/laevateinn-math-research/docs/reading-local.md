# 阅读室的本地书架 / Local books in the reading room

## 已安装的书

从论文书架打开「阅读室」。进入时会在后台检查本机已有的 itch 安装。安装新书后可以点「刷新本地」。阅读已安装或已下载的文件无需连接账号。

- 在「研究室手记」选择期号，再选择中文或英文。第 0、1 期合集的四份 PDF 会显示为两期。免费试读单列，各期、各语言的进度独立保存。尚未翻阅的书优先选择界面语言，下次从最近使用的版本继续。
- 在「我的本地」选择「添加目录」，可指定 itch 的安装根、单个安装目录或自己解压的书籍目录。可以多次添加。普通文件夹只收录该层文件，子文件夹里的书请另选所在目录或用「添加文件」多选。支持 PDF、EPUB、CBZ、TXT 和 Markdown。
- 手动选择的文件保留原位。移动或删除后，刷新会跳过找不到的文件。换盘时可以重新指定 itch 安装根。同一上传中的同一册和同一语言、格式的读物共用阅读记录。
- 连接 itch.io 可以查找账号下可下载的读物。断开账号后，同一玩家档案仍可离线阅读已下载的书。多人共用设备时，请分别使用自己的玩家档案。

### 检查范围和存储

游戏检查带有安装收据的本体所在安装根、itch 客户端的默认 `apps` 目录，以及 `preferences.json` 中的 `installLocations`。Windows 还检查本机固定磁盘上的 `itch\apps`。自定义路径未被客户端列出时，请使用「添加目录」。不需要把账号数据库、Cookie 或登录密钥交给游戏。

自动发现使用每个安装包的 `.itch/receipt.json.gz`，只索引收据列出的可读文件。收据只说明本地安装情况。账号权限由 itch.io 确认。扫描会跳过程序运行库、安装说明、越界路径和链接。个别收据损坏不会阻断其他图书的发现。

玩家档案的 `reading/shelf.json` 保存手选路径、已加入书架的下载记录、收藏和进度。下载文件在 `reading/downloads/` 内按账号和上传分别存放。书籍内容不会写入论文文献库或发送给 AI。请将档案和下载的付费文件保留在自己的设备上。

## Installed books

Open **Reading room** from **Papers**. The game checks for local itch installations in the background. Use **Rescan device** after installing a new book. Installed and downloaded files are available offline.

- In **Notes from the Study**, choose an issue and language. The four PDFs in the issue 00 and 01 bundle appear as two issues. Samples are listed separately. Reading positions are saved per edition. Your first visit prefers the interface language. Subsequent visits resume the last edition you read.
- In **On this device**, add an itch install location, a single installed package or a folder of extracted books. Add as many locations as you need. For ordinary folders, select each folder containing books directly or select multiple files. Supported formats include PDF, EPUB, CBZ, TXT and Markdown.
- Imported files stay in place. Refresh skips unavailable files. After moving an itch installation, add its new location to reuse marks for the same upload, volume, language and format.
- Connect to itch.io to find books available to your account. Disconnecting leaves downloaded books available to the same local player profile. Use separate player profiles on shared devices.

### Discovery and storage

The game checks the current itch installation's parent location, the client's default `apps` directory and `installLocations` in `preferences.json`. On Windows it also checks `itch\apps` on fixed local drives. Add other custom locations manually. The scan does not need access to account databases, cookies or sign-in keys.

Automatic discovery reads `.itch/receipt.json.gz` and indexes supported files listed by the installation. A receipt identifies a local installation. itch.io determines account access. The scan skips runtime files, installation instructions, links and paths outside the package. One damaged receipt does not hide the rest of the library.

The player profile stores selected paths, download records, favorites and positions in `reading/shelf.json`. Downloads are separated by account and upload under `reading/downloads/`. Reading a book does not add it to a paper's bibliography or send it to an AI service. Keep the profile and purchased files private.

## 独立验收 / Isolated verification

`ReadingShelfTest` 使用临时玩家档案与合成收据。运行游戏的隔离验收可设置 `-Dlaevateinn.reading.apps=<absolute-path>`，使用指定安装根替代系统自动发现。手选目录和本地下载仍来自本轮玩家档案。

`ReadingShelfTest` uses a temporary profile and synthetic receipts. In a game smoke test, set `-Dlaevateinn.reading.apps=<absolute-path>` to replace automatic system discovery with one designated installation root. Explicit imports and downloads still come from the test profile.
