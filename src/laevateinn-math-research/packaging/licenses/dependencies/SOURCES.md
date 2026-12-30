# Java 依赖的源码与许可

发行目录的 `licenses/dependencies.tsv` 列出运行时依赖和许可位置。下列组件的二进制 JAR 未内嵌完整的许可文件，因此另附文件供查阅。

[SOURCES.tsv](SOURCES.tsv) 逐行对应发行目录 `lib/` 下的 JAR。前两列记录文件名和 SHA-256，第三、四列记录 Maven Central 上同版本源码包的 SHA-256 和下载地址，末列给出本目录的许可文件名。发行包在这里附带下载地址所列的 `-sources.jar`，作为项目来源资料，启动器不会把它们加入运行时类路径。可用任意 ZIP 阅读器打开。上游代码中的逐文件声明保留在源码包内。

## commonx 0.13.1

[构建文件](https://github.com/XenoAmess/commonx/blob/a6798c6b1680e3e22ba14482395d7c9347838da5/pom.xml)与 Maven 发布的 POM 一致。随附的 [GNU GPL 第 2 版及 Classpath 例外](commonx-LICENSE.txt)来自该提交的 [LICENSE](https://github.com/XenoAmess/commonx/blob/a6798c6b1680e3e22ba14482395d7c9347838da5/LICENSE)。另附上游为 [Commons Lang](https://github.com/XenoAmess/commonx/blob/a6798c6b1680e3e22ba14482395d7c9347838da5/licenses/script/commons-lang/LICENSE)保留的 [Apache 2.0 许可](Apache-2.0.txt)。

该版本的 Maven 源码包收录了常规实现，缺少运行时 JAR 中 `META-INF/versions/9/` 对应的两个替代实现。下列文件取自同一提交的 [src/main/java9](https://github.com/XenoAmess/commonx/tree/a6798c6b1680e3e22ba14482395d7c9347838da5/src/main/java9/com/xenoamess/commonx/java/util/concurrent/atomic)，保留原始文件头。两者均属于 `com.xenoamess.commonx.java.util.concurrent.atomic` 包。

| Java 9 源文件 | SHA-256 |
| --- | --- |
| [AtomicBooleanUtilsx.java](commonx-java9/AtomicBooleanUtilsx.java) | `59b0f9f683ec24ab1ee9bd5a1da44adc9988a572403b2200fa76bd1df8ebd72e` |
| [AtomicBooleanx.java](commonx-java9/AtomicBooleanx.java) | `6c30fb9cd0964430d960187267392327e0a69e476467c1f6f4eca6b1e9cc03a5` |

## 其他组件

| 组件 | 随附声明及出处 |
| --- | --- |
| autolink 0.11.0 | [MIT 许可](autolink-LICENSE.txt)来自 [autolink-0.11.0 的 LICENSE](https://github.com/robinst/autolink-java/blob/09715b958ec942736e53ac4f3054f06acf91ed60/LICENSE)。CommonMark 的[自动链接扩展](https://github.com/commonmark/commonmark-java/blob/9a395abec74f96b48cfd45f681507b72dc31d9c4/commonmark-ext-autolink/pom.xml)依赖此库。 |
| ZXing Core 3.5.1 | 二维码使用 [`com.google.zxing:core:3.5.1`](https://central.sonatype.com/artifact/com.google.zxing/core/3.5.1)。[声明和许可](zxing-core-LICENSE.txt)依次保留 [zxing-3.5.1](https://github.com/zxing/zxing/releases/tag/zxing-3.5.1) 原仓库的 [NOTICE](https://github.com/zxing/zxing/blob/bb75858c9b391d37e8d78b5a5b640ff758df42fb/NOTICE) 与 [LICENSE](https://github.com/zxing/zxing/blob/bb75858c9b391d37e8d78b5a5b640ff758df42fb/LICENSE)，包括 Barcode4J 声明和 Apache 2.0 条款。上游文件覆盖整个项目，本游戏只引入 Core 模块。238 份 Java 源文件的逐文件声明保留在 `core-3.5.1-sources.jar`。 |
| dom4j 2.1.3 | [许可](dom4j-LICENSE.txt)来自 [version-2.1.3](https://github.com/dom4j/dom4j/blob/version-2.1.3/LICENSE)。 |
| gdx-jnigen-loader 2.5.2 | [Apache 2.0](Apache-2.0.txt) 的条款与 [gdx-jnigen 2.5.2](https://github.com/libgdx/gdx-jnigen/blob/2.5.2/LICENSE) 相同，另含使用说明附录。 |
| groovy-jsr223 4.0.33 | [声明和许可](groovy-jsr223-LICENSE.txt)依次收录该版源码包的 `META-INF/NOTICE`、`META-INF/LICENSE` 和其中指向的 [Sun JSR223 许可](https://github.com/apache/groovy/blob/GROOVY_4_0_33/licenses/jsr223-license.txt)。 |
| Jamepad 2.30.0.0 | [许可](jamepad-LICENSE.txt)分别来自 [Jamepad](https://github.com/libgdx/jamepad/blob/2.30.0.0/LICENSE)、[William Hartman 的原作](https://github.com/libgdx/jamepad/blob/2.30.0.0/LICENSE_hartman.txt)和该版本引用的 [SDL 子模块](https://github.com/libsdl-org/SDL/blob/859844eae358447be8d66e6da59b6fb3df0ed778/LICENSE.txt)。 |
| java-jwt 4.6.2 | [MIT 许可](java-jwt-LICENSE.txt)来自 [4.6.2](https://github.com/auth0/java-jwt/blob/1d589a4c1c3ca3ed56dd453be7a8a55b6f41dde0/LICENSE)。 |
| multi_language 0.47.3 和 x8l 2.3.9 | [multi_language](https://github.com/cyanpotion/multi_language/blob/28e35ad4aee0e5dab9c5b74b6b894e8f18ca547a/LICENSE) 和 [x8l](https://github.com/cyanpotion/x8l/blob/09d9b02b44adf8ded17f80c4ed8618f491ae1d2f/LICENSE) 的发布提交使用相同的 [MIT 许可](XenoAmess-MIT.txt)。 |
| SDL_GameControllerDB_Util 1.9.202201107 | [许可](SDL_GameControllerDB_Util-LICENSE.txt)收录 [Java 包装器](https://github.com/cyanpotion/SDL_GameControllerDB_Util/blob/60a5eb68a801fae38bd4adbdee88355536df9b01/LICENSE)和 [SDL_GameControllerDB](https://github.com/mdqinc/SDL_GameControllerDB/blob/4d39952f8dc7738d89a4b8fb427f08deda5e6fa4/LICENSE) 的声明。JAR 中的 `gamecontrollerdb.txt` 与[这份快照](https://github.com/mdqinc/SDL_GameControllerDB/blob/4d39952f8dc7738d89a4b8fb427f08deda5e6fa4/gamecontrollerdb.txt)逐字节相同。 |
| steamworks4j 1.10.0 | 客户端 Java 包装器的 [MIT 许可](steamworks4j-LICENSE.txt)来自 [1.10.0](https://github.com/code-disaster/steamworks4j/blob/84790acfcb16f4ee25f25f5725bd0df39c527f6d/LICENSE)。 |

引擎在 `runWithSteam=0` 时仍引用客户端回调接口。发行包从 Maven 原件 `steamworks4j-1.10.0.jar`（SHA-256 `2da3d053f0405b6aeb68f94ab281f8eb827e7a9fc66230b7efb077be8aec2d64`）提取原样的 Java 类，另存为 `steamworks4j-1.10.0-java.jar`。附带的源码包沿用上游文件名。发行包不含 Steam 原生库或服务器包。

Maven 源码包只收录各项目选择发布的文件。涉及模块描述符、原生代码或构建脚本时，可另查上面链接的项目树。分发前还需单独核对嵌入的原生库及其来源和再发行条件。
