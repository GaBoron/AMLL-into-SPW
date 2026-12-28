<p align="center"><img src="site/assets/logo.svg" width="128" height="128" alt="AMLL into SPW"></p>

<h1 align="center">AMLL into SPW</h1>

<p align="center">
  将 Apple Music 风格的动态歌词融入 <a href="https://github.com/Moriafly/SPW">Salt Player for Windows</a> 原生播放界面。
</p>

<p align="center"><a href="https://gaboron.github.io/AMLL-into-SPW/"><img src="docs/badges/website.svg" alt="项目网站"></a> <a href="https://github.com/GaBoron/AMLL-into-SPW/releases/tag/v1.4.1"><img src="docs/badges/release.svg" alt="v1.4.1"></a> <a href="#安装与使用"><img src="docs/badges/spw-120.svg" alt="SPW 1.20.0"></a> <img src="docs/badges/windows-linux.svg" alt="Windows / Linux"> <a href="docs/功能说明.md"><img src="docs/badges/features.svg" alt="功能说明"></a> <a href="examples/README.md"><img src="docs/badges/sample.svg" alt="API 示例"></a> <a href="https://github.com/GaBoron/AMLL-into-SPW/issues"><img src="docs/badges/issues.svg" alt="问题反馈"></a> <a href="https://afdian.com/a/gaboron"><img src="docs/badges/sponsor.svg" alt="赞助支持"></a> <a href="LICENSE"><img src="docs/badges/agpl.svg" alt="AGPL-3.0-only"></a></p>

AMLL into SPW 是 Salt Player for Windows（SPW）的歌词与播放页插件。可直接替换原生播放页的歌词区域，也可启用整页重构，使用 AMLL 风格的封面、歌词与播放控件。它不负责联网搜词；搭配 [SPW Lyrics](https://github.com/GaBoron/SPW-Lyrics) 可取得结构化歌词和有效偏移。

## 效果预览

| 逐字动态歌词 | 沉浸式封面与混音切歌 |
| :--- | :--- |
| [![播放页中的歌词随时间逐字亮起并滚动](site/assets/readme/hero.gif)](site/assets/demos/hero.mp4) | [![混音时背景先变化，下一首的封面与歌词配色随后接入](site/assets/readme/immersive.gif)](site/assets/demos/immersive.mp4) |

## 功能亮点

| 功能 | 说明 |
| :--- | :--- |
| 动态歌词 | 逐字高亮、浮动、长音发光、弹簧滚动、间奏动效和对唱、背景人声 |
| 翻译与注音 | 独立的翻译、音译开关；日语罗马音和振假名、粤拼、韩语注音 |
| 歌词交互 | 点击跳转、手动浏览、A/B 歌词循环、复制文字和分享图片 |
| 外观与性能 | 本机字体、封面配色、高级着色、Windows HDR 歌词与细分动效开关 |
| 重构播放页 | 横竖屏自适应布局、沉浸播放页、动态封面、流动背景、播放控制与队列 |
| 原生 AMLL 与彩蛋 | 原生 AMLL 风格及多种独立播放样式、彩虹歌词等实验视觉效果 |
| 纯音乐与底栏 | 离线诗词、歌词来源及其他插件提供的补充信息 |
| 插件互通 | TTML、底栏信息、动态封面、播放页面板与频谱扩展 |

逐字高亮需要原歌词包含逐字时间轴。详见 [功能与设置](docs/功能说明.md)。

## 安装与使用

1. 从 [GitHub Releases](https://github.com/GaBoron/AMLL-into-SPW/releases/latest) 下载 `.spmod`，在 SPW 插件管理中导入。
2. 授予「修改宿主类 / 界面」和「读取曲库」权限，启用插件。
3. 打开 SPW 播放页即可查看歌词。若想使用整页 AMLL 风格，在插件设置中打开「重构播放页」。

正式发行包的基础要求为 SPW 1.20.0 / Workshop API 0.1.0-dev24，包含 Windows x64、Linux x64 的 Rust 核心。宿主升级与源码分支的兼容性说明见 [安装、更新与兼容性](docs/installation.md)。

## 文档

| 主题 | 文档 |
| :--- | :--- |
| 使用 | [安装、更新与兼容性](docs/installation.md) · [功能与设置](docs/功能说明.md) |
| 支持 | [故障排查](docs/troubleshooting.md) · [隐私条款](docs/privacy.md) |
| 开发 | [开发指南](docs/development.md) · [文档中心](docs/README.md) · [API 接入示例](examples/README.md) |

## 与其他插件互通

公开协议采用同一 JVM 内的 JMX 接口，插件间无需共享 AMLL 的内部实现。TTML v1、底栏信息 v1、播放页宿主检测 v2、面板及频谱 v1 自 v1.0.0 起为稳定公开协议。

- [原始 TTML 接口](docs/TTML互通.md)：提交原始歌词、声部、翻译和注音。
- [底部信息栏接口](docs/底部信息栏接口.md)：提供歌词来源、作者或其他 key/value 信息。
- [动态封面接口](docs/动态封面接口.md)：提供当前歌曲的本地封面视频。
- [重构播放页扩展接口](docs/播放页扩展接口.md)：检测播放页、注册面板和频谱数据。

首次接入建议从 [Java 示例与运行指南](examples/README.md) 开始。

## 相关项目与许可

- [Salt Player for Windows](https://github.com/Moriafly/SPW)：目标播放器。
- [SPW Workshop API](https://github.com/Moriafly/spw-workshop-api)：插件与原生界面接入接口。
- [SPW Hook Helper](https://github.com/GaBoron/SPW-Hook-Helper)：宿主内部点位解析与兼容层。
- [Apple Music-like Lyrics](https://github.com/amll-dev/applemusic-like-lyrics)：歌词效果与交互设计参考。

本项目是独立社区项目，主要代码采用 **AGPL-3.0-only**。上游实现、随包依赖与演示素材的许可见 [第三方声明](THIRD_PARTY_NOTICES.md)。
