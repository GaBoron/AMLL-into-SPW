# Rust 跨语言政务大厅

> **整活分支，禁止作为正式包合并或发布。** 这个分支直接改造插件，不包含独立网页 demo，也不保留已经迁走的 Kotlin 算法作为 fallback。

## SPW 仍能看到的东西

原来的 Plugin ID、PF4J 入口、权限声明、宿主 Hook、Compose / Skia 界面和 TTML / 封面 / 底栏的公开接口都留在 JVM 一侧。Rust 没有冒充 SPW 的插件入口；启动时先握手，握手失败不会去碰宿主 hook。安装包与主项目使用同一个 ID，别拿它覆盖正式安装。

## 哪些东西被送进了 Rust

| 范围 | 交给 Rust | Kotlin 还负责 |
| --- | --- | --- |
| 播放与歌词 | 歌词分组、激活、双人声聚焦、间奏判断；播放速率估计和屏幕帧时钟 | 读宿主事件、处理宿主跳转回调，交付 Compose 状态 |
| TTML 和注音 | 时间表达式、语言优先级、音译对齐评分和歧义排除 | 安全 XML DOM、文件/标签读取、Unicode 字形分类和宿主数据模型 |
| 动画 | Bezier、弹簧积分、逐字浮动/发光、间奏点阵 | Compose 文字测量、字体、图层、手势与 UI 生命周期 |
| 封面与流光 | Oklab/sRGB 变换及色域压缩、封面格式排序、48×48 鼠标流体（平流、压力投影、扩散、纹理编码） | FFmpeg 进程与文件访问、Skia 纹理上传和 shader 绘制 |

这里只迁了这些算法，没有把整个工程宣称成纯 Rust；播放器 API、依赖库及仍使用 JVM 的解析/绘制部分不能靠改扩展名迁移。

## 一条播放时间的报关之旅

```text
SPW 播放通知 / Compose 帧回调
  -> Kotlin：制作 Docket，之前登记的时间轴以编号引用
  -> 封套科：AMLL magic + ABI v3 + schema + 工种编号 + 单号 + 长度 + FNV-1a
  -> Java 25 FFM：一趟本机函数调用
  -> Rust：验封、分流、查档、计算
  -> 回执：原单号 + 已办位 + 新长度/校验
  -> Kotlin：验收，再交回原来的 UI
```

单号和校验在同个进程里的函数调用上本来没什么必要，但少一个章怎么看得出我们做了跨语言治理。没有文件收发、子进程、睡眠或强制往返第二次；流体纹理只在 revision 变化时返回，曲目资料也不会每帧重传。

## 试构建

Rust 2024（Rust ≥1.87）、Cargo、JDK 25。Gradle 会先编译本平台的 `amll_native` 动态库，再塞进插件 JAR 的 `native/amll-rust/`。构建 Windows 包请用 Windows Rust 工具链；Linux 动态库不能冒充 DLL。JDK 可用 `--enable-native-access=ALL-UNNAMED` 明确允许本机调用；这取决于自身掌控的启动环境，不改用户的 SPW 启动配置。

```sh
cargo test --manifest-path native/rust-core/Cargo.toml --offline --locked
bash gradlew test plugin
```

Windows 用 `gradlew.bat test plugin`。不声称兼容性/性能已经改善；正式迁移先测启动、关闭、停用、拖动、真实歌词流、帧时间和原生库装载。
