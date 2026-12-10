# AMLL into SPW · 只剩身份证版

> [!WARNING]
> **纯整活，别装进正式环境。** 插件原来的 ID、入口和那张 PF4J 工牌还在，原来的窗口已经不在。

开启插件后，SPW 只管通知它在播什么、走到了哪；真正画歌词的是 Rust 自己开的 Win32 窗口。逐字高亮、译文和鼠标扰动流光搬过去了。设置页、Compose 播放页、动态封面、TTML 接口和原互通协议没有搬。

**JVM 源码：一个文件。** 保留是因为 SPW 不认 Rust 当工牌。

[看移植清单、审批流程和构建命令](docs/Rust重构审批流程.md) · [回到正常项目](https://github.com/GaBoron/AMLL-into-SPW/tree/main)
