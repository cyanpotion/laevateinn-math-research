# 游戏画面与声音的来源

核对已取得的发行包时，先查看平台目录中 `README.txt` 的「画面与声音」。按同批 `SOURCE-MATERIALS.md` 或发布页标明的「游戏提交」打开该版的 `src/laevateinn-math-research/docs/asset-provenance.md`。若未标明游戏提交，请向提供方索取。同一个开发版号可能对应多次构建。

Windows 和 Linux 共用 79 份素材。用解压工具打开 `app/laevateinn.jar`，按表中路径可找到三张研究室图片、一张对话头像图集、十张选题卡图集、十张 F 牌、32 张学科立绘、九张场景和十三段声音。它们的路径与[游戏资源目录](../src/main/resources)中的相对路径相同。[打包脚本](../packaging/package.py)另从仓库根目录按原路径复制窗口图标。Windows 还附带一份多尺寸 ICO。

表中「资源提交」指仓库中可取到同一份成品的 Git 提交，可能早于本次游戏提交。核对 SHA-256 时，对解压出的单个文件或发行目录中的图标计算摘要。制作记录和文件摘要用于追溯来源，无法据此确认作者身份或授权范围。

## 配乐与报时

[录音与场景](music.md)和[配乐生成器](../tools/music/README.md)保留了制作流程。下表的制作提交包含可重建这些成品的无损分段、器乐生成参数和混音脚本。八首长曲和一首主题使用 Sound 原创器乐。序章、抽卡和金卡从中剪取。暮钟保留旧版六响混音，降低 3 dB。分段的 PCM 摘要见 [score.json](../tools/music/score.json)。

| 发行路径 | 本地记录 | 制作提交 | 成品 SHA-256 |
| --- | --- | --- | --- |
| `laevateinn/music/office.ogg` | [午后答疑](music.md) | `790ea0092` | `e0bc7f0bb6010bdd184c59dabc380344978495ec3a1c4c517e263c9dc175d261` |
| `laevateinn/music/morning.ogg` | [窗帘拉开一半](music.md) | `790ea0092` | `63bfe67e0ffb2b64c04fb55f487fede31c2224117bbc48bb0b4c59a6259d076c` |
| `laevateinn/music/shelf.ogg` | [两枚书签](music.md) | `790ea0092` | `43cbfb668017a1f01a87587abaebce6c6ad9be5c061ad5d33a07dc1c5e373a69` |
| `laevateinn/music/tea.ogg` | [茶还温着](music.md) | `790ea0092` | `c6b46b558d38835df98b7142ddb74e4ab8a10b531b45f550e5ea7e23df32a4a1` |
| `laevateinn/music/reading.ogg` | [阅览室](music.md) | `790ea0092` | `3acea84ab38bea0cd4979628b9001d817ed285643e34de859795bf65b4ca092c` |
| `laevateinn/music/margin.ogg` | [页边的空白](music.md) | `790ea0092` | `a6f61981177cec955620f64778b55cbb0b13b85abcdc053a27156f2d2f00eba6` |
| `laevateinn/music/proof.ogg` | [再想一行](music.md) | `790ea0092` | `66b8d59d3e3b9df174b72d61e88fe191e62d902c6aa60b527a517c201e3b63a6` |
| `laevateinn/music/lamp.ogg` | [桌灯下](music.md) | `790ea0092` | `66b9900c0e25b7bdbc74d2816f20277d809a918f0cf6db09efc513d7d0e238c2` |
| `laevateinn/music/theme.wav` | [纸和笔都有](music.md) | `790ea0092` | `b94464c74ce3d7682d2be34be1621e9ce32630ac009d7d649a70e9a091114c75` |
| `laevateinn/music/question.wav` | [你来了](music.md) | `790ea0092` | `b6c64d5c69bbcf7c09568e45d259ff295772e08e3c3fa4d082c03abeb293657c` |
| `laevateinn/music/draw.wav` | [翻开一页](music.md) | `790ea0092` | `9f43c763b7daa4942c33d0300ea2bd926ea656a499161239cf64c010ee6c791c` |
| `laevateinn/music/gold.wav` | [这一题](music.md) | `790ea0092` | `86713d097d325daab07245db83fb61d5ccd88d7c703145ff416e5c65a65dcabe` |
| `laevateinn/music/bells.wav` | [暮钟](music.md) | `790ea0092` | `a6a7d7e77149b76bb0be66907deadb1b1f5bdf4e6089600a22a90e32e2274209` |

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

## 学科立绘与卡池场景

先写 32 份[人物卡](characters/README.md)，依照学科年资确定造型，再用 OpenAI 图像生成工具制作单人立绘。八池群像和综合池大厅以立绘为参考，见[场景制作记录](draw-pool-art.md)。综合池的头像由客户端直接从单人立绘取图。

| 资源路径 | 制作记录 | 资源提交 | SHA-256 |
| --- | --- | --- | --- |
| `art/draw-pools/AC.png` | [math.AC](characters/AC.md) | `a4a7be635` | `97e5af957c331ceb6f34e58685052790df4e055119c6faf14515ffe007aac95d` |
| `art/draw-pools/AG.png` | [math.AG](characters/AG.md) | `a4a7be635` | `619460b44d945f6df4e1e93b3425aa53ba539f72a2a85cc5b382530b53bba8d3` |
| `art/draw-pools/AP.png` | [math.AP](characters/AP.md) | `a4a7be635` | `73c5201142f04c9811ecb6e46de10f1d4650e6adfe50c98f0f12b75f7b552eb1` |
| `art/draw-pools/AT.png` | [math.AT](characters/AT.md) | `a4a7be635` | `a54e99461200fe835b22009a5e046cd97a2d3041a6f46617ae5391c12398f58a` |
| `art/draw-pools/CA.png` | [math.CA](characters/CA.md) | `a4a7be635` | `182bb59e6ac255e23deab52a85da09bf9995974d8472a3574334eb4f12e47a7c` |
| `art/draw-pools/CO.png` | [math.CO](characters/CO.md) | `a4a7be635` | `29d15430137c929e7ddcc97940a7a7fe9017ee247c1f87ec069af4f639b9d537` |
| `art/draw-pools/CT.png` | [math.CT](characters/CT.md) | `a4a7be635` | `89d95304f895615858e8c788bc1c762ea1962301a82e223ac89a748481dbaa49` |
| `art/draw-pools/CV.png` | [math.CV](characters/CV.md) | `a4a7be635` | `e4bfb4065043559454ea324dcc9eb67a1bb5130c33843dfa14d83950761de8db` |
| `art/draw-pools/DG.png` | [math.DG](characters/DG.md) | `a4a7be635` | `2b71a0bde2e8cf26d6577886ff895e8f0889acc40e085c2263c6df898d5340df` |
| `art/draw-pools/DS.png` | [math.DS](characters/DS.md) | `a4a7be635` | `dc18be206e703c82dc69e7954b990190c5454ae9744f4a9cbeca3fce7c8161df` |
| `art/draw-pools/FA.png` | [math.FA](characters/FA.md) | `a4a7be635` | `f773741ee7b7f5926754b027ba015a910e8184f1f460aa461447bc3439131763` |
| `art/draw-pools/GM.png` | [math.GM](characters/GM.md) | `a4a7be635` | `7f1741e90ee4aacfadf4cec0f2209c7e5bb812aab3119ccdb6532d88ef8052c3` |
| `art/draw-pools/GN.png` | [math.GN](characters/GN.md) | `a4a7be635` | `961cb8057f3a8ffe39538c78d4a034e707af187ca91dd7c5f221b98515126a9f` |
| `art/draw-pools/GR.png` | [math.GR](characters/GR.md) | `a4a7be635` | `3750f25fb5c590e8036d60a48a7929f27a83cdb1f5cc9c26e1c61b512ce13a06` |
| `art/draw-pools/GT.png` | [math.GT](characters/GT.md) | `a4a7be635` | `846e9a15631b11166dcb8237175ef1ae7d6420011a9cab42c17f9642d2d2dda0` |
| `art/draw-pools/HO.png` | [math.HO](characters/HO.md) | `a4a7be635` | `eff323ccebb1afe0e3280f18ec5a4653d958954ac46280360547d2a78d5fcde3` |
| `art/draw-pools/IT.png` | [math.IT](characters/IT.md) | `a4a7be635` | `7f8f679b9fb39f0db6b109dc0e74ce0948f35dc105124baaa43796d337ff4c84` |
| `art/draw-pools/KT.png` | [math.KT](characters/KT.md) | `a4a7be635` | `0da637717478e987f866df0c6fb75c8e51f01985580800b26bd53b84be2d5e79` |
| `art/draw-pools/LO.png` | [math.LO](characters/LO.md) | `a4a7be635` | `f34a98b38a62e01df3cd2c0df9b9731108523fc12d5a56bf11da5bca8249cd36` |
| `art/draw-pools/MG.png` | [math.MG](characters/MG.md) | `a4a7be635` | `955cd12366f5f89e8e99d30e4f21c95a773c3a9e30a6b308aaca656c5da1d8a0` |
| `art/draw-pools/MP.png` | [math.MP](characters/MP.md) | `a4a7be635` | `b722793301987d345dd9671b36dc27e6a33837083e6297bc614aaa2ca73367b3` |
| `art/draw-pools/NA.png` | [math.NA](characters/NA.md) | `a4a7be635` | `2b46ef78b36199776bef46dca044193009b0ce3c65cf0367c4d05ac22465cdd6` |
| `art/draw-pools/NT.png` | [math.NT](characters/NT.md) | `a4a7be635` | `3882f7db0e25c9273379ab77d0330708f4896e1e287f0acbdeb06eb3c62393da` |
| `art/draw-pools/OA.png` | [math.OA](characters/OA.md) | `a4a7be635` | `3f1c2a52ef70d36c9dec2f86b6a5bb88febc6cad591a05b9b737a71e63f674ae` |
| `art/draw-pools/OC.png` | [math.OC](characters/OC.md) | `a4a7be635` | `e3f89827d6115011cdc26303f7c1194f018355314f76f4ce6e5b5a80b1be68e3` |
| `art/draw-pools/PR.png` | [math.PR](characters/PR.md) | `a4a7be635` | `7f3375637241e6770693192e3ccfb30958300b4ba61915e18b9ab77c8a1da6f2` |
| `art/draw-pools/QA.png` | [math.QA](characters/QA.md) | `a4a7be635` | `2ec49cad77360f0dbca9514459b5c9fbf7925988c7ccbac07e2a5fed043bf57f` |
| `art/draw-pools/RA.png` | [math.RA](characters/RA.md) | `a4a7be635` | `5b8d1dfd1224f81002d1c559307681dc2436b85845bb4a26b05151ceb3ce9e4b` |
| `art/draw-pools/RT.png` | [math.RT](characters/RT.md) | `a4a7be635` | `32c014a99e29160b2b650e2d619ce3ce57eed7f4d591a71824b0722fe2cd7c4e` |
| `art/draw-pools/scenes/ALGEBRA.png` | [ALGEBRA](draw-pool-art.md#场景制作记录) | `d75891959` | `cd7bae945af3a973f55632e0286ecace21bd13e0863fcd8897d9a31fb6896e21` |
| `art/draw-pools/scenes/ANALYSIS.png` | [ANALYSIS](draw-pool-art.md#场景制作记录) | `6215f3c90` | `87e18df3ba7f1b5f2bbcf2ac5427e1801ec2e1512f5d59ab6957d73c8335a259` |
| `art/draw-pools/scenes/APPLIED.png` | [APPLIED](draw-pool-art.md#场景制作记录) | `d75891959` | `b51e07a613fd0c851c7f912bda7afe56129db6038f3e320dabce219583d9cf9c` |
| `art/draw-pools/scenes/DISCRETE.png` | [DISCRETE](draw-pool-art.md#场景制作记录) | `d75891959` | `6845f9725d07fc0074cb4924c3efdba760000c6ced442fd11452b2adb5f1086b` |
| `art/draw-pools/scenes/GEOMETRY.png` | [GEOMETRY](draw-pool-art.md#场景制作记录) | `d75891959` | `a45c818a848ce0ca9561b6bc888f39dc63f01911616ffe5e1a85ae7f0eb739af` |
| `art/draw-pools/scenes/LOGIC.png` | [LOGIC](draw-pool-art.md#场景制作记录) | `d75891959` | `9f940ce9f9296591b42aa6b93e894a6981a7920e6f8362373f1dd0ffdfb649cd` |
| `art/draw-pools/scenes/MIXED.png` | [MIXED](draw-pool-art.md#场景制作记录) | `d75891959` | `0463bb8ae3efb7385480b0c4c81e34c544aafc323cbd95d95df1336168f0398b` |
| `art/draw-pools/scenes/NUMBER.png` | [NUMBER](draw-pool-art.md#场景制作记录) | `d75891959` | `ac9c511b96bf90e8ffef94a789a044420caf157f060a1fc0a77d7de311887fb4` |
| `art/draw-pools/scenes/PROBABILITY.png` | [PROBABILITY](draw-pool-art.md#场景制作记录) | `6215f3c90` | `02c18bcc57b0b03b073dd9c9e7fd3e7f123ef4a8e78b0cad624d961f28752350` |
| `art/draw-pools/SG.png` | [math.SG](characters/SG.md) | `a4a7be635` | `ceedcce65711283489cc9136145afe395f849b417d109ff4560cd72bcbbe2ca5` |
| `art/draw-pools/SP.png` | [math.SP](characters/SP.md) | `a4a7be635` | `62cf7aed07ccd29ba62fbb541afff89e74022d5af2ae4d5d5bca7630087906f9` |
| `art/draw-pools/ST.png` | [math.ST](characters/ST.md) | `a4a7be635` | `ebc3d2f16ce21a009b72d0b02f51fcd47dd06839a812a967f0b9124b571d2190` |

## 研究室与图标

三张研究室 PNG 的 `caBX` 数据均含 `OpenAI`、`ChatGPT` 和 `trainedAlgorithmicMedia` 标记。项目负责人于 2027 年 1 月 1 日确认三张图均由 ImageGen 生成。未独立验证签名或参考图来源。新增对话头像图集由内置 ImageGen 生成，该行以完整的 Git blob 对象名标识原图。

莱雯婷金色双环发夹由内置 ImageGen 按本作人物饰品生成。窗口和系统托盘使用同一份 256 像素 PNG，Windows 快捷方式另含九种尺寸。[制作记录与原图](art/gold-hairpin.md)列出完整提示词、转换方法和校验值。其他游戏使用的演示图标保留原样。

| 发行路径 | 本地记录 | 资源提交或对象 | SHA-256 |
| --- | --- | --- | --- |
| `art/studio.png` | [序章背景](prologue-script.md) | `922474abb` | `6aaceb72bfc5410fedef6e12746acc70e98268b3e6e8763d91e01229db7d01b1` |
| `art/studio-laugh.png` | [笑脸表情](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioCanvas.java) | `de44e9f86` | `a5b8e20aa3889b2eaf98c45deeeddc03e3ced8e51d3c1b2772927f6c68217feb` |
| `art/studio-puzzle.png` | [疑惑表情](../src/main/java/com/xenoamess/cyan_potion/laevateinn/StudioCanvas.java) | `de44e9f86` | `68c5363ac3a2f99596b45524ff5692144e1191840eb30c1bae88d1fd03320d37` |
| `art/studio-faces.png` | [对话表情](art/studio-faces.md) | `1ccaffe873c65fb5785c626e8091b3483d209ff7` | `1d67872f5fbf8a355481b11a0139698b003af4f11f79bfdb4178467b3a4714a1` |
| `resources/www/icon/laevateinn.png` | [窗口与托盘](art/gold-hairpin.md) | `5fc3e366f` | `38bb26d154a608cea488655abbb8a3a0cef0d6ebbec55c0513707d194d5b6137` |
| `resources/www/icon/laevateinn.ico` | [Windows 快捷方式](art/gold-hairpin.md) | `5fc3e366f` | `a35e78c52e269d26b38631b2cabd608e587d4b81786007fc591f3cc248d1e5a6` |

## 维护

新增或替换素材时，核对制作记录、资源提交和成品摘要，无法确认的部分标为未知。从本模块目录运行 `python -B packaging/test_asset_provenance.py` 可离线检查文件覆盖、重复条目、本地链接和 SHA-256。历史提交及制作记录的内容需另行复核。
