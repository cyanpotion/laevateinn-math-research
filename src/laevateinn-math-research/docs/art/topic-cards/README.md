# 选题卡视觉试样

[直接对比十套 F 废牌](index.html#F) · [F 底图总览](discard.png) · [F 废牌绘图记录](discard-prompts.md)

在本机用浏览器打开 [index.html](index.html)，可切换 A、B、C、D、F、X，对比十套样式。点「全部卡面」可查看十套共 60 张正面。点击 F 卡查看完整题名、问题和落选原因示例。还可试读长题、对比牌背或重播揭牌。页面只使用本地资源和示例题，不读取存档。

**旧版静态对照图**保留了加入 F 之前的样式，包括[十套同题对比](ten.png)、[五十张正面](compare.png)和[十种牌背](backs.png)。最新六种正面请看交互预览。

十套使用相同的示例题，卡片按当前游戏揭牌时的 224 × 278 逻辑像素排版。长题试样手工标了断行位置，正式游戏需要按实际字体动态换行。A、B、C、D 依靠字母、色彩与图案区分。F 表示有题目内容的落选题，含冻结题，X 只标记手录来源。游戏内可[查看和捞回 F 废牌](../../thought-pool.md#查看和捞回-f-废牌)。每套的牌背一致，揭晓前看不出等级。

| 方案 | 正面 | 背面 |
| --- | --- | --- |
| 01 晨昏学院 | 钟楼、雪峰、秋桥、灯塔、玻璃温室。题名放在风景下方的暗部 | 图书馆的拱窗 |
| 02 星轨秘仪 | 星仪刻度与曲线，中央图形随题目改变 | 共同的星盘 |
| 03 植物手札 | 方格纸、压花、斜贴的纸胶带 | 叶片围成的印记 |
| 04 构形书系 | 高对比字母、几何版画、左对齐标题 | 单色环面线图 |
| 05 山水尺素 | 山水留白、竖排题名、朱文印记 | 月门与松枝 |
| 06 流光花窗 | 彩色玻璃拱窗与菱形字徽 | 八芒星窗 |
| 07 纸间来客 | 纸雕小动物与齿孔邮票 | 纸船 |
| 08 几何蓝图 | 网格、几何投影与尺寸线 | 叠层几何 |
| 09 棱光标本 | 暗底与折射光，晶体悬在中央 | 晶体中的立方体 |
| 10 午后黑板 | 粉笔图形、木框与板书 | 手绘花纹 |

F 卡直接读取[游戏资源目录](../../../src/main/resources/art/topic-cards/discard/)下十张 224 × 278 的 PNG。请保留页面与资源目录的相对位置。其余卡面与牌背用五张插画图集配合 SVG 和 CSS 绘制，其中 02、03、04、08 和 10 使用矢量图。图形与色彩只辅助辨认，不作为研究证据或难度判断。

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

## 山水尺素插画

[场景图集](ink.png)由内置 imagegen 工具一次生成。以下为原始提示词。

```text
One precisely aligned 3-column 2-row texture atlas of six independent SQUARE illustrations for a mathematical research tabletop game. Landscape canvas W:H=3:2. No padding, margins, dividing lines or gutters. No writing, letters, logos, numbers, titles or UI elements, no people. Every panel touches its neighbors exactly at x=1/3 and 2/3 canvas width and y=1/2 canvas height. The pictures have to read clearly as small icons. Six delicate Chinese shanshui landscape woodblock and ink wash paintings on softly fibrous pale ivory paper, focused brush lines and a single expressive splash of spot colour per piece. All scenes are high key and each fades softly into unpainted ivory near the bottom. Intimate lyrical sense of scale and a few elegant flying birds. No borders. Within each picture keep the subject on the right-hand side. Top left: golden ochre peaks with a lone gnarled pine on a precipice beneath a luminous round ochre sun, bright gold leaf accents. Top middle: snow-covered crag in cool blue-gray ink and a pair of red-crowned cranes flying through pearl winter sky. Top right: burnt sienna maple branches over a single-arch stone bridge in the autumn mist. Bottom left: dark charcoal bamboo silhouetted over a fishing boat and rippling water, monochrome. Bottom middle: luminous turquoise waterfall tumbling down jade mountains into a pale celadon pool, misty rocks. Bottom right: masterwork of a round moon gate and pine branches overlooking a still lake with an elegant pagoda in the distance, muted grey-green wash. No seals, absolutely no calligraphy or text.
```

## 流光花窗插画

[场景图集](glass.png)由内置 imagegen 工具一次生成。以下为原始提示词。

```text
One precisely aligned 3-column 2-row texture atlas of six independent SQUARE illustrations for a mathematical research tabletop game. Landscape canvas W:H=3:2. No padding, margins, dividing lines or gutters. No writing, letters, logos, numbers, titles or UI elements, no people. Every panel touches its neighbors exactly at x=1/3 and 2/3 canvas width and y=1/2 canvas height. The pictures have to read clearly as small icons. The entire canvas is an intensely luminous jewel-toned leaded stained glass window in an art nouveau university, elegant symmetric arcs, sculpted antique brass cloisons enclosing vivid enamel textures. Stunning decorative poster design, balanced bold simple icons, dark ink outlines. Each square has one large perfectly legible central motif, no lettering or figures. The imagery reaches the edges with no frames and glows as if lit from behind. Top left: magnificent golden-orange radiant sun with stylized swirling golden rays on deep sapphire. Top middle: sweeping silver crescent moon surrounded by pearly clouds and silver stars in cobalt blue. Top right: large copper red maple leaf set against amber and garnet tesserae. Bottom left: majestic raven in profile, black and graphite faceted wings against stormy smoke-grey glass. Bottom middle: turquoise dragonfly, opalescent iridescent aqua wings spread against deep emerald enamel. Bottom right: an ivory eight-pointed star with a symmetrical tracery of dark teal intertwined vines and tiny round pearls. Strict 3-by-2 grid.
```

## 纸间来客插画

[场景图集](folded.png)由内置 imagegen 工具一次生成。以下为原始提示词。

```text
One precisely aligned 3-column 2-row texture atlas of six independent SQUARE illustrations for a mathematical research tabletop game. Landscape canvas W:H=3:2. No padding, margins, dividing lines or gutters. No writing, letters, logos, numbers, titles or UI elements, no people. Every panel touches its neighbors exactly at x=1/3 and 2/3 canvas width and y=1/2 canvas height. The pictures have to read clearly as small icons. Six charming handcrafted cut-paper diorama animals folded from thick matte art paper, a collectible set. Strong origami creases, visible tiny fibers, crisp angular silhouettes, friendly and expressive. Warm studio light, subtle paper shadow, soft off-white warm eggshell seamless background in each tile, NO horizon, absolutely no environmental objects or scenery. Editorial premium product photography meets Japanese paper craft. Each animal is isolated in a single cell, centered, takes 70% of the square. Top left: a sunny golden origami crane in flight with sweeping folded wings. Top middle: a curled-up pearly silver-blue origami arctic fox with pointed ears and a large white-tipped tail. Top right: russet burnt orange origami squirrel holding a small acorn. Bottom left: charcoal black origami cat with yellow eyes sitting upright and curling its tail, three-quarter view. Bottom middle: a graceful mint jade and cyan origami butterfly with spread wings. Bottom right: a cream paper sailboat on one folded pale teal wave. No symbols, no writing. The output is one exact 3x2 atlas.
```

## 棱光标本插画

[场景图集](crystal.png)由内置 imagegen 工具一次生成。以下为原始提示词。

```text
One precisely aligned 3-column 2-row texture atlas of six independent SQUARE illustrations for a mathematical research tabletop game. Landscape canvas W:H=3:2. No padding, margins, dividing lines or gutters. No writing, letters, logos, numbers, titles or UI elements, no people. Every panel touches its neighbors exactly at x=1/3 and 2/3 canvas width and y=1/2 canvas height. The pictures have to read clearly as small icons. One dramatic premium high-gloss 3D render sheet, cinematic studio product macros of fantastical mathematical jewels against near-black ink backgrounds with small floating sparks. Deep refraction, caustics, crystalline materials, contrasting dark sections and glowing highlights, elevated futuristic graphic minimalism. Each self-contained floating object is centered, palette varies by cell, no floor. Centered, fully visible, no borders. TOP LEFT magnificent luminous golden metallic intertwined Möbius knot with facets of glowing amber, warm golden rays. TOP MIDDLE silvery chrome icy-blue hollow gyroid sculpture floating, moon-silver glints. TOP RIGHT a copper-orange dodecahedral hollow brass wire cage with a smaller copper crystal core. BOTTOM LEFT a black obsidian floating octahedron, sharp platinum edges, graphite smoke, sparse white sparks, monochrome. BOTTOM MIDDLE an iridescent translucent aqua glass torus wrapped with a delicate transparent helical tendril, seafoam and pink spectral dispersion. BOTTOM RIGHT one translucent white floating nested cube with gold edges and mysterious glowing little star at its core, charcoal background and a circular fine orbit. Strict 3-by-2 grid. No overlay.
```
