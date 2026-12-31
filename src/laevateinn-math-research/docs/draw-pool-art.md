# 数学学科立绘和选题卡池

按[人物卡目录](characters/README.md)的分组制作，人物卡先于本轮立绘存入版本 `3f22236ca`。原画以 OpenAI 图像生成工具制作，资源路径为 [art/draw-pools](../src/main/resources/art/draw-pools)。每个细分学科的文件名使用分类号后两位，例如 [math.CO](../src/main/resources/art/draw-pools/CO.png)。所有图片均为不透明横版 PNG。

## 单人立绘

每张立绘使用以下公共说明，再拼接[相应人物卡](characters/README.md)末尾的英文美术提示词。姓名、学科年龄、外观年龄和经历在人物卡中维护。首版游戏只展示人物形象和学科标识，人物设定留在仓库内。

> Create a unique fully original, all-ages anime RPG character illustration for a mathematics academy game. Wide cinematic landscape 16:9, full bleed. One female character personifying a mathematical subject. Depict her stated age. Elegant Japanese hand-drawn illustration, expressive jewel eyes, fine clean linework, painterly cel shading, rich cinematic rim light, confident face in sharp focus, intricate fabrics and embroidery, atmospheric depth. Wholesome academic fantasy, completely covered modest age-appropriate costume, focus on her face and academic prop. Close waist-up dynamic three-quarter portrait with her face centered at x=67% y=29%, her entire head including hairstyle in frame with margin above. Keep the left third quiet, atmospheric but evocative scenery with mathematical motifs, soft gold dust. One continuous environment. No text, letters, digits, watermarks, frames, UI or other people.

## 配图规则

揭牌、牌库与题卡详情都按题目实际的主学科配图，跨池抽到的题目保持自己的角色。题卡的级别取决于审核结果。学科不明或手录尚未归类时沿用卡面装饰。

群像制作使用本批 32 张立绘的接触印样，按照下表顺序每行四张排列。每个专属池全体主角出现在同一场景，「综合数学」池使用[星穹大厅](../src/main/resources/art/draw-pools/scenes/MIXED.png)和游戏中绘制的 32 枚头像徽章，逐一对应立绘。

|卡池名 · 原画主题|方向|画面|
|---|---|---|
|代数战棋 · [镜殿战棋](../src/main/resources/art/draw-pools/scenes/ALGEBRA.png)|[GR](characters/GR.md) · [QA](characters/QA.md) · [RA](characters/RA.md) · [RT](characters/RT.md) · [KT](characters/KT.md)|镜面古战场中的紫晶战棋，冷白制服、紫罗兰和铂金|
|数论星图 · [星轨花园](../src/main/resources/art/draw-pools/scenes/NUMBER.png)|[NT](characters/NT.md) · [AC](characters/AC.md) · [AG](characters/AG.md)|观测台花园、深蓝与星金、带刺的玫瑰花藤|
|分析协奏曲 · [潮汐协奏曲](../src/main/resources/art/draw-pools/scenes/ANALYSIS.png)|[CA](characters/CA.md) · [CV](characters/CV.md) · [FA](characters/FA.md) · [OA](characters/OA.md) · [SP](characters/SP.md)|海天泳池边的演奏会，波浪与透亮青蓝|
|几何茶会 · [无尽庭园](../src/main/resources/art/draw-pools/scenes/GEOMETRY.png)|[AT](characters/AT.md) · [DG](characters/DG.md) · [GN](characters/GN.md) · [GT](characters/GT.md) · [MG](characters/MG.md) · [SG](characters/SG.md)|无尽阶梯上的茶会，祖母绿、象牙白和黄铜|
|组合灯会 · [千桥灯会](../src/main/resources/art/draw-pools/scenes/DISCRETE.png)|[CO](characters/CO.md) · [IT](characters/IT.md)|朱红与金色的桥上灯会，红枫与连成图网的灯笼|
|概率之夜 · [落珠之夜](../src/main/resources/art/draw-pools/scenes/PROBABILITY.png)|[PR](characters/PR.md) · [ST](characters/ST.md)|午夜嘉年华，孔雀蓝、琥珀与落珠钉板|
|逻辑书塔 · [午夜藏书塔](../src/main/resources/art/draw-pools/scenes/LOGIC.png)|[LO](characters/LO.md) · [CT](characters/CT.md) · [GM](characters/GM.md) · [HO](characters/HO.md)|烛光照亮古籍，猩红缎带、靛蓝长袍与彩窗|
|应用数学号 · [追日飞船](../src/main/resources/art/draw-pools/scenes/APPLIED.png)|[AP](characters/AP.md) · [DS](characters/DS.md) · [MP](characters/MP.md) · [NA](characters/NA.md) · [OC](characters/OC.md)|穿过云隙的飞船，琥珀光、黄铜与石油蓝飞行服|

## 角色造型复核

32 位角色的旧稿先于人物卡入库。现用版的入库顺序是修订人物卡（`3f22236ca`）、更新 32 张单人图（`a4a7be635`）、加入八张学科群像和综合池背景（`d75891959`）。这些提交可用来核对版本先后，无法确定实际绘制时间。

`6215f3c90` 以对应群像为底图，分别按人物卡和单人立绘用 imagegen 修改两处造型。分析池右侧持铃的[欧佩蕾塔](characters/OA.md)改为齐刘海短发、白贝壳双夹、青蓝外套和海军领。概率池左侧掷骰的[普萝芭碧莉缇](characters/PR.md)改为蓝黑双环长发、银月发簪及金线孔雀蓝礼服。画面分别保留五人海滨乐团和双人嘉年华。综合池仍按 32 张单人图合成。发行文件可对照[素材摘要](asset-provenance.md)。

## 场景制作记录

图像尺寸均为 1672 × 941。立绘参考采用 `a4a7be635` 中的 32 张单人图。八个专属池以参考图和下列公共描述为基础，接上各池的场景说明，再列出上表角色在参考图中的行列和各自的外形要点。

> Using the attached contact sheet as a CAST reference ONLY, paint one NEW fully original panoramic 16:9 anime game event key visual. One continuous spectacular scene, NO collage, panels, type, lettering, UI, logos, captions, frames, math text or watermarks. Keep the pictured modest outfits for this new scene, preserve their individual faces, skin tone, hair colors, distinctive styling. Depict these female scholars at the exact indicated ages in their own modest, fully covered academy clothing, for an all ages educational game. Match the detailed premium Japanese RPG splash illustration of the references with exquisite jewel-like eyes, delicate linework, graceful anatomically correct hands, dynamic overlapping composition, soft rich painterly cel shading, emotional storytelling, theatrical lighting. Make a joyful moment of real interaction with varied expressions, sharing an activity, all faces clearly seen at the same time. Stage ALL heads large and distinct, waist-up, staggered interlocking close group in the CENTER AND RIGHT of the frame (faces between x=37% and x=90%, y=15% to y=52%). The left 30% MUST be quiet darker atmospheric scenery, and the bottom third only scenery / torsos / props, no faces there. List below is exhaustive. ONLY these characters appear, each ONCE. No extras, no duplicates.

**镜殿战棋**

> A royal game of living symmetry in an ancient battlefield now transformed into a giant amethyst crystal chessboard, fractured Roman colonnades, storm clouds parting with violet sunlight. Five brilliant commanders in ornate white & graphite and lilac academy dress uniforms, epaulettes and capes, moving the same translucent, glowing polyhedral chess pieces around a single enormous, rotating hexagonal crystal standard. Diagonal tension, heroic low-angle, smiling rivalry.

**星轨花园**

> On a high mountain orbital observatory rooftop at midnight, THREE astrophotographers at a telescope adorned with climbing roses are plotting a comet. Flowing deep lapis and gold astronomical cloaks, luminous roses. They connect stars of gold on a square lattice to form an elegant spiral of primes that curls up towards a galaxy. A delicate luminous cubic curve winds through them. Overwhelming lapis starfield, intense gold constellations and shooting stars, glitter and wind in their hair.

**潮汐协奏曲**

> An airy midsummer rooftop infinity swimming pool that appears to merge into the sparkling ocean. Five musicians in formal long-sleeved navy, white and turquoise concert dress on a poolside stage, harmonizing a beautiful concert. One plays a glowing harp, one conducts, one plays bells, one carries a silver flute, and another sits at a large zither. Elegant rolling sine waves rising from rippling water merge into caustics and a prism rainbow, white sails, light cyan sunlight and playful splashes.

**无尽庭园**

> A sunlit greenhouse garden afternoon tea party on an Escher-inspired endless stair terrace of an ivory palace, plants, butterflies and flowers. SIX elegant scholars in emerald, ivory, golden garden dresses. They gather socially around ONE tea table with fine floral porcelain, trellis cakes and folding chairs in one cohesive scene. The centerpiece: a giant twisted golden Mobius pastry stand, gold ribbons and a floating translucent wire frame torus. Warm honeyed sunshine, lush greenery, magical perspective.

**千桥灯会**

> A joyful autumn lantern festival, a lantern craftswoman and a teenage signal operator in coordinated embroidered vermilion and gold ceremonial coats light a single ginkgo leaf lantern, standing together on an ancient stone bridge, maple leaves and fluttering striped banners. A network of golden lit lanterns linked between the islands and bridges behind them forms a planar graph. A sequence of golden pulses travels along the threads. Bright glowing tangerine sunset.

**落珠之夜**

> A playful Belle Epoque clockwork carnival night. Two scholars in coordinated fully covered peacock teal and amber Art Nouveau formal suits, one tossing a die into the air, the other holding a gold ticket and laughing, light reflecting in her eyes. Towering mechanical Galton pinboard behind them with streams of gold balls falling among brass pegs and collecting in the unmistakable bell curve shape. Jewel-tone teal and amber, distant out-of-focus Ferris wheel.

**午夜藏书塔**

> A candlelit midnight mystery adventure in the heart of a gothic library. Four women scholars in indigo, ruby and gold scholastic gowns are unlocking one enormous illuminated medieval manuscript together. Folding-paper crane origami glows above the open book, nested luminous stained glass circles, and an elegant proof tree of branching ivory light. Scarlet and ultramarine, luminous floating candles and moths, hushed intrigue.

**追日飞船**

> A cinematic adventure in the open cockpit of an enormous steam-powered airship high above sunlit clouds. Five women engineers in coordinated petrol blue, saffron, graphite flight jackets and brass goggles plot an intricate flight route on a luminous shared amber holographic contour map, dials and a gyroscope. Coral sunrise, soaring brass wings, wind, one points into the distance towards a glowing butterfly-shaped double-scroll trajectory.

**综合池**

> Original richly painted wide 16:9 anime fantasy RPG all-subjects festival background. Silent night inside the academy's celestial grand hall. Use reference for architecture, palette and atmosphere. NO PEOPLE in this image, we will set all thirty-two original portrait medallions over it dynamically. Enormous midnight-blue glass ceiling canopy, dormer silhouettes, a sweeping gold-armillary ring forming a dramatic arch over a star-swept teal nebula, fine gold star charts, softly glowing orbits, astronomical instruments and lanterns around the outer edges only, small gold sparkles like fireflies over a polished marble floor with a luminous meridian at the bottom edge. Inner area deep rich teal and darkest blue with restrained ambient light and mist, suitable for portrait placement. One continuous atmospheric landscape. No frames, captions, game UI, text, portraits, no grid.
