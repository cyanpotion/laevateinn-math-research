# Temurin 25.0.5.1+2 源码附包

[发行打包](README.md)完成后，用 [temurin_sources.py](temurin_sources.py) 为 Windows x64 和 Linux x64 两份成品生成一个共享 ZIP。两平台的 JDK 源码和构建脚本各收录一次。脚本独立运行，不改成品、清单或主打包流程，不运行归档中的程序，也不发布文件。

## 从缓存离线生成

在仓库根目录运行，使用 Python 3.11 或更新版本。将 `$release` 改成同批次的成品父目录。它应包含 `windows/` 与 `linux/`，或 `windows-x64/` 与 `linux-x64/`。两边都要有原样的 `runtime/java/release`。输出目录须已存在，请选用新的 ZIP 文件名。

```powershell
$tool = 'src/laevateinn-math-research/packaging/temurin_sources.py'
$release = 'Z:\cyan_potion\releases\Laevateinn-9c964b78d'
$zip = Join-Path $release 'Temurin-25.0.5.1+2-sources.zip'
py -3 -I -B -X utf8 $tool bundle --release-root $release --output $zip
py -3 -I -B -X utf8 $tool verify $zip
```

`bundle` 只从缓存读取指定的八份原件，逐份验证长度和 SHA-256，核对两平台的运行时标识。输入有缺失、被替换、存在链接或平台不符时停止。写入临时文件并核验成功后才生成目标 ZIP，不覆盖已有文件。`verify` 只需附包和这份仓库中的工具，逐项核对文件名、内容、元数据和清单。两条命令都不联网，成功后输出整个 ZIP 的 SHA-256。

## 首次准备和复用

Windows 有 Z 盘时默认缓存为 `Z:\cyan_potion\runtimes\temurin-sources\`。其他环境默认用本游戏的 `target/runtimes/temurin-sources/`。可以给 `fetch` 和 `bundle` 指定相同的 `--cache` 目录。离线机器可直接接收下面八份原件，文件名保持不变。

只有显式执行 `py -3 -I -B -X utf8 $tool fetch` 才会下载缺件。已有文件按固定摘要核验后复用，损坏时停止并保留原件。八份原件合计 121,452,101 字节，不需下载 Windows JDK 和 Linux JRE 的二进制包。

| 输入 | 核对方法 |
| --- | --- |
| [OpenJDK25U-jdk-sources_25.0.5.1_2.tar.gz](https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/OpenJDK25U-jdk-sources_25.0.5.1_2.tar.gz) | 120,729,473 字节。实测 SHA-256 与[官方摘要](https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/OpenJDK25U-jdk-sources_25.0.5.1_2.tar.gz.sha256.txt)、源码元数据和[发布附件](https://github.com/adoptium/temurin25-binaries/releases/expanded_assets/jdk-25.0.5.1%2B2)一致，为 `3fb4af3a690f6c0f47462f3f813a8f09dc4a237f0c6ab462a764f15bc15313a7` |
| [temurin-build 提交归档](https://codeload.github.com/adoptium/temurin-build/tar.gz/8d9fd6fa96e5066571a13823b07c2934e5958d8b) | 以 `temurin-build-8d9fd6fa96e5066571a13823b07c2934e5958d8b.tar.gz` 保存，核对 PAX 中的提交号。SHA-256 `0c9489a96b3c58c463327af7b33c147f2855da79a032ccad7aca2b9f377e5eea` 为本次实测固定值，Adoptium 发布附件未提供此归档的摘要 |
| [Windows JDK](https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/OpenJDK25U-jdk_x64_windows_hotspot_25.0.5.1_2.zip.json)、[Linux JRE](https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/OpenJDK25U-jre_x64_linux_hotspot_25.0.5.1_2.tar.gz.json)、[JDK 源码](https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/OpenJDK25U-jdk-sources_25.0.5.1_2.tar.gz.json)各自的 `.json` 和 `.sha256.txt` | 六份文件按发布页摘要固定。分别核对供应商、平台、架构、类型、版本标签、两个仓库提交和官方 SHA-256 记录。二进制摘要对应上游完整发行文件，不能直接用来校验裁剪后的游戏运行时 |

当前两份运行时的 `SOURCE` 都指向 [jdk25u 的 1513e3f76ff3](https://github.com/adoptium/jdk25u/commit/1513e3f76ff3526c24d7d8610b38872fd653ab1f)，`BUILD_SOURCE` 都指向 [temurin-build 的 8d9fd6fa96e5](https://github.com/adoptium/temurin-build/commit/8d9fd6fa96e5066571a13823b07c2934e5958d8b)。附包另收录两份原始 `release`、来源表 `ORIGINS.txt` 和 `SHA256SUMS`。换用其他构建或上游重新生成归档时，须重新核对原件与来源后再更新固定值。

## 验证范围

运行 `py -3 -I -B -X utf8 src/laevateinn-math-research/packaging/test_temurin_sources.py -v` 可执行离线测试。实际用 `9c964b78d` 和 `4ee9dffda` 两批成品分别生成的附包逐字节相同，均为 121,460,193 字节，SHA-256 为 `fa8899be86c11aa237dbc619f0c35c9ee2b9d2cba3573fd122ff851aa5fa5965`。另将 `9c964b78d` 两平台的 `NOTICE` 与构建脚本中的 `sbin/NOTICE.template` 比较，将 `legal/java.base/` 下的 `LICENSE`、`ASSEMBLY_EXCEPTION` 和 `ADDITIONAL_LICENSE_INFO` 与源码根目录同名文件比较，逐份相同。

工具核对的是上述固定输入和附包内容。它不验证上游签名、不复建二进制，也不判断源码提供范围、交付渠道或许可义务是否已经满足。
