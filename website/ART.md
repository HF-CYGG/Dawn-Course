# 校园插画素材

六幅插画由内置 `image_gen` 以原创校园世界为题生成，并用本机 FFmpeg 裁切边缘、缩小和压为 WebP。图像中的构图与照明来自生成结果。钟楼、山脊与教学楼是共通意象。

| 文件 | 规格 | 用途 |
| --- | --- | --- |
| `dist/art/morning.webp` | 1600 × 900 · 221612 B | 首屏、桌面小组件场景、壁纸 |
| `dist/art/noon.webp` | 1440 × 810 · 348836 B | 盛夏场景、默认外观预览 |
| `dist/art/sunset.webp` | 1440 × 810 · 244428 B | 忙闲比对场景、壁纸 |
| `dist/art/night.webp` | 1440 × 810 · 215832 B | 校园夜景、壁纸 |
| `dist/art/sakura.webp` | 792 × 1408 · 210070 B | 樱花壁纸 |
| `dist/art/forest.webp` | 792 × 1408 · 271276 B | 森林壁纸 |
| `public/art/hero-near.webp` | 1600 × 900 · 267804 B | 首屏 2.5D 透明前景樱枝与逆光绿叶框 |
| `public/art/404-scene.webp` | 1600 × 900 · 95506 B | 404 云海远景校园与红砖钟楼 |
| `public/art/404-near.webp` | 1600 × 900 · 139150 B | 404 2.5D 透明前景红砖拱廊与藤蔓 |
| `public/art/thumbs/*.webp` | 220px 宽轻量缩略图 | 外观壁纸选择器缩略图（避免加载原图） |
| `public/art/blur/*.webp` | 360px 宽预模糊图 | 外观背景柔焦双层混合（消除实时 blur 重绘） |

## 提示词

### `morning.webp` · 早晨 · 首屏与小组件

> Create a stunning original hand-painted Japanese animated feature film background for a full-bleed 16:9 website hero. A beautiful, spacious, believable Chinese university at early morning, luminous transparent cerulean blue sky, creamy billowing cumulus clouds around the frame, faint hills, warm golden backlight, airy atmospheric perspective, exquisite hand-painted detail. IMPORTANT LAYOUT: the upper-mid area on the left, the whole leftmost 52% of image at heights 10% through 60%, is almost uninterrupted bright light blue clear sky for deep navy typography added separately. No dense clouds, foliage, buildings or distracting motifs in that precise live zone. Keep horizon and roofline generally in bottom third. An iconic red brick clock tower center-right at about x=63%, with a small very simple clock face. A rendering of a phone will cover x=70–78% later, do not draw it. Golden rimlit fluttering foreground foliage only in corners, refined dappled shadows on the foreground campus road, strong perspective of sunlit road leading from center-bottom to distant center. Elegant brick and pale stone teaching buildings, very small students with bicycles far away. Rich saturated sunlit greens, cyan-to-blue, whipped cream clouds, warm highlights, painterly high quality, elegant emotional cinematic clarity. Edge-to-edge horizontal 16:9 image. No words, letters, signage, logos, user interface, phone, border, frames, watermark or text of any kind.

### `noon.webp` · 盛夏 · 午后教学区

> Original hand-painted Japanese animation feature-film background, wide horizontal 16:9 full bleed. The same historic Chinese university world: recognizable red brick clock tower with simple small pale clock face, pale stone teaching buildings, soft distant mountains, tall mature leafy trees, sunlit flagstone paths. Bright cheerful summer at noon, viewed from the shaded side of a tree-lined teaching courtyard across to the clock tower through leafy sunbeams, slight summer clouds drifting in deep clear blue, rich jade foliage, light bouncing off creamy façades. Distant tiny students on bicycles, sophisticated painterly image, intricate dappled shadows, depth and atmosphere, no dominant foreground object, composition should adapt to cropped portrait wallpaper as well. No words, sign lettering, logo, borders, phone, UI or watermark.

### `sunset.webp` · 晚霞 · 忙闲对比

> Original hand-painted Japanese animated feature film background, full bleed wide 16:9 composition portraying the golden sunset athletic field of a historic Chinese university. The same distinctive simple red brick clock tower glimpsed in the far middle distance near pale stone teaching buildings and purple hills. Looking diagonally across the warm terracotta running track and lush field, golden sun low off to the right, radiant amber and apricot stratified clouds, long blue-violet shadows, backlit trees and a few extremely small silhouettes finishing sports far away. Airy majestic sky over half the image, vivid naturally blended gold and ink-blue atmosphere, finely textured brushwork, composed with strong perspective, a clear sense that friends will meet here after class. Adaptable centered portrait crop. No letters, graphics, frame, text, logos, devices or watermark.

选用参考首张夕阳插画重构的横版。

> Recompose this university athletics field illustration as a truly WIDE HORIZONTAL 16:9 landscape image (width much larger than height, around 1672 pixels wide by 941 pixels high). Use it as reference for the beautiful composition, sunset, palette, illustration style, and same iconic brick clock tower. Repaint across the full newly widened horizontal canvas. Preserve the vivid golden sunset, apricot clouds, distinctive small brick clock tower in center distance, tree trunks and backlit leaves at far left edge, curved terracotta running track coming into the image along the lower third, distant tiny students and field, golden sun at the far right. Keep sky in the upper 55% and visible athletics field and track in the lower area. The broad depth and long perspective of a 16:9 cinematic establishing frame is essential. Edge to edge full bleed. No text, signs, UI, logos, frame, border or watermark.

### `night.webp` · 星夜 · 校园夜路

> Original hand-painted Japanese animated feature film environmental background, wide 16:9 full bleed, night at a historic Chinese university. The same red brick clock tower, pale stone teaching buildings, tree-lined road and low distant hills, a luminous indigo and ink-blue night sky with small clear sparse stars, hints of mauve clouds near the horizon; amber light in library windows and small warm lamppools mirrored gently in the paved road. Bicycle parked by a tree, faint depth and silhouettes, quiet and expansive, sophisticated painterly texture. Strong central depth and readable portrait crop, no exceptionally dark black foreground. No signage, letters, logo, frame, phone, UI or watermark.

### `sakura.webp` · 樱时 · 竖版壁纸

> Original hand-painted Japanese animated feature film scenery for a portrait 9:16 mobile wallpaper. Spring at a historic Chinese university, soft clouds of pale pink cherry blossom framing the top sides, scattered petals floating on cool blue air, a serene limestone path into the distance, a glimpse of the same red brick clock tower behind blossoms and subtle mature evergreens. Hand-painted translucent daylight, gentle shadows, grounded warm stone and soft blossom contrast, wonderful detail with calm open space through the middle for a mobile timetable. Full bleed, no letters, words, text or UI, no phone, no logo, frame or watermark.

### `forest.webp` · 林深 · 竖版壁纸

> Original hand-painted Japanese animated feature film scenery, portrait 9:16 mobile wallpaper. A secret green forest path on the wooded edge of a mountainous historic Chinese university, rich layered jade and teal trees, slender branches and fern understory, sunbeams and gold flecks pouring into cool mist, tiny mossy stone path back into the center. Delicate painterly botanical texture at edges, calm atmospheric open center to support a timetable; exquisite believable dappled lighting and depth. No characters in foreground, no text, signage, interface, frame, device, logos or watermark.

