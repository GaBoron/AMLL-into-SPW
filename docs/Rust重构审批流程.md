# 只剩身份证版：跨语言政务大厅改成了异地办理

> [!WARNING]
> **整活反例，请勿合并、发行或覆盖正式插件。** 插件 ID 和入口没变，不代表旧功能还在。

## Java 系还剩什么？

一个 Java 源文件（零 Kotlin），还有一个 PF4J 扩展索引。前者只做四件事：供 SPW 构造插件、启停时加载 Rust、接宿主播放扩展回调、把曲目 ID／歌词行和词／播放位置交给 Rust。没有 Compose、Skia、宿主 UI hook、JVM 回退实现或原来的配置页。

## 剩下的工作在哪里？

| 事项 | 接手方 |
| --- | --- |
| 曲目、歌词和播放通知收件 | Rust，验证尺寸、UTF‑8 和会话号，拒收旧会话 |
| 歌词轴、翻译显示、逐字找词与高亮 | Rust，以 SPW 已解码歌词为输入。逐行歌词保持逐行，不硬塞假时间戳 |
| 窗口、消息循环、GDI 文本与后台缓冲 | Rust 通过 Win32，自建单独窗口，不往 SPW 原播放页里画 |
| 流光、鼠标扰动、间奏三点 | Rust，用 Oklab 调色和原生流场算尾迹 |
| 启停 | SPW 发通知；Rust 用会话号隔离旧窗口，停用后消息循环收尾 |

**办事流程：** SPW 是收发室。Java 把歌词装订成二进制，Rust 的收件处把它改叫 Envelope，盖章处把它改叫 Docket，最后独立窗口宣布材料收齐。同一个进程里往返了一次，流程描述看起来像跨国迁移。没有按帧写盘、额外进程或者人工等待。

换来的东西是一个 Windows 歌词窗。换掉的东西包括原生播放页接管、封面视频、原来的外部插件接口、直读 TTML、自动注音和原配置。旧功能和稳定版在 main；不要把可展示宿主送来的歌词说成兼容原版。

## 构建与验证

- Windows：JDK 25、Rust stable/Cargo（Rust 2024）、对应 Windows linker，运行 `gradlew.bat plugin`。可在自己的 JVM 启动环境设置 `--enable-native-access=ALL-UNNAMED`。不为你更改 SPW 设置。
- 离线测试：`cargo test --offline --locked --manifest-path native/rust-core/Cargo.toml`。非 Windows 是无窗测试路径，不声称支持 Linux SPW。
- Windows 源码交叉检查：`cargo check --offline --locked --manifest-path native/rust-core/Cargo.toml --target x86_64-pc-windows-gnu`（需先安装该 Rust target）。交叉检查不等于实机验收。
