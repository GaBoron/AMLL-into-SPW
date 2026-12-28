# 开发指南

[项目首页](../README.md) · [文档中心](README.md) · [Java 接入示例](../examples/README.md)

AMLL into SPW 使用 Kotlin/JVM 与 Compose Desktop 接入 SPW 的界面，Rust 核心承担部分歌词、时间轴、封面、音频与动效计算。插件与宿主共享 Compose/Skia 运行时，不额外分发一份 Compose。

## 源码结构

| 目录 | 职责 |
| :--- | :--- |
| `src/main/kotlin/io/github/gaboron/amllspw/host/` | 插件生命周期、宿主绑定、播放与配置、SPW Lyrics 接入 |
| `src/main/kotlin/io/github/gaboron/amllspw/lyrics/`、`timeline/` | 歌词文档、注音、时间轴、逐字动画与循环 |
| `src/main/kotlin/io/github/gaboron/amllspw/ui/`、`cover/` | 歌词渲染、播放页、封面和背景动效 |
| `src/main/kotlin/io/github/gaboron/amllspw/hdr/`、`spectrum/` | Windows HDR 输出和本地频谱、节拍及音频处理 |
| `src/main/kotlin/io/github/gaboron/amllspw/interop/` | 插件之间的 JMX 数据交换与扩展协议 |
| `native/core/` | Rust 核心与原生库 |
| `src/main/resources/` | 配置定义、字体、图标与随包资源 |
| `test/`、`examples/` | 独立回归检查、Java 接入示例 |
| `docs/`、`site/` | 文档、独立项目网站 |

## 环境准备

- JDK 25。
- 稳定版 Rust（包含 Cargo）。
- 本机 C/C++ 编译工具链；Windows 使用 MSVC。
- 首次构建需要可访问 Maven、JitPack、GitHub 等依赖源。
- 需要跨平台发行包时，另安装 Zig 和 cargo-zigbuild。

从仓库完整克隆后进入项目根目录。发行包内的源码归档不包含 FFmpeg 二进制，重新打包前按 [第三方组件与许可证](../THIRD_PARTY_NOTICES.md#封面视频解码) 中的 FFmpeg 说明准备两个目标平台的文件。完整 Java 示例和网站素材请从仓库获取。

## 构建

| 任务 | Windows | Linux |
| :--- | :--- | :--- |
| 本机平台插件 | `./gradlew.bat plugin` | `./gradlew plugin` |
| 离屏回归 | `./gradlew.bat regressionTest` | `./gradlew regressionTest` |
| 源码归档 | `./gradlew.bat sourceArchive` | `./gradlew sourceArchive` |

插件生成于 `build/libs/amll-into-spw-<版本>.spmod`，源码归档生成于 `build/distributions/`。普通构建只编译当前平台的 Rust 核心。

在 Windows x64 上制作包含 Windows 和 Linux x64 原生库的发行包：

```powershell
rustup target add x86_64-unknown-linux-gnu
cargo install cargo-zigbuild --locked
.\gradlew.bat plugin -PbundleLinuxX64 -Prelease=true
```

Gradle 发行构建使用已发布的 Hook Helper 标签，不读取本地覆盖。

## SPW Hook Helper

宿主内部点位由独立仓库 [SPW Hook Helper](https://github.com/GaBoron/SPW-Hook-Helper) 管理；AMLL 负责消费稳定的解析、缓存及调用入口，并保留自身的业务、UI 和回调。

- 依赖版本唯一声明在根目录 `gradle.properties` 的 `spwHookHelperVersion`。
- 普通构建自动下载对应 GitHub 标签源码，缓存到 Gradle 用户目录的 `caches/spw-hook-helper/<version>`；无需手动克隆或发布到本地 Maven。
- 联合开发可通过用户级 Gradle 属性 `spwHookHelperLocalDir`、命令行 `-PspwHookHelperLocalDir=...` 或环境变量 `SPW_HOOK_HELPER_LOCAL_DIR` 指定本地 Helper 工作目录。不要将私人绝对路径写进仓库。
- CI 或指定 `-Prelease=true` / `-PspwHookHelperDisableLocalOverride=true` 时忽略本地覆盖。编译前验证嵌入的 Helper JAR 版本。

Helper 的 GPL-3.0-only 许可与署名见 [第三方声明](../THIRD_PARTY_NOTICES.md#插件分发)。插件内嵌 Helper，用户无需单独安装。

## 检查与验收

`regressionTest` 运行 Rust 核心测试、JVM 离屏回归并校验插件包。它不启动 SPW；真实宿主的播放、歌词、权限、原生渲染、HDR 和外部音源兼容性仍需按改动范围实机检查。

`.github/workflows/regression-tests.yml` 在主分支和 PR 上执行 Windows 构建与回归检查，其他分支推送只构建，并生成按提交哈希命名的预览 `.spmod`。预览构建不是正式 Release；下载需要登录 GitHub，保留 14 天。

## 公开接口

需要添加第三方插件能力时，优先使用 [文档中心](README.md#开发与接入) 中的 JMX 协议及 [Java 示例](../examples/README.md)。保持协议版本、歌曲身份、启停生命周期与调用线程边界，不要求第三方依赖 AMLL 的内部类。

主项目代码采用 AGPL-3.0-only。移植代码、资源和组件遵循各自的许可，详见 [LICENSE](../LICENSE) 与 [THIRD_PARTY_NOTICES](../THIRD_PARTY_NOTICES.md)。
