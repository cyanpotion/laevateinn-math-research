# F 废牌绘图记录

使用内置 imagegen，逐套以游戏原有牌组图集为参照。每套生成一个新正面，缩放到 224 × 278 并沿用原 D 牌的外轮廓透明度。题名由游戏动态排版。

![十套 F 牌](discard.png)

## campus

```text
Use case: illustration-story. Create ONE single full-bleed portrait game card face. Aspect ratio 224:278 (close to 4:5), upright, perfectly flat, edge-to-edge, the whole canvas IS the one card.
Input image: the wide strip is only a design reference. Match the format, brightness, palette and details of the FOURTH dark slate-gray card from left. Produce one NEW portrait card only. Never output the strip, a row, a contact sheet, a card back, multiple cards, or a mockup.
Keep the exact design language of that single gray card. Delicate double silver filigree border flush to the canvas edges, softly rounded top and bottom corners, tiny silver leaf flourishes in the upper right and both bottom corners, extremely narrow outer margin dark charcoal. At top left, touching the top edge, a pale cool grey hanging flat pennant with a shallow pointed V tip and thin black outlines spans x=5% to 22%, tip at y=20%. Inside it center one large crisp black classic serif uppercase "F". This is the ONLY lettering in the whole image. No other letters, symbols of writing, numerals, signatures, watermarks or brands.
Original illustration ONLY in the top half. Steep old Gothic university campus after a storm, dark slate blue evening. A single forlorn folded white paper airplane, slightly crumpled and rain-soaked, rests conspicuously on a rain-glossed stone parapet near center foreground at y=39%, occupying about a quarter of the width. In the middle distance a moody Gothic college quadrangle with a spired stone tower on the right and a few tiny warm amber window lights, soft rainy mountain silhouettes, silver break in the heavy dark clouds. Quietly wistful, poetic image of a lost idea. No people, lighthouse or ocean. Richly painted fantasy landscape realism, dramatic light and fine atmospheric brushwork as in the reference, readable at thumbnail size.
IMPORTANT Layout: Begin a soft fade down to flat dark blank charcoal navy (#181d25) at 44% of height, reaching uniformly flat solid color by 53%. LEAVE THE ENTIRE LOWER 47% EMPTY, plain solid charcoal navy like the fourth reference card, for the game's overlay. No landscape, objects, texture, lighting, panels or lettering here. Only the reference thin perimeter border and the small footer divider are allowed here. The divider centered at exactly 83% of canvas height is a tiny silver four-point star flanked by two hairline silver horizontal strokes, combined width 43%. Make the single card fill all four edges, no surrounding background or outer whitespace.
```

## orbit

```text
Use case: stylized-concept
Asset type: one finished portrait game card FRONT, full bleed 4:5 portrait (224:278 ratio). Output exactly ONE single F card filling the entire canvas. Front-on flat rectangular graphic, all four edges touch the canvas. No mockup, no surrounding space, no sheet, no collection.
Input image: the horizontal strip is a style and layout reference only. Use precisely the palette, proportions and fine strokes of the fourth, silver-gray card. Recreate its single-card template with a new astronomical drawing and new letter.
Background: matte, near-black midnight navy throughout, #111821 at top fading to #08121c at bottom. Very fine muted cool silver-gray ink #bbc6d0. Clean restrained vector celestial engraving, sparse and elegant, no glow, no objects in perspective.
Frame: slender double hairlines at the very edges, small clipped corners, tiny four-point stars at lower corners. Top-left letter at 11% width and 9% height with the same scale as on reference, pale silver classical Roman serif, clearly legible. The ONLY text in the whole image is one capital "F".
Illustration confined to the TOP HALF: like the reference, center the circular astrolabe at x=50%, y=27% of the card. Diameter 52% of card WIDTH, 42% of HEIGHT. A fine calibrated ring with small unnumbered ticks, tiny four-point silver stars at north and south, a long slanted ellipse with two twinkling satellites, sparse pinpoints like the reference. Unique interior drawing for this lost-orbit card: three delicate concentric orbital arcs around a small dark void peel open towards the lower right, one silver four-point star gently slipping out of the broken orbit with a short, fading dotted trail. Aim for simple poetic geometry and quiet loss. Do not copy the infinity wave. All astronomy artwork MUST END at halfway down the card.
Bottom half: preserve the entire empty dark navy title and footer area of the reference. Totally clean unbroken negative space from 53% to 82% of height, then the short horizontal hairline interrupted by a tiny four-point silver star at center at 83% height. Leave the remaining footer empty too. No captions, no numbers, no additional letters, no watermark, no white margins.
```

## paper

```text
Use case: illustration-story. Game art. Render EXACTLY ONE standalone portrait botanical specimen card front, full bleed edge to edge, aspect 224:278 (4:5 vertical).
Image 1 is a style and layout reference atlas. Isolate the design language of one individual card (fourth tile from left). Output a single new card only. Do not copy the atlas, row, multiple panels or card back.
Use the same pale warm ivory graph paper covering the entire canvas, very light muted beige square grid (11 squares across, 14 tall), gentle darker cream tint to the right, two thin offset hairline slate-gray rectangular borders a few percent inside the four edges, square corners, flat orthographic graphic with no exterior.
Text (verbatim): "F". Place a single large elegant italic high contrast dark slate serif capital F inside a thin round outlined stamp with a fine dotted outer ring, centered at x13%, y13% from the top left. Stamp diameter is 18% of the card width. Absolutely no other letters, numbers, words or handwriting.
In the top half alone, design a NEW pressed specimen: a partially dispersed dandelion seed head, its few last airy cream parasol seeds drifting softly to the upper right, one or two muted olive serrated leaves, curved fine stem rising from lower left of the specimen at x36%, y46% toward its head at x52%, y23%. Short diagonal strip of translucent warm grey paper tape across the stem base at y42%. Strong graceful shape and clean dark ink contours, flat dusty slate blue-green and muted grey-green color fills, simple drawn veins, restrained detail, same scale, gentle poignancy and crisp flat graphic style as reference, readable at tiny game scale. No berries.
Keep the entire lower half from y50% through the bottom as quiet empty pale cream grid paper for a future title. Only one delicate horizontal slate hairline broken in the middle by a tiny four-point star, centered at y83.5%, exactly like the reference. Blank footer below that. No other illustrations in this area. No watermark, shadow, table, mockup, framing whitespace, logos or brands.
```

## print

```text
Use case: stylized-concept
Asset type: flat 2D game card front, full bleed, one portrait rectangle in 4:5 aspect ratio (224 units wide and 278 units high).
Reference image 1 is a sheet of six different examples, for style only. Create ONE NEW SINGLE PANEL filling the entire canvas. Use exclusively the dark charcoal fourth panel's background color, flat print vocabulary, font, layout and line weight. No sheet, no multiple panels, no white margins, no perspective mockup.
Fill the entire canvas edge to edge with solid dark cool charcoal #30343D. At upper left put the only text, verbatim "F", uppercase bold Helvetica sans serif, warm ivory, aligned like the reference letters. Left offset 7% of width and cap top at 5.4% of height, cap height 15% of height. No container.
To its right, centered around 64% across and 24% down, draw a new beautiful mathematical string-art guilloché of precise fine ivory lines. About twenty identical elongated ellipses smoothly rotate around a circular void, forming a delicate incomplete orbital rosette with a wedge missing at lower right. One detached ellipse drifts gently away from that gap like a lost petal. Flat, crisp, elegant optical geometry. Keep every ellipse above the horizontal midpoint, clear of the F. Do not copy the fourth example's wave.
Match the fourth panel's two thin muted warm grey horizontal rules from 7% to 93% of width at 50% and 83.5% of height. The large title field between the rules is entirely empty dark charcoal. The footer below the second rule is also empty except the same tiny four fine vertical decorative printer's bars at far lower right. Keep all backgrounds the same perfectly flat solid charcoal.
Strictly one visible letter F in the upper left and no other text, numbers, labels, logos or signatures. No frame, gradients, shadows or texture.
```

## ink

```text
Create ONE portrait 4:5 image filling the entire canvas edge to edge, an original F card face for a Chinese shan shui ink-wash game. A single flat rectangular card texture, straight-on and full bleed, no surrounding margins or tabletop, no mockup. The uploaded horizontal strip is strictly a style reference for one card, especially its fourth tile with the bamboo. Do not reproduce the strip or any other cards. Output just one F face.

Match that fourth card's warm light ivory rice paper (#f9f3de) ground, delicate hand-painted charcoal and grey ink wash with airy pale mist, and minimal thin corner brackets inset 3% from the edges. At the top right copy the fourth tile's small near-square solid dark charcoal badge at x75–92%, y2–18% of the canvas. Its only text must be the one perfectly legible upright white capital serif letter “F” centered in the badge. No other letters, characters, digits, calligraphy, logos, or watermarks.

Paint a fresh, restrained elegy for something lost in the upper half: a single softly drooping spent lotus seedpod on a thin curved stalk above one dark dry-brush lotus leaf entering from the right, one small detached pale petal drifting on the still lake below the pod, gently spreading fine concentric ripples. Hazy overlapping distant mountain silhouettes receding to the left, two tiny distant birds high on the left. Monochrome grey ink with soft bleeds and spare dry brush textures throughout, the same luminous ivory paper showing through. Quiet, poetic and tender. No bamboo, boat, people or buildings. Place all of the illustration strictly in the upper half, fading to paper by 52% of image height. Keep the entire lower 47% clear empty pale warm ivory paper for the game to fill in later. Match the reference footer with a very faint thin horizontal grey hairline at 83% height, and a tiny vermilion square with abstract geometric ornament in the bottom left, no writing. Small grey L-shaped corner hairlines at the four corners like the reference. No thick frame. Only one portrait game card, with a single “F”.
```

## glass

```text
Use case: stylized-concept
Asset type: flat portrait game card FRONT, one card only, target ratio width 224 by height 278 (approximately 4:5 portrait). Full bleed. Straight-on, orthographic, card touches image edges. No white margin.
Reference image: the uploaded horizontal atlas is a style and exact layout guide. Use the FOURTH panel from the left as the template for a single new card. Return ONLY the new individual card. No atlas, no sheet, no other cards.
Subject: a luminous solitary lilac glass petal drifting down from a partially visible violet flower at the upper left, over curling pearl-gray wind currents against dusky blue-violet glass. A quiet sense of letting go. Strong readable petal silhouette. Create an original illustration entirely in jewel-like cathedral stained glass with faceted marbled translucent panes, black leading and fine polished antique gold filigree between the panes. Match the fourth panel's restrained cool values. No birds.
Composition: reproduce the exact silhouette and proportions of the fourth card. One pointed Gothic arch rises to the top-center apex. The upper corners OUTSIDE that arch are solid pure black. Thin silver double-line border follows the arch and runs very close to the left, right and square bottom edges. Confine ALL stained-glass art to the shallow arched upper 42 percent of the image. Finish the art with a fine double silver curved line that dips down very slightly towards the center of the card. Center a single pale silver-lavender square diamond badge at x=50%, y=46% where the art meets the plain dark body. Diamond width 23% of card width. Fine dark double outline. In the diamond print one large crisp upright black bold classic serif capital letter "F" perfectly centered. This is the ONLY text anywhere on the card.
The full lower half of the image below that badge is a clean, absolutely flat UNIFORM midnight navy (#101925) empty field for later game text, with slim silver hairline side borders only. At the very bottom, copy the discreet tiny silver horizontal line and central downward triangle ornament of the reference. No internal boxes, captions, symbols, stars, patterns, shading or other graphics in the blank field. No text except the single "F", no brand, no logo.
```

## folded

```text
Use case: illustration-story
Asset type: One single portrait game card face, aspect ratio width:height = 224:278 (near 4:5). Fill the entire rectangle with the card design, flat front view, full bleed. Exactly ONE card only.
Input image: a reference strip of existing card styles. Take the FOURTH card alone (the one with the dark cat) as the visual layout and color guide. Draw a NEW matching single card featuring a different animal and the rank F. Never reproduce the strip, side cards, other ranks, or card back.
Subject: A solitary, wistful origami lop-eared rabbit in muted smoky blue-gray textured paper, with one soft dusty pink inner ear folded down and a small ivory folded tail. A faceted paper head tilts down to the left toward the floor, a tiny closed ink eye, paws tucked in, as if quietly left behind. Iconic clear silhouette, delicate and endearing. Carefully shaded angular triangular planes with real paper grain and softly bounced light, like the reference animals. Warm, barely visible diffuse peach glow and soft contact shadow underneath.
Layout: Single centered rabbit large in the TOP HALF of the card, from 5% to 50% total height. The warm pale cream ivory paper of the fourth card extends seamlessly to all four edges. Top left: one solid dark charcoal-slate circular medal, diameter 14.5% of the card width, centered at x=14.7%, y=12%. Inside it a crisp, large white bold Roman serif capital “F”. At the upper right match the delicate taupe two concentric circles and three wavy cancellation lines, without lettering. Around the perimeter a fine dark slate dotted stitched border, inset only 3.5% from the edges, with subtly clipped corners and tiny postage perforation marks on the two vertical outer edges as in the reference.
Preserve the entire lower half for game UI: absolute empty, pristine pale warm ivory from 53% height down, NO illustration or text. Only a thin dashed slate horizontal separator at 81% of height, then one tiny four-point star near each lower side at 89% height framing the blank footer, exactly like the fourth card.
Text (verbatim): “F” once, centered in the top left badge. Absolutely no other letters, characters, numbers, watermark, logos or brands. No surrounding surface, exterior margin, perspective, panel, additional cards or white padding.
```

## plan

```text
Use case: stylized-concept
One finished portrait playing card FRONT, a single full-bleed 4:5 image (224:278 design ratio). The entire canvas IS the printed face. Image 1 is a style and layout reference strip only. Output precisely ONE new F card in the visual family of the fourth face in Image 1. No row of cards, no presentation space, no perspective mockup, no external margin.

Match the fourth face's flat engineering blueprint style and palette exactly. Continuous deep Prussian blue drafting paper, subtle regular fine slightly lighter blue square grid running across the whole image. Flat, precise, very thin desaturated pale steel-blue ruling and wirework. Slim rectangular keyline inset 2.5% from all edges, square corners.
Upper left anchored directly against the inner frame corner, a flat pale steel-blue square badge, width 18% of card width. Center one dark navy bold uppercase sans-serif letter "F" inside the badge. This F is the only text anywhere. No dimensions, additional letters, numerals, captions, logos or watermark.
Original geometry vignette confined strictly to top half. Center at x57%, y27%: delicate pale steel-blue isometric drafting diagram of a larger wireframe cube with one small corner cube missing. Its detached little cube has drifted gently away to the upper right along faint dotted construction lines, leaving a visible empty notch. A quiet image of a misplaced piece. Clean solid fine edges, dashed hidden edges, subtle axial crosshair guides, transparent faces. Use a tiny diagonal tick at either end of the slender vertical dimension line left of the drawing, as in the reference. No sphere.
A single thin horizontal rule from frame edge to frame edge at 52% height. Below this is EMPTY deep blueprint blue graph paper with only the same very subtle grid, reserved for game UI. Second horizontal rule at 85% height. Below it a blank footer strip, with a narrow cell partition on its far right at x71% containing the tiny thin-line angular twin peak drafting icon from the reference. No other marks or illustrations below the first horizontal rule. Crisp flat graphic, no gradients, glow, grain, shadows, distressed effects, bevels or physical scene.
```

## crystal

```text
Use case: style-transfer
Asset type: a SINGLE portrait game card face, straight on, flat 2D asset, 4:5 aspect ratio (width 224 height 278). Render one single card filling the entire canvas edge-to-edge, no margins.
Image 1 is only a style and placement reference, a spritesheet. Match the design and proportions of one individual face from that sheet. Output exactly ONE new card, NEVER a sheet, row, pair, grid, board, or mockup.
Design: solid very nearly black #060709 background all the way to the edges. Four delicate thin pastel corner brackets inset 5% horizontally and 4% vertically shaped just as in the reference, short thin angular diagonal ticks at upper right as a decorative motif. Tinted pale silvery lilac. The ONLY text anywhere is one glowing uppercase italic bold sans serif "F" in very pale lavender, in the upper LEFT corner inside the bracket, centered on x12%, y11%, letter height 7% of the canvas. Clear and legible.
Upper illustration: at x50% y27% a single three-dimensional, delicate transparent amethyst crystal rosette with faceted pointed petals arranged in stark geometric radial symmetry, one prism petal broken away from the lower right, suspended alone just below the gap with two glinting flecks. Quietly wistful and lost. Hard polished facets, pale violet and silvery internal reflections, precise bright pinpoints, delicate spectral refraction, restrained soft light on black, luxurious realistic optical crystal render with deep shadows like the reference. The entire gem and every fragment occupy ONLY the top half, between y4% and y51% of the canvas, about 60% canvas width.
Lower layout: From 53% height down to the bottom, leave the flat near-black EXACTLY EMPTY, as in the single reference face. Only the same fine faint hairline horizontal divider at y82% running from x12% to x88% with one tiny luminous lilac four-point sparkle centered on it and the slender lower corner brackets. Absolutely no additional objects, text, numbers, symbols, logos, watermark, frame outside the card, title, or caption.
```

## chalk

```text
Use case: stylized-concept. Create ONE single full-bleed portrait game card front, width to height 224:278 (about 4:5). The attached horizontal sprite strip is a style and layout reference only. Output just ONE new card marked F, flat straight-on, filling the whole image edge to edge. No other cards, no contact sheet, no outside margin or surround.
Match the simple flat, clean graphic style of each individual green chalkboard card in the reference. Use the FOURTH card's muted grey lavender chalk and the exact same dark forest green board, faint soft green light in the middle, thin deep green inner keyline and narrow uniform matte tan wooden border (around 2.7% of the width) along the four edges. Match the reference's very slightly rounded corners. No wood grain or visible chalk dust.
In the upper left, centered at 16% width, 13% height, draw a single easily readable capital italic serif "F" in muted pale lavender-grey, about 10% of card height, inside a very fine hand-drawn matching chalk oval, about 20% of card width. The only text in the entire image is "F". Leave the top right quiet, no formulas.
In the upper half below the badge, between 21% and 44% of card height, place one new geometric chalk diagram. Depict a lost point: a simple incomplete regular pentagon made of four solid round nodes joined by three fine straight lines in lavender-grey chalk. The lower-right vertex has slipped away: two faint short dashed line segments lead to the empty position of that missing vertex, and a solitary round dot has fallen just to the right and a little lower, gently separated. Keep this one small schoolbook illustration spare and precise, a flat mathematical drawing with the thin clean strokes of the other cards. Keep the drawing clear of the border and badge.
At 47% of full height draw a delicate muted grey horizontal chalk rule and partial second stroke as shown on the fourth card. Below it, reserve the ENTIRE lower half for a completely EMPTY, DARK GREEN uninterrupted blank area for dynamic title overlay. Only two tiny horizontal grey-lavender chalk sticks resting on the ledge at the very bottom right, at 96% height, as on reference. No other marks, numbers, writing, icons, brands, shadows, 3D effects, watermarks or decorative elements.
```
