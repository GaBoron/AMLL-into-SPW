# 第三方组件与许可证

本项目采用 AGPL-3.0-only。以下列出参考或移植的上游代码，以及使用和分发的第三方依赖、数据与字体。

## Apple Music-like Lyrics

[Apple Music-like Lyrics（AMLL）](https://github.com/amll-dev/applemusic-like-lyrics) 由 SteveXMH 及 AMLL 贡献者维护，采用 AGPL-3.0-only。歌词交互、动效与部分布局算法参考或移植自 AMLL core：

| 范围 | 上游源码 |
| --- | --- |
| 浮起、长音强调、亮度过渡与弹簧 | [Float](https://github.com/amll-dev/applemusic-like-lyrics/blob/main/packages/core/src/lyric-player/dom/animation/float/index.ts)、[Emphasize](https://github.com/amll-dev/applemusic-like-lyrics/blob/main/packages/core/src/lyric-player/dom/animation/emphasize/index.ts)、[LineBrightness](https://github.com/amll-dev/applemusic-like-lyrics/blob/main/packages/core/src/lyric-player/dom/line-brightness.ts)、[Spring](https://github.com/amll-dev/applemusic-like-lyrics/blob/main/packages/core/src/lyric-player/base/spring.ts) |
| 背景声部、歌词布局及交互 | [LyricGroup](https://github.com/amll-dev/applemusic-like-lyrics/blob/main/packages/core/src/lyric-player/dom/lyric-group.ts)、[Layout](https://github.com/amll-dev/applemusic-like-lyrics/blob/main/packages/core/src/lyric-player/base/layout.ts)、[样式](https://github.com/amll-dev/applemusic-like-lyrics/blob/main/packages/core/src/styles/lyric-player.module.css) |
| 间奏三点动画 | [InterludeDots](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/base/interlude-dots.ts) |
| 歌词断行与词分组 | [LyricLineBreak](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/utils/lyric-line-break.ts)、[LineBalancer](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/utils/line-balancer.ts)、[LyricSplitWords](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/utils/lyric-split-words.ts) |
| 底栏布局与交互 | [BottomLine](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/dom/bottom-line.ts)、[Focus](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/base/focus.ts) |
| Ruby 注音布局与动画 | [LyricLine](https://github.com/amll-dev/applemusic-like-lyrics/blob/5fee356362353dbb24ce9bea3a62536478040de7/packages/core/src/lyric-player/dom/lyric-line.ts)、[MaskAnimator](https://github.com/amll-dev/applemusic-like-lyrics/blob/5fee356362353dbb24ce9bea3a62536478040de7/packages/core/src/lyric-player/dom/animation/mask/animator-web.ts) |
| 播放页背景的噪声与暗角 | [Mesh fragment shader](https://github.com/amll-dev/applemusic-like-lyrics/blob/832bad5f16ec2a7f96d06707ef927c9a4d3713d3/packages/core/src/bg-render/mesh-renderer/mesh.frag.glsl)，用于 `ArtworkFlowRenderer.kt` 的原生流光渲染 |

实验性播放页移植 [AMLL Player](https://github.com/amll-dev/amll-player/tree/90c1b909b7a6b0ca7b7f468c343868fbfd026883) 使用的 `react-full` 排版与控件样式，以原生 Compose 实现。来源为 AMLL 修订版 [`832bad5`](https://github.com/amll-dev/applemusic-like-lyrics/tree/832bad5f16ec2a7f96d06707ef927c9a4d3713d3/packages/react-full/src)：[横向／纵向布局](https://github.com/amll-dev/applemusic-like-lyrics/tree/832bad5f16ec2a7f96d06707ef927c9a4d3713d3/packages/react-full/src/layout)、`Cover`、`MusicInfo`、`MediaButton`、`BouncingSlider`、`VolumeControlSlider` 和 `PrebuiltLyricPlayer`。`src/main/resources/player/` 中的播放、音量、循环、随机、菜单及歌词 SVG 图标直接取自同一修订版的对应组件。上游由 SteveXMH 及 AMLL 贡献者维护，采用 AGPL-3.0-only。

## 播放页背景

模糊封面多层交融的视觉方向、图层布局与旋转节奏参考 surfbryce 的 [Beautiful Lyrics](https://github.com/surfbryce/beautiful-lyrics/tree/61ac582da092311e893423269ca7f09003108705)，对应 [Shared.ts](https://github.com/surfbryce/beautiful-lyrics/blob/61ac582da092311e893423269ca7f09003108705/Extension/Source/LyricViews/Shared.ts) 与 [Shaders.ts](https://github.com/surfbryce/beautiful-lyrics/blob/61ac582da092311e893423269ca7f09003108705/Extension/Source/LyricViews/Shaders.ts)。纹理预处理、原生渲染与换曲过渡由本项目独立实现，未引入该项目的源码或资源。

## 项目网站素材

- 演示视频由 AMLL into SPW 原生渲染器生成，画面中的播放图标随播放器渲染，来源见上文的 Apple Music-like Lyrics。
- 演示封面裁切自 NASA 的 [Earthrise（Bill Anders）](https://science.nasa.gov/resource/apollo-8s-iconic-earthrise/)与 [Earthset](https://www.nasa.gov/image-article/earthset/)，适用 [NASA 影像使用指南](https://www.nasa.gov/nasa-brand-center/images-and-media/)。
- 沉浸背景与演示封面另使用裁切自哈勃望远镜影像的 [Cosmic Reef](https://science.nasa.gov/image-detail/stsci-h-p2016a-m-2000x1374-1/)，署名为 NASA, ESA and STScI。适用 [ESA/Hubble 使用条款](https://esahubble.org/copyright/)与 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。
- 演示文本包含唐代张若虚《春江花月夜》节选、演示用的对唱与注音文本，以及下文所列插件内置诗词。

## 菜单材质与动效

更多、播放列表与歌词右键菜单的材质组合、留白、轮廓变形、内容过渡及开合弹簧移植或适配自 [Prism UI](https://github.com/chen08209/prism_ui/tree/63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185)。源文件包括 [`liquid_glass.dart`](https://github.com/chen08209/prism_ui/blob/63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185/lib/liquid_glass.dart)、[`popup.dart`](https://github.com/chen08209/prism_ui/blob/63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185/lib/popup.dart) 和 [`goo.dart`](https://github.com/chen08209/prism_ui/blob/63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185/lib/goo.dart)。上游由 chen08209 维护，采用 GPL-3.0，许可证见 `licenses/Prism-UI-GPL-3.0.txt`。

## 色彩与发光

[Oklab](https://bottosson.github.io/posts/oklab/) 的 sRGB 转换矩阵移植自 Björn Ottosson 发布的 2021-01-25 版本，用于封面取色与歌词、光晕配色，采用 MIT 许可证，Copyright (c) 2020 Björn Ottosson。许可证见 `licenses/Oklab-MIT.txt`。

双层光晕的视觉组合参考 solstice23 的 [Refined Now Playing](https://github.com/solstice23/refined-now-playing-netease/blob/f3b3e2b38809e711d5c60cb2b7f8ce1eda318bda/src/lyrics.js#L951-L985)，上游采用 MIT 许可证，Copyright (c) 2022 solstice23。许可证见 `licenses/Refined-Now-Playing-MIT.txt`。

## 第三方依赖

| 组件 | 许可证 | 用途 |
| --- | --- | --- |
| [Jaudiotagger](https://bitbucket.org/ijabz/jaudiotagger) | LGPL-2.1-or-later | 音频标签读取 |
| [ASM](https://asm.ow2.io/) | BSD-3-Clause | 字节码读取 |
| [Kuromoji IPADIC 0.9.0](https://github.com/atilika/kuromoji) | Apache-2.0；词典另有 NAIST / ICOT 条款 | 日语分词与读音 |
| [Backdrop 2.0.1](https://github.com/Kyant0/AndroidLiquidGlass) / [Shapes 1.2.1](https://github.com/Kyant0/Shapes)，Kyant | Apache-2.0 | 播放页菜单的实时液态玻璃材质与形状 |
| Gradle Wrapper | Apache-2.0 | 构建工具 |

相关许可证见 `licenses/`，Backdrop 和 Shapes 使用的 Apache-2.0 许可证见 `licenses/Apache-2.0.txt`。Kuromoji 的词典版权与许可说明见 `licenses/Kuromoji-IPADIC-NOTICE.txt`。Jaudiotagger、Backdrop 和 Shapes 作为独立 JAR 分发，对应源码随包置于 `source/`，可替换为兼容版本。

## 数据与字体

- **[chinese-poetry](https://github.com/chinese-poetry/chinese-poetry/tree/b8594f81a89752241442f2ce267d6f66f96704ee)**：内置诗词数据的来源，MIT，Copyright (c) 2016 JackeyGao。许可证见 `licenses/chinese-poetry-MIT.txt`。
- **[ToJyutping 3.2.0](https://github.com/CanCLID/ToJyutping/tree/a692787e9af65b27310580604b1d69b96b2165be)**：内置粤拼词典 `romanization/jyutping.tsv` 的来源，由 Cantonese Computational Linguistics Infrastructure Development Workgroup（CanCLID）维护，BSD-2-Clause，Copyright (c) 2024 Cantonese Computational Linguistics Infrastructure Development Workgroup。许可证见 `licenses/ToJyutping-BSD-2-Clause.txt`。
- **[思源黑体 SC 2.005](https://github.com/adobe-fonts/source-han-sans/releases/tag/2.005R)**：内置字体 `SourceHanSansSC-VF.ttf`，Copyright 2014–2025 Adobe，SIL Open Font License 1.1。许可证见 `licenses/OFL-1.1-Source-Han-Sans.txt`。

上述第三方数据与字体遵循各自的许可证，不适用本项目代码的 AGPL-3.0-only 许可证。
