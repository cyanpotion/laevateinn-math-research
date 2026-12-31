# 莱雯婷的金色双环发夹

2027 年 1 月 1 日按玩家选定的「金色双环发夹配深绿底」使用内置 ImageGen 生成了[方形原图](gold-hairpin.png)。其 SHA-256 为 `23e77d105e1e02dece2df88fa8c0607844b72171fcfdc59d45e18bf76f223897`。

## 生成提示词

> Use case: logo-brand. Create one original square, full-bleed desktop game icon for a cozy mathematical research game. Center a bold golden double-ring hair barrette belonging to Lævateinn on a luminous deep forest green enamel ground (#103b32 to #082820). Two equally sized round open gold loops interlocking at the center, forming a clear infinity silhouette with a very short gold hairpin bar sticking out to each side with rounded ends, all as a single elegant piece of jewelry. Tilt the whole barrette upward to the right about 20 degrees. The mark spans 86 percent of the canvas, with thick warm honey-gold bands, clean negative space in the holes, soft amber bevels, and restrained hand-painted ivory highlights on the top edges like polished metal in afternoon light. A refined fantasy visual novel motif with exceptional legibility at 16 pixels. Simple uncluttered silhouette, front view. Deep green reaches every edge of the square. No border, lettering, sparkles, filigree, shadows outside the square, books, faces, other objects, mockup, white margin or watermark.

## 图标格式

在仓库根目录使用 Eclipse Temurin 25.0.5.1 运行[转换程序](../../packaging/BuildIcon.java)。最后一个参数可指定空目录以便核对[成品摘要](../asset-provenance.md#研究室与图标)。

```sh
java src/laevateinn-math-research/packaging/BuildIcon.java src/laevateinn-math-research/docs/art/gold-hairpin.png resources/www/icon
```

窗口和托盘共用 `laevateinn.png`。Windows 快捷方式使用 `laevateinn.ico`，包含 16、20、24、32、40、48、64、128 和 256 像素九档。每档均从原图直接缩小，256 像素帧与单独的 PNG 逐字节相同。外部 ChatGPT 登录页由 OpenAI 托管，游戏图标仅用于本地桌面。
