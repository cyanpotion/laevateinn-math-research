# 选题卡视觉试样

在本机用浏览器打开 [index.html](index.html)，即可试读长题、对比牌背、重播揭牌或点击查看完整题名。页面使用本地资源，不读取存档。也可以直接查看[正面对照](compare.png)和[牌背对照](backs.png)。

四套使用相同的示例题，卡片按当前游戏揭牌时的 224 × 278 逻辑像素排版。长题试样手工标了断行位置，正式游戏需要按实际字体动态换行。A、B、C、D 依靠字母、色彩与图案区分，X 只标记手录来源。为便于比较，这里把手录卡与四档抽取卡并排展示。每套的牌背一致，揭晓前看不出等级。

| 方案 | 正面 | 背面 |
| --- | --- | --- |
| 01 晨昏学院 | 钟楼、雪峰、秋桥、灯塔、玻璃温室。题名放在风景下方的暗部 | 图书馆的拱窗 |
| 02 星轨秘仪 | 星仪刻度与五种曲线，中央图形随题目改变 | 共同的星盘 |
| 03 植物手札 | 方格纸、压花、斜贴的纸胶带 | 叶片围成的印记 |
| 04 构形书系 | 高对比字母、几何版画、左对齐标题 | 单色环面线图 |

候选稿与游戏渲染分开。插画用同一张本机图集，文字和徽记独立排版。其他三套用 SVG 绘制。图形与色彩只辅助辨认，不作为研究证据或难度判断。

## 晨昏学院插画

[场景图集](campus.png)由内置 imagegen 工具一次生成。以下为原始提示词。

```text
Use case: stylized-concept
Asset type: One seamless, strictly aligned 3-column by 2-row atlas of SIX full-bleed painted landscapes, each a square, for a scholarly fantasy game's illustrated card headers. Canvas 3:2 landscape. Exactly equal cells touch edge to edge, absolutely NO margins, frames, lines between images, titles, badges, lettering, icons, UI, numerals or text. Each of the six scenes should be different and unmistakable when tiny.
Style: premium hand-painted anime adventure background art, hazy mountain air, painterly gouache with delicate luminous accents, dramatic backlighting, tiny cozy warm lights, elegant sweeping silhouettes, deep dark foreground framing expansive skies. Old romantic European university in the Alps. No characters. Keep the main subject centered in the middle half vertically, with bottom 25% mostly darker, quiet foreground.
TOP LEFT: Gold and honey sunrise, central dramatic university clock spire with glowing openwork golden armillary sphere on top, windswept sunlit clouds, distant birds, pale sun disc.
TOP MIDDLE: luminous pearl blue moonlit snowy mountain peak rising above silver mist sea, big full moon behind, delicate ice stars, black firs.
TOP RIGHT: copper autumn light, an impossibly tall ancient stone arched bridge connecting sheer ochre cliffs, river below, orange maple leaves.
BOTTOM LEFT: monochrome moody slate storm clouds and layers of graphite grey coastal mountains, a single small lighthouse with one tiny light on a rocky promontory.
BOTTOM MIDDLE: electric mint-turquoise aurora and a few lavender lights in deep teal sky over a luminous crystal glass conservatory dome, lake reflections.
BOTTOM RIGHT: enchanted dark emerald forest and starlit indigo sky seen through a gothic arched university library window with sunlit books and fireflies.
This is ONE texture atlas. Grid seams precisely at one-third, two-thirds width and half height. No labels, no logos, no borders.
```
