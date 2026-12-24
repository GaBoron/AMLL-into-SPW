<p align="center"><img src="site/assets/logo.svg" width="128" height="128" alt=""></p>

<h1 align="center">AMLL into SPW</h1>

<p align="center">
  将 Apple Music 风格的动态歌词融入 <a href="https://github.com/Moriafly/SPW">Salt Player for Windows</a> 原生播放界面。
</p>

<p align="center">
  <a href="https://github.com/GaBoron/AMLL-into-SPW/releases/latest"><img alt="最新版本" src="https://img.shields.io/github/v/release/GaBoron/AMLL-into-SPW?label=Release&color=6750A4"></a>
  <img alt="适配 SPW 1.20.0" src="https://img.shields.io/badge/SPW-1.20.0-3A7AFE">
  <img alt="Workshop API dev24" src="https://img.shields.io/badge/Workshop_API-dev24-64748B">
  <a href="LICENSE"><img alt="许可证" src="https://img.shields.io/badge/License-AGPL--3.0--only-2E8B57"></a>
</p>

<p align="center">
  <a href="https://gaboron.github.io/AMLL-into-SPW/">项目官网</a> ·
  <a href="https://github.com/GaBoron/AMLL-into-SPW/releases/latest">下载插件</a> ·
  <a href="docs/功能说明.md">功能详解</a> ·
  <a href="https://github.com/GaBoron/AMLL-into-SPW/issues">问题反馈</a> ·
  <a href="https://afdian.com/a/gaboron">爱发电赞助</a>
</p>

进入 SPW 播放界面即可使用，歌词和播放控制都留在原来的页面中。

## 👀 效果预览

| 逐字动态歌词 | 沉浸式封面与混音切歌 |
| --- | --- |
| [![播放页中的歌词随时间逐字亮起并滚动](site/assets/readme/hero.gif)](site/assets/demos/hero.mp4) | [![混音时背景先变化，下一首的封面与歌词配色随后接入](site/assets/readme/immersive.gif)](site/assets/demos/immersive.mp4) |

## ✨ 功能亮点

| 功能 | 说明 |
| --- | --- |
| 🎵 动态歌词 | 逐字渐变高亮、浮动、长音发光、平滑滚动和过渡效果 |
| 🎤 多声部 | 左右对唱、同时演唱、自动展开的背景人声 |
| 🌐 翻译与注音 | 翻译和音译／注音可独立开关，支持日语、韩语逐字罗马注音和粤语逐字粤拼 |
| 🖱️ 交互浏览 | 点击歌词跳转；鼠标与键盘浏览后自动恢复跟随 |
| 🎨 外观设置 | 选择本机字体、调整字重与字号、使用封面颜色或减少动态效果 |
| 🎧 重构播放页 | 可选的 AMLL Player 风格整页排版，支持沉浸式封面和自适应歌词区 |
| 📖 纯音乐模式 | 离线展示诗词 |
| 🧩 底栏信息 | 显示元数据、歌词来源与其他插件提供的信息 |

预览中的左右分栏和沉浸式封面可在「重构播放页」设置中开启。逐字高亮需要歌词包含逐字时间轴。

操作方式、歌词来源优先级及自动注音的适用范围，见 [功能说明](docs/功能说明.md)。

## 📦 安装与使用

**要求：SPW 1.20.0 / Workshop API 0.1.0-dev24**

1. 从 [GitHub Releases](https://github.com/GaBoron/AMLL-into-SPW/releases/latest) 下载 `.spmod`，通过 SPW 的插件安装功能导入。
2. 授予“修改宿主类 / 界面”和“读取曲库”权限后启用插件。
3. 进入 SPW 播放界面即可查看歌词，并可在插件设置中调整显示效果。

停用插件后会恢复 SPW 原有歌词界面，并关闭相关接口、清理外部信息。

正式版插件包内含 Windows x64 和 Linux x64 的 Rust 核心，两个平台使用同一个安装包，无需安装 Rust。

从源码构建需要 JDK 25、稳定版 Rust（含 Cargo）和本机 C/C++ 构建工具。Windows 使用 MSVC 工具链。运行 `./gradlew plugin`（Windows 使用 `gradlew.bat plugin`）生成当前平台的 `build/libs/*.spmod`。运行 `./gradlew regressionTest` 可执行 Rust 测试和 JVM 离屏回归。

在 Windows x64 上构建双平台包时，先安装 Zig，运行 `rustup target add x86_64-unknown-linux-gnu` 和 `cargo install cargo-zigbuild --locked`，再运行 `gradlew.bat plugin -PbundleLinuxX64`。使用发行版源码压缩包时，另需按[第三方声明](THIRD_PARTY_NOTICES.md)放回两个平台的 FFmpeg 文件。

### 隐私与遥测

[隐私条款](docs/privacy.md)说明播放与歌词、插件互通、外部封面请求、剪贴板、诊断日志和可选遥测如何处理信息。匿名遥测默认关闭，拒绝不影响插件功能。可在插件设置的「隐私与遥测」中查看条款、开启统计或关闭并清除本地遥测数据。

## 🔌 与其他插件互通

第一次接入？从[Java 示例与运行指南](examples/README.md)开始，先在终端试用面板和频谱，再选择需要的接口。

从 v1.0.0 起，下列文档定义的协议属于稳定公开接口，包括 TTML 接入 v1、底部信息栏 v1、重构播放页宿主检测 v2，以及面板和频谱扩展 v1。

- **[原始 TTML 接口](docs/TTML互通.md)**：可接收完整歌词及声部、翻译、注音等信息；其他歌词插件也能接入。
- **[底部信息栏接口](docs/底部信息栏接口.md)**：其他插件可提供歌曲匹配、作者等 key/value 信息，无需提交 TTML。
- **[动态封面接口](docs/动态封面接口.md)** 供插件为当前歌曲提供本地封面视频。
- **[重构播放页扩展接口](docs/播放页扩展接口.md)** 供插件提供右下角入口、通用面板和频谱数据。

## 📚 相关项目与许可

- [Salt Player for Windows](https://github.com/Moriafly/SPW)：目标播放器。
- [SPW Workshop API](https://github.com/Moriafly/spw-workshop-api)：插件与原生界面接入接口。
- [Apple Music-like Lyrics](https://github.com/amll-dev/applemusic-like-lyrics)：歌词效果与交互设计参考。

本项目是独立社区项目，主要代码采用 **AGPL-3.0-only**。上游实现、随包依赖与演示素材的许可见 [第三方声明](THIRD_PARTY_NOTICES.md)。
