# AMLL into Rust（into 不了 SPW）

> [!WARNING]
> 这是可运行的反例原型，不是插件迁移。请勿合并或发行。不改 Kotlin、Gradle 或现有插件构建。

**原地抽走 JVM。顺便抽走了播放器。**

| Kotlin 版在做什么 | 本实验怎么做 |
| --- | --- |
| `LyricTimeline.kt`：跟随播放进度 | Rust 采样 12 秒时间轴，逐字推进高亮，处理行间空白，保留对唱、翻译和一句背景人声。 |
| `ArtworkFlowFluid.kt`：封面流光 | 用虚构单曲的暖紫封面做配色，Rust 算三团绕行柔光的位置，网页叠颜色、做模糊。不是原流体求解器。 |
| `AnimatedPlayerCover.kt`：动态封面 | 自绘静态 SVG。动态封面已优化成没有动效，自此再无掉帧。 |
| 进程内传播放进度 | 每帧把一个毫秒整数写成 JSON，落到临时文件，再由同一进程读回来。跨磁盘微服务，单进程部署。 |

## 运行离线播放页

```sh
cd experiments/rust-slop
cargo run --offline -- --render slop-preview.html
cargo test --offline
cargo run --offline --release -- --benchmark
```

用浏览器直接打开生成的 HTML。可以播放／暂停、拖进度、点击歌词跳转。无声，无第三方依赖，无联网资源。Rust 生成每秒 30 个场景快照；浏览器只负责展示和交互。没有 SPW、TTML 输入、宿主 hook 或动态封面互通。这些是重写成本，不是不存在的需求。

Benchmark 走同一个 Rust 渲染函数、同一批 2,000 个时间戳，逐帧校验输出一致，只对比直接传一个整数和把它写到文件再读回来。计时包含序列化、系统调用和解析，不保证物理落盘，更不代表 JVM 或真实帧率。临时文件正常退出时清理。

真要重写，先定位实际瓶颈，再在同一首歌、同一效果和分辨率下对比帧时间、内存和交互。把兼容性从测试里删除，不算优化。
