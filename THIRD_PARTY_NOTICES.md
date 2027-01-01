# 第三方组件与许可证

本项目的主要代码采用 [AGPL-3.0-only](LICENSE)。各第三方组件、适配代码及素材适用下列许可或使用条款。

## 源码、图标与设计来源

### Apple Music-like Lyrics

[Apple Music-like Lyrics（AMLL）](https://github.com/amll-dev/applemusic-like-lyrics) 由 SteveXMH 及 AMLL 贡献者维护，采用 AGPL-3.0-only。歌词交互、动效与部分布局算法参考或移植自 AMLL core：

| 范围 | 上游源码 |
| --- | --- |
| 浮起、长音强调、亮度过渡与弹簧 | [Float](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/dom/animation/float/index.ts)、[Emphasize](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/dom/animation/emphasize/index.ts)、[LineBrightness](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/dom/line-brightness.ts)、[Spring](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/base/spring.ts) |
| 背景声部、歌词布局及交互 | [LyricGroup](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/dom/lyric-group.ts)、[Layout](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/base/layout.ts)、[样式](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/styles/lyric-player.module.css) |
| 间奏三点动画 | [InterludeDots](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/base/interlude-dots.ts) |
| 歌词断行与词分组 | [LyricLineBreak](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/utils/lyric-line-break.ts)、[LineBalancer](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/utils/line-balancer.ts)、[LyricSplitWords](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/utils/lyric-split-words.ts) |
| 底栏布局与交互 | [BottomLine](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/dom/bottom-line.ts)、[Focus](https://github.com/amll-dev/applemusic-like-lyrics/blob/ca0f41d67882d936c0365ffd99c16841ea2fa39d/packages/core/src/lyric-player/base/focus.ts) |
| Ruby 注音布局与动画 | [LyricLine](https://github.com/amll-dev/applemusic-like-lyrics/blob/5fee356362353dbb24ce9bea3a62536478040de7/packages/core/src/lyric-player/dom/lyric-line.ts)、[MaskAnimator](https://github.com/amll-dev/applemusic-like-lyrics/blob/5fee356362353dbb24ce9bea3a62536478040de7/packages/core/src/lyric-player/dom/animation/mask/animator-web.ts) |
| 播放页背景的噪声与暗角 | [Mesh fragment shader](https://github.com/amll-dev/applemusic-like-lyrics/blob/832bad5f16ec2a7f96d06707ef927c9a4d3713d3/packages/core/src/bg-render/mesh-renderer/mesh.frag.glsl)，用于 `ArtworkFlowRenderer.kt` 的原生流光渲染 |
| 原生 AMLL 彩蛋的歌词与播放页 | [歌词预处理](https://github.com/amll-dev/applemusic-like-lyrics/blob/4d8e0270e95c49cb061599de9d08ecf93c0147eb/packages/core/src/utils/optimize-lyric.ts)、[时间线与弹簧](https://github.com/amll-dev/applemusic-like-lyrics/tree/4d8e0270e95c49cb061599de9d08ecf93c0147eb/packages/core/src/lyric-player/base)、[react-full 布局、控件、频谱与默认参数](https://github.com/amll-dev/applemusic-like-lyrics/tree/4d8e0270e95c49cb061599de9d08ecf93c0147eb/packages/react-full/src) 和 [AirPlay 图标](https://github.com/amll-dev/applemusic-like-lyrics/blob/4d8e0270e95c49cb061599de9d08ecf93c0147eb/packages/react-full/src/components/IconButton/airplay.svg)、[无损音质图标](https://github.com/amll-dev/applemusic-like-lyrics/blob/4d8e0270e95c49cb061599de9d08ecf93c0147eb/packages/react-full/src/components/AudioQualityTag/icon_loseless.svg) |
| 原生 AMLL 彩蛋的动态背景 | [Core 背景渲染器](https://github.com/amll-dev/applemusic-like-lyrics/tree/4d8e0270e95c49cb061599de9d08ecf93c0147eb/packages/core/src/bg-render) 中的 Mesh 控制点预设、网格、纹理预处理、Pixi 图层及 Isolation、Titanium 着色器。原生实现将 WebGL 和 Pixi 绘制移植为 Skia 与 SkSL，Isolation 源自 Storyteller-Studios/Cirrus 的 IsolationEffect。 |

重构播放页以原生 Compose 移植 [AMLL Player](https://github.com/amll-dev/amll-player/tree/90c1b909b7a6b0ca7b7f468c343868fbfd026883) 使用的 [`react-full` 排版与控件](https://github.com/amll-dev/applemusic-like-lyrics/tree/832bad5f16ec2a7f96d06707ef927c9a4d3713d3/packages/react-full/src)，包括横向与纵向布局、封面、歌曲信息、媒体按钮和滑杆。`src/main/resources/player/` 中的播放、音量、循环、随机、更多及歌词 SVG 图标取自同一修订版。

### 菜单与色彩

- **Prism UI**（chen08209，GPL-3.0）提供菜单材质、轮廓、交互与动效的适配来源。`PlayerGlass*.kt` 中的相关部分保留上游许可，见 [GPLv3 全文](licenses/GPL-3.0.txt)。对应源码见 [`liquid_glass.dart`](https://github.com/chen08209/prism_ui/blob/63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185/lib/liquid_glass.dart)、[`goo.dart`](https://github.com/chen08209/prism_ui/blob/63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185/lib/goo.dart)、[`popup.dart`](https://github.com/chen08209/prism_ui/blob/63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185/lib/popup.dart)、[`navigation_dock.dart`](https://github.com/chen08209/prism_ui/blob/63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185/lib/navigation_dock.dart) 和 [`press_region.dart`](https://github.com/chen08209/prism_ui/blob/63450c0ac0e8e1b2c0f3ed4ad7926dc94e083185/lib/press_region.dart)。
- **SPW Island**（GaBoron，GPL-3.0-only）是 [封面主色提取](native/core/src/cover/accent.rs)算法的来源。本项目改用 Oklab 色彩空间并限制取样范围，参见 [GPLv3 全文](licenses/GPL-3.0.txt)与[上游取色实现](https://github.com/GaBoron/SPW-island/blob/8ad331daaf1fb6217cdbe0337e34fa3e8db8dd61/src/main/kotlin/io/github/gaboron/spwisland/platform/CoverColorExtractor.kt)。
- **Oklab**（Björn Ottosson，MIT）提供封面取色、歌词与光晕配色使用的 sRGB 转换矩阵。Copyright (c) 2020 Björn Ottosson。见 [MIT 许可](licenses/Oklab-MIT.txt)与[上游算法](https://bottosson.github.io/posts/oklab/)。

### 视觉参考

- 歌词分享卡片中的 [Salt Player](https://github.com/Moriafly/SPW) 单色标志按 Moriafly 的 Salt Player for Windows 1.20.0 应用图标重绘，用于标识播放器。
- **Beautiful Lyrics**（surfbryce）的多层封面背景、图层布局和旋转节奏用于播放页背景的视觉参考。见 [Shared.ts](https://github.com/surfbryce/beautiful-lyrics/blob/61ac582da092311e893423269ca7f09003108705/Extension/Source/LyricViews/Shared.ts) 与 [Shaders.ts](https://github.com/surfbryce/beautiful-lyrics/blob/61ac582da092311e893423269ca7f09003108705/Extension/Source/LyricViews/Shaders.ts)。
- **Refined Now Playing**（solstice23，MIT）的双层光晕用于彩色歌词的视觉参考。Copyright (c) 2022 solstice23。见 [MIT 许可](licenses/Refined-Now-Playing-MIT.txt)与[上游光晕实现](https://github.com/solstice23/refined-now-playing-netease/blob/f3b3e2b38809e711d5c60cb2b7f8ce1eda318bda/src/lyrics.js#L951-L985)。

## 插件分发

[SPW Hook Helper](https://github.com/GaBoron/SPW-Hook-Helper) 用于适配 SPW 宿主内部接口，Copyright © 2026 GaBoron，采用 [GPL-3.0-only](https://github.com/GaBoron/SPW-Hook-Helper/blob/main/LICENSE)。插件内嵌该库，无需单独安装。完整许可与署名见包内 `classes/io/github/gaboron/spwhooks/` 下的 `LICENSE` 和 `NOTICE`。

### 运行库

ASM 位于 `classes/org/objectweb/asm/`，Gson 位于 `classes/com/google/gson/`。下表其余 JVM 运行库以独立 JAR 分发在 `lib/`。

| 组件 | 用途 | 许可证 |
| --- | --- | --- |
| [Gson 2.13.2](https://github.com/google/gson) | 歌词文档和诗词数据交换 | [Apache-2.0](licenses/Apache-2.0.txt) |
| [ASM 9.10.1](https://asm.ow2.io/) | 读取宿主字节码 | [BSD-3-Clause](licenses/ASM.txt) |
| [Backdrop Desktop 2.0.1](https://github.com/Kyant0/AndroidLiquidGlass)（Kyant） | 菜单液态玻璃渲染 | [Apache-2.0](licenses/Apache-2.0.txt) |
| [Shapes Desktop 1.2.1](https://github.com/Kyant0/Shapes)（Kyant） | 菜单形状 | [Apache-2.0](licenses/Apache-2.0.txt) |

`source/` 包含本项目源码及 Backdrop Desktop 和 Shapes Desktop 的对应版本源码 JAR。

Rust 核心位于 `classes/native/core/`。插件的 `licenses/rust.zip` 按构建目标收录依赖清单、版本、来源及各 crate 随附的许可和声明。可在 [Cargo.toml](native/core/Cargo.toml) 查看直接依赖，在 [Cargo.lock](native/core/Cargo.lock) 查看锁定版本。

日语分词使用随仓库内置于 `native/core/vendor/` 的 `mecab_rs 0.1.3`（BSD-3-Clause）和 `mecab_dict_ipadic 0.1.1`（BSD-3-Clause 与 NAIST-2003，内置 IPADIC 2.7.0-20070801 词典）。两者的 BSD-3-Clause 许可与 IPADIC 词典的作者及 NAIST 许可均保留在对应源码目录，并随包收录于 `licenses/rust.zip`（`mecab_rs-0.1.3/LICENSE`、`mecab_dict_ipadic-0.1.1/LICENSE` 及 `mecab_dict_ipadic-0.1.1/licenses/` 下的 `AUTHORS` 和 `COPYING`）。

SPW 提供 [Workshop API 0.1.0-dev24](https://github.com/Moriafly/spw-workshop-api/tree/0.1.0-dev24)、PF4J、Kotlin 标准库、Compose Desktop、Skia 和 [Salt UI 3.1.0-alpha02](https://github.com/Moriafly/SaltUI/tree/3.1.0-alpha02)。源码归档附带 [Gradle Wrapper](https://docs.gradle.org/current/userguide/gradle_wrapper.html)，适用 [Apache-2.0](licenses/Apache-2.0.txt)。

### 封面视频解码

[FFmpeg](https://ffmpeg.org/) 作为独立程序用于本地封面视频解码。插件在 `classes/native/ffmpeg/` 分发 Windows 和 Linux x64 二进制，适用 [LGPL-2.1-or-later](licenses/LGPL-2.1.txt)。构建所用的 [FFmpeg 源码](https://github.com/FFmpeg/FFmpeg/archive/46d899d7a02bc63237472cc4897258d5ddf274ac.tar.gz) 可配合[构建脚本](native/ffmpeg/build.sh)和 [Windows 链接补丁](native/ffmpeg/windows-zig.patch)重建。使用 Bash、GNU Make、GNU Binutils 和 Zig 0.15.2。Windows 构建先在 FFmpeg 源码目录运行 `patch -p1` 应用链接补丁，再运行 `bash native/ffmpeg/build.sh windows-x64 <FFmpeg 源码目录> <构建目录>`。Linux 构建使用 `linux-x64` 参数。用随包源码归档重新打包时，将两个目标的产物分别放入 `src/main/resources/native/ffmpeg/windows-x64/ffmpeg.exe` 和 `src/main/resources/native/ffmpeg/linux-x64/ffmpeg`。随包保留 [Zig](licenses/ffmpeg/zig.txt)、[MinGW-w64](licenses/ffmpeg/mingw-w64.txt) 和 [musl](licenses/ffmpeg/musl.txt) 的许可。

### 数据与字体

| 随插件分发的资源 | 来源与版权 | 许可证 |
| --- | --- | --- |
| `poetry/poems.tsv` | 内置诗词选自 [chinese-poetry](https://github.com/chinese-poetry/chinese-poetry/tree/b8594f81a89752241442f2ce267d6f66f96704ee)。Copyright (c) 2016 JackeyGao。 | [MIT](licenses/chinese-poetry-MIT.txt) |
| `romanization/jyutping.tsv` | 粤拼词典源自 [ToJyutping 3.2.0](https://github.com/CanCLID/ToJyutping/tree/a692787e9af65b27310580604b1d69b96b2165be)。Copyright (c) 2024 Cantonese Computational Linguistics Infrastructure Development Workgroup。 | [BSD-2-Clause](licenses/ToJyutping-BSD-2-Clause.txt) |
| `fonts/SourceHanSansSC-VF.ttf` | [思源黑体 SC 2.005](https://github.com/adobe-fonts/source-han-sans/releases/tag/2.005R)。Copyright 2014–2025 Adobe。 | [SIL OFL 1.1](licenses/OFL-1.1-Source-Han-Sans.txt) |

## 官网与 README 演示素材

演示视频、封面图和 GIF 由原生播放页渲染，使用上文所列的 AMLL 图标、思源黑体 SC 和内置诗词。首屏歌词节选自唐代张若虚《春江花月夜》。

| 影像来源 | 演示中的使用 | 使用条款 |
| --- | --- | --- |
| [Earthrise](https://science.nasa.gov/resource/apollo-8s-iconic-earthrise/)（NASA / Bill Anders） | 首屏、注音、切歌演示 | [NASA 影像使用指南](https://www.nasa.gov/nasa-brand-center/images-and-media/) |
| [Earthset](https://www.nasa.gov/image-article/earthset/)（NASA） | 对唱与纯音乐演示 | [NASA 影像使用指南](https://www.nasa.gov/nasa-brand-center/images-and-media/) |
| [Cosmic Reef](https://esahubble.org/images/heic2007a/)（NASA, ESA, and STScI） | 裁切后用于切歌演示的封面与背景，并随动画调色 | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)、[ESA/Hubble 使用条款](https://esahubble.org/public/copyright/) |
