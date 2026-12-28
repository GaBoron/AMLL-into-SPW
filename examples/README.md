# AMLL into SPW 接口示例

[返回项目首页](../README.md) · [文档中心](../docs/README.md) · [在终端运行](#在终端运行) · [接入自己的插件](#接入自己的插件) · [常见问题](#常见问题)

先决定谁提供数据。歌词、底栏、视频由你的插件主动交给 AMLL。面板和频谱由你的插件注册，AMLL 在需要时调用。

| 想做什么 | 从这里开始 | Java 示例 |
| --- | --- | --- |
| 保留原始逐字歌词、翻译和声部 | [TTML](../docs/TTML互通.md) | [TtmlExample](TtmlExample.java) |
| 在歌词底部显示来源和作者 | [底部信息栏](../docs/底部信息栏接口.md) | [FooterExample](FooterExample.java) |
| 为当前歌曲提供本地视频 | [动态封面](../docs/动态封面接口.md) | [CoverExample](CoverExample.java) |
| 检测宿主、注册扩展 | [检测宿主](../docs/播放页扩展接口.md#检测宿主) | [PlayerExample](PlayerExample.java) |
| 添加面板和处理操作 | [面板扩展](../docs/播放页扩展接口.md#面板扩展-v1) | [PanelExample](PanelExample.java) |
| 返回本地歌曲的频谱帧 | [频谱扩展](../docs/播放页扩展接口.md#频谱扩展-v1) | [SpectrumExample](SpectrumExample.java) |

> [!NOTE]
> JMX 在这里用于同一个 Java 虚拟机（JVM）里的插件通信。MBean 是可供查询或调用的对象，ObjectName 是它的注册地址。即使电脑上已经打开 SPW，终端启动的 Java 程序也有自己的地址表。独立桌面应用读取歌词可用 [SPW Lyrics 本地 HTTP 接口](https://github.com/GaBoron/SPW-Lyrics/blob/main/docs/local-lyrics-api.md)。

## 在终端运行

下载并解压仓库，进入同时包含 `examples` 和 `docs` 的目录，打开 PowerShell。用 JDK 17 或更新版本，示例只依赖 JDK。逐行运行：

```powershell
Test-Path ./examples/PlayerExample.java
java -version
javac -version
```

第一条应为 `True`，后两条都应显示 17 或更高版本。只有 `java` 能运行时，检查是否安装了完整 JDK 并把它的 `bin` 加到了 PATH。

```powershell
$out = Join-Path $env:TEMP 'amll-api-examples'
$files = Get-ChildItem ./examples/*.java
javac -encoding UTF-8 --release 17 -d $out $files.FullName
java -cp $out PlayerExample
```

编译成功通常没有输出。最后一条会在当前进程里注册面板和频谱扩展，通过 JMX 访问后注销。预期输出：

```text
当前 JVM 未发现重构播放页，独立运行时正常。
示例面板
调整后：75
恢复后：50
48000 Hz，频谱点数 512
```

试着把 `PlayerExample.preview` 中的 75 改为 30，重新编译运行。第三行会变为「调整后：30」，恢复值仍是 50。这样就能看到按钮操作如何影响下一次显示。

## 接入自己的插件

### 宿主播放的歌曲

1. 打开上表中对应的 Java 示例。前三个发送示例都需要 [Receiver.java](Receiver.java)，它负责检查端点、版本、启用状态和方法签名。
2. 在插件项目的 Java 源码目录下放入所需文件。例如放进 `src/main/java/org/example/interop/`，在每个文件的导入语句之前添加 `package org.example.interop;`。按项目许可要求使用源码。示例使用 Java 17 语法。
3. 把底栏或封面示例里的插件 ID 换成自己的稳定 ID。通过 Workshop API 读取当前歌曲时，在清单声明 `library-read` 并获得用户授权。
4. 在已拿到当前 `MediaItem media` 的后台回调里准备两个字符串。当前没有歌曲时先退出。不要用歌名替代歌曲 ID。

```java
if (media == null) return;
String id = java.util.Objects.toString(media.getId(), "");
String path = java.util.Objects.toString(media.getPath(), "");
if (id.isBlank() && path.isBlank()) return;
```

接着选上表的一份指南，执行其中的提交片段。最容易观察的是底栏：

```java
boolean accepted = FooterExample.submit(id, path, "本地曲库", "示例作者");
System.out.println("底栏是否已接收：" + accepted);
```

这段依赖宿主的 `media`，不能单独作为终端程序运行。异步下载开始时保存歌曲身份和本次选择的序号，完成时重新核对。切歌或用户已换了另一份内容时丢弃旧结果。撤回时使用提交时保存的身份。

### 外部音源身份

如果播放来自插件自己的播放器，先阅读 [External Playback v1](https://github.com/GaBoron/SPW-Lyrics/blob/main/docs/external-playback-api.md)。以下片段假定 `playback` 是已经发布当前曲目的 `ExternalPlayback` 实例。先取得身份，再释放音源状态锁并调用接收器。

```java
var expected = playback.identity();
if (expected == null || !playback.isCurrent(expected)) return;
var song = new Receiver.External(expected.endpoint(), expected.provider(),
    expected.sessionId(), expected.trackRevision(), expected.uri());
boolean accepted = FooterExample.submitExternal(song, "电台曲库");
```

如果你读取的是其他插件的播放快照，请按[字段对照](../docs/底部信息栏接口.md#外部播放身份)填入这五项。外部播放的控制、队列和频谱属于音源协议，见[调用示例](https://github.com/GaBoron/SPW-Lyrics/tree/main/examples/external-playback-api)。

## 常见问题

| 现象 | 如何定位 |
| --- | --- |
| 提示缺少 main 方法 | 只有 PlayerExample 是独立程序。其余文件由插件或示例入口调用 |
| 提交返回 false | 先看是否在 SPW 同一个 JVM 中，再检查 AMLL 启用状态、权限、歌曲身份和版本。旧版可能缺少可选方法 |
| 提交成功但看不到 | 检查本地歌词或视频的优先级、底栏隐藏设置、动态封面开关，以及是否刚切了歌 |
| 面板不出现 | 检查重构播放页是否启用、面板版本是否为 1、名称是否重复，以及是否注册后立刻注销 |
| 重启 AMLL 后内容消失 | 重新检测接收器，核对当前歌曲后再提交最新选择。不要永久缓存首次检测结果 |
