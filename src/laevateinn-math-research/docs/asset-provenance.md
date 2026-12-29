# 游戏画面与声音的来源

核对已取得的发行包时，先查看平台目录中 `README.txt` 的「画面与声音」。按同批 `SOURCE-MATERIALS.md` 或发布页标明的「游戏提交」打开该版的 `src/laevateinn-math-research/docs/asset-provenance.md`。若未标明游戏提交，请向提供方索取。同一个开发版号可能对应多次构建。

Windows 和 Linux 共用 30 份素材。用解压工具打开 `app/laevateinn.jar`，按表中路径可找到三张研究室图片、十张选题卡图集、十张 F 牌和六段声音。它们的路径与[游戏资源目录](../src/main/resources)中的相对路径相同。另一个文件是图标，由[打包脚本](../packaging/package.py)从仓库根目录按原路径复制到发行目录。

表中「资源提交」指仓库中可取到同一份成品的 Git 提交，可能早于本次游戏提交。核对 SHA-256 时，对解压出的单个文件或发行目录中的图标计算摘要。制作记录和文件摘要用于追溯来源，无法据此确认作者身份或授权范围。

## 配乐与报时

[录音记录](music.md)将五段配乐追溯到两段 Sound 原创器乐。序章、完整主题和阅读变奏来自同一段，抽卡和金卡提示来自另一段。暮钟另用一次 Sound 铜钟录音错开混合六次。原始录音的文件摘要未知。

| 发行路径 | 本地记录 | 资源提交 | SHA-256 |
| --- | --- | --- | --- |
| `laevateinn/music/question.wav` | [序章问句](music.md) | `6fab31ff6` | `8f2b814e6d2d2e21b4df71815c58ab71bf015a90c292744170f9ed7d6cdc3812` |
| `laevateinn/music/theme.wav` | [完整主题](music.md) | `6fab31ff6` | `b2df61d6b20a815e18a39444d45a7f4b3b6d0769210df3c4f73e654107830013` |
| `laevateinn/music/study.wav` | [阅读变奏](music.md) | `6fab31ff6` | `226ff8d692f54ed34cb73359e29e152b7d2ec58ecc26667705cdf56a4d4006f8` |
| `laevateinn/music/draw.wav` | [抽卡](music.md) | `6fab31ff6` | `630267fadb5e6aeab3503a9262ff4477bd61cef87b7c658ef387bee6a6b67820` |
| `laevateinn/music/gold.wav` | [金卡提示](music.md) | `6fab31ff6` | `a548a94f009657581b70b438ec3e8fa4794b2535c1cdcbd2e6ef7f1ab3cc3db9` |
| `laevateinn/music/bells.wav` | [暮钟](music.md) | `deef10f8e` | `188d41ba7dfb4ef816b30b8f30e0aa001297fff5396b40619eb4907a22864b2f` |

## 选题卡图集

[十套卡牌的设计记录](art/topic-cards/README.md)列出五张 imagegen 插画及五套 SVG 和 CSS 方案。插画行链接到设计原图，矢量行链接到绘图脚本，另见[共用样式](art/topic-cards/cards.css)。每个成品图集含六格。设计材料到最终图集的逐张导出参数未知。

| 发行路径 | 本地记录 | 资源提交 | SHA-256 |
| --- | --- | --- | --- |
| `art/topic-cards/campus.png` | [晨昏学院 · 插画](art/topic-cards/campus.png) | `553bb110c` | `5ebe13919a7846d167ecfa83eaa55b3bfbf9b5a75d36017dbf7c6ac780063570` |
| `art/topic-cards/orbit.png` | [星轨秘仪 · 矢量](art/topic-cards/cards.js) | `553bb110c` | `9c17468f30b69f203f30af9dd582df5c96f6c1e4fe55503ce0b713757340957f` |
| `art/topic-cards/paper.png` | [植物手札 · 矢量](art/topic-cards/cards.js) | `553bb110c` | `03aaf819c719b0f7fc81add7c49a684651c7f8f203beef7447ef9606199a44ad` |
| `art/topic-cards/print.png` | [构形书系 · 矢量](art/topic-cards/cards.js) | `553bb110c` | `78d424f885be849a9b2223841b4769f80c5e2d263c9aa8876c20fbf033571b6c` |
| `art/topic-cards/ink.png` | [山水尺素 · 插画](art/topic-cards/ink.png) | `553bb110c` | `26ecad788b881ec8a6c62f8fc10f1785b7de44e4064c89d7b93bdf5c9cfa9588` |
| `art/topic-cards/glass.png` | [流光花窗 · 插画](art/topic-cards/glass.png) | `553bb110c` | `2ed565b420a373cdfac1abb9b80263ae3195269bc40560fef9607845e6ecbeef` |
| `art/topic-cards/folded.png` | [纸间来客 · 插画](art/topic-cards/folded.png) | `553bb110c` | `66c0f80af29a31f91f4db33604723d657bdec00c1de849ed1219f5a5c9afdae4` |
| `art/topic-cards/plan.png` | [几何蓝图 · 矢量](art/topic-cards/cards.js) | `553bb110c` | `48968538a46b1cfa1f53ea8899848689a4e9609552839097586037ea54c85e78` |
| `art/topic-cards/crystal.png` | [棱光标本 · 插画](art/topic-cards/crystal.png) | `553bb110c` | `7b5295df9caaa2557379001c127ab709cb07873d6706cd21cfaa5e2bc23a473f` |
| `art/topic-cards/chalk.png` | [午后黑板 · 矢量](art/topic-cards/cards.js) | `553bb110c` | `9bfa7bd7df8fc3c33e3d716e9e687267d2dbb1dc765845995ec48d5972e8cd9f` |

## F 牌

[绘图记录](art/topic-cards/discard-prompts.md)说明每张 F 牌分别用 imagegen 参考上表同名图集绘制，缩放至 224 × 278，并沿用 D 牌的外轮廓透明度。各行链接到对应提示词。

| 发行路径 | 本地记录 | 资源提交 | SHA-256 |
| --- | --- | --- | --- |
| `art/topic-cards/discard/campus.png` | [晨昏学院](art/topic-cards/discard-prompts.md#campus) | `bc5830f5b` | `948adb7641afe9e5e4087e19b87b4481d0a312eef1bbacd2e13eb49acc49aa53` |
| `art/topic-cards/discard/orbit.png` | [星轨秘仪](art/topic-cards/discard-prompts.md#orbit) | `bc5830f5b` | `2bff86dc5f1fa414aca7f5b896013c2d1f104ff54ee353a5615e2b335a1c4f7f` |
| `art/topic-cards/discard/paper.png` | [植物手札](art/topic-cards/discard-prompts.md#paper) | `bc5830f5b` | `1fa3502b754d6cd029f288952faec3f76382c43e24bbe46aef4bb4f552f53c84` |
| `art/topic-cards/discard/print.png` | [构形书系](art/topic-cards/discard-prompts.md#print) | `bc5830f5b` | `9e26fc8fd04919270049bdea9ed222a9d225bed61c78341674fb443f24e856d3` |
| `art/topic-cards/discard/ink.png` | [山水尺素](art/topic-cards/discard-prompts.md#ink) | `bc5830f5b` | `e14beddd95e4bcb434278cdd2a9ba1a7285bb0d2095bc428b516826ab4674d81` |
| `art/topic-cards/discard/glass.png` | [流光花窗](art/topic-cards/discard-prompts.md#glass) | `bc5830f5b` | `63d7f43f1b5e7faa3b7c1de2fe9b5ca07ff3f6e2e1126ffc1b83448de6c30956` |
| `art/topic-cards/discard/folded.png` | [纸间来客](art/topic-cards/discard-prompts.md#folded) | `bc5830f5b` | `65d9b7514669b0084dfc6fd2e7fb9d4d3cedfd9c2da4ad8e7e5a0c9ed9838096` |
| `art/topic-cards/discard/plan.png` | [几何蓝图](art/topic-cards/discard-prompts.md#plan) | `bc5830f5b` | `0695581a0e332e915ab43d31856d146166ebb131d0a395a86c8d58ae21f65abd` |
| `art/topic-cards/discard/crystal.png` | [棱光标本](art/topic-cards/discard-prompts.md#crystal) | `bc5830f5b` | `9915b62866f32bb7352034238de52b25f0b7e972eb9e506d289328efce916e50` |
| `art/topic-cards/discard/chalk.png` | [午后黑板](art/topic-cards/discard-prompts.md#chalk) | `bc5830f5b` | `1509f5170de22d54323d1612bc03d941c827813f3bc0eaccb6103ad132fd7aa0` |

## 研究室与图标

三张研究室 PNG 的 `caBX` 数据均含 `OpenAI`、`ChatGPT` 和 `trainedAlgorithmicMedia` 标记。未验证签名，创作者和参考图来源未知。下表链接仅说明使用位置。

图标在较早的演示项目 `f0fd46cbb` 中已有相同内容，路径为 `src/demo/src/main/resources/www/icon/icon.png`。该文件与现路径的 Git 对象均为 `358760e7191ec3636fb8eaa85174a927d6f4972f`。作者和更早的外部来源未知。

| 发行路径 | 本地记录 | 资源提交 | SHA-256 |
| --- | --- | --- | --- |
| `art/studio.png` | [序章背景](prologue-script.md) | `922474abb` | `6aaceb72bfc5410fedef6e12746acc70e98268b3e6e8763d91e01229db7d01b1` |
| `art/studio-laugh.png` | [笑脸表情](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioCanvas.java) | `de44e9f86` | `a5b8e20aa3889b2eaf98c45deeeddc03e3ced8e51d3c1b2772927f6c68217feb` |
| `art/studio-puzzle.png` | [疑惑表情](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioCanvas.java) | `de44e9f86` | `68c5363ac3a2f99596b45524ff5692144e1191840eb30c1bae88d1fd03320d37` |
| `resources/www/icon/icon.png` | [打包时复制的图标](../../../resources/www/icon/icon.png) | `d99a769c1` | `d8aeb49094211a77bd1eb78b5c3baa5fa54e2a0690124c311c2718a994c643ea` |

## 维护

新增或替换素材时，核对制作记录、资源提交和成品摘要，无法确认的部分标为未知。从本模块目录运行 `python -B packaging/test_asset_provenance.py` 可离线检查文件覆盖、重复条目、本地链接和 SHA-256。历史提交及制作记录的内容需另行复核。
