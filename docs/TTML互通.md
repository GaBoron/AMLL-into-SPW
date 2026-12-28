# TTML 接入指南

[项目首页](../README.md) · [文档中心](README.md) · [示例](../examples/README.md) · [第一次发送](#第一次发送歌词) · [协议](#协议-1) · [生命周期](#输出与生命周期)

AMLL into SPW 向歌词插件提供进程内 TTML 接口。发送端可提交原始 XML，保留演唱者、背景人声、翻译、音译和注音。

接口通过 JVM 平台 MBeanServer 发现，跨 PF4J 类加载器工作。仅在 AMLL into SPW 启用期间注册。

如需补充作者、匹配来源等 key/value 信息，可另外使用 [底部信息栏接口](底部信息栏接口.md)。该接口独立于 TTML 提交，统一生成 `From: …`。

## 第一次发送歌词

先确认你拿到的是完整的 TTML XML。把原文和毫秒偏移分别传给 AMLL，保留原来的宿主歌词输出。

| 你的操作 | 调用 | 预期结果 |
| --- | --- | --- |
| 额外找到一份原始歌词 | `submit` | 没有更高优先级的歌词来源时使用它 |
| 用户明确选择了一份 TTML | `select` 传 XML | 覆盖自动发现的歌词版本 |
| 用户改用普通歌词 | `select` 传空字符串 | 继续跟随宿主，即使本地有 TTML |
| 用户撤回选择 | `clear` | 恢复正常歌词来源优先级 |

### 试着提交一行

在[准备好接收器示例](../examples/README.md#接入自己的插件)后，将下面片段放在插件的后台任务里。`id` 和 `path` 来自同一首正在播放的歌曲。先选没有更高优先级歌词来源的歌曲测试。

```java
String xml = """
    <tt xmlns="http://www.w3.org/ns/ttml"><body><div>
      <p begin="00:00:01.000" end="00:00:04.000">示例歌词</p>
    </div></body></tt>
    """;
boolean accepted = TtmlExample.submit(id, path, xml, 200L);
```

返回 `true` 后从头播放。没有其他偏移和更高优先级来源时，这行应在 1.2 秒左右开始显示。返回 `false` 时保留原有歌词，先核对歌曲是否已切换，再检查 XML 和时间轴。

### 用户切换来源时

以下三行分别放在对应的操作回调中，每次只执行需要的一行。完整方法见 [TtmlExample.java](../examples/TtmlExample.java)。

```java
TtmlExample.select(id, path, xml, 200L); // 用户指定原文
TtmlExample.select(id, path, "", 0L);    // 用户选择普通歌词
TtmlExample.clear(id, path);             // 用户撤回外部选择
```

> [!TIP]
> 提交成功但仍显示其他来源的歌词时，先看下方的优先级。只有负责宿主歌词选择的插件才应使用 `selectLyrics`。

## 协议 1

ObjectName：`io.github.gaboron.amllspw:type=TtmlReceiver,version=1`

| 属性或操作 | 类型与含义 |
| --- | --- |
| `ProtocolVersion` | 只读 `int`，当前为 `1` |
| `Active` | 只读 `boolean`，接收器是否启用 |
| `submitTtml(String trackId, String audioPath, String ttml, long offsetMs)` | 返回 `boolean`，只接受当前歌曲的有效原始 TTML |
| `selectLyrics(String trackId, String audioPath, String ttml, long offsetMs)` | 返回 `boolean`，声明宿主当前采用的歌词来源；TTML 优先于自动发现的歌词，空字符串表示跟随宿主解析的歌词 |
| `clearTtml(String trackId, String audioPath)` | 返回 `boolean`，撤回当前歌曲的外部 TTML，恢复正常歌词来源优先级 |

`trackId` 使用 Workshop API 的 `MediaItem.id`，未提供时允许空字符串。`audioPath` 使用 `MediaItem.path`，文件路径规范化后比较，网络和自定义 URI 按原值比较，两端 ID 均非空时也必须匹配。Windows 文件路径不区分大小写。宿主仅提供稳定 ID 时允许两端路径均为空。私有播放器的会话和曲目身份接入见[通用外部播放 API](https://github.com/GaBoron/SPW-Lyrics/blob/main/docs/external-playback-api.md)。

`submitTtml` 的 `ttml` 必须是未经 SPL 转换的完整 XML。上限为 4,000,000 个字符，禁用 DTD 和外部实体。`offsetMs` 是发送端的额外单曲偏移：正数延后显示，负数提前显示，范围为 ±86,400,000 毫秒。XML 时间戳保持原值；不要先给 XML 加同一份偏移，也不要再次传入 SPW 全局歌词偏移。

`submitTtml` 会读取当前歌曲并解析 XML，必须在后台线程调用。返回 `true` 表示原始 TTML 已被接受。返回 `false` 或发生 JMX 调用异常时，应继续既有的 SPL/普通歌词流程。接收器会拒收换歌后的迟到结果、无效 XML、空时间轴和超限输入。重复提交同一首歌是允许的。

普通 `submitTtml` 的优先级低于显式选择、SPW Lyrics 的可用当前曲目快照及本地 TTML，高于 SPW 已解析的 SPL/LRC。完整顺序见[歌词来源与优先级](功能说明.md#歌词来源与优先级)。`offsetMs` 只应用于本接口提供的 TTML。

控制宿主歌词来源的插件应使用 `selectLyrics` 同步同一选择。它覆盖 SPW Lyrics 快照及本地 TTML 自动发现；`ttml` 为有效 XML 时显示该原文，为空字符串时跟随宿主 SPL/LRC（包括清空后的空歌词），偏移为 0。撤回时调用 `clearTtml`。该操作是协议 1 的可选扩展，发送端通过 MBeanInfo 检测。

## 通用调用模板

下面的 Java 类只依赖 JDK，可用于任意 SPW 歌词插件的后台输出流程。每次调用都重新检查接收器，兼容双方插件独立启停。

<details>
<summary>展开原生 JMX 调用模板（无需 Receiver.java）</summary>

```java
import java.lang.management.ManagementFactory;
import javax.management.ObjectName;

public final class TtmlClient {
    public static boolean submit(String trackId, String path, String rawTtml, long delayMs) {
        if (path == null || rawTtml == null
                || (path.isBlank() && (trackId == null || trackId.isBlank()))) return false;
        return invoke("submitTtml",
                new Object[]{trackId == null ? "" : trackId, path, rawTtml, delayMs},
                new String[]{"java.lang.String", "java.lang.String", "java.lang.String", "long"});
    }

    public static boolean clear(String trackId, String path) {
        if (path == null || (path.isBlank() && (trackId == null || trackId.isBlank()))) return false;
        return invoke("clearTtml", new Object[]{trackId == null ? "" : trackId, path},
                new String[]{"java.lang.String", "java.lang.String"});
    }

    private static boolean invoke(String operation, Object[] arguments, String[] signature) {
        try {
            var server = ManagementFactory.getPlatformMBeanServer();
            var target = new ObjectName("io.github.gaboron.amllspw:type=TtmlReceiver,version=1");
            if (!server.isRegistered(target)
                    || !Integer.valueOf(1).equals(server.getAttribute(target, "ProtocolVersion"))
                    || !Boolean.TRUE.equals(server.getAttribute(target, "Active"))) return false;
            return Boolean.TRUE.equals(server.invoke(target, operation, arguments, signature));
        } catch (Exception unavailable) {
            return false;
        }
    }
}
```

</details>

## 输出与生命周期

建议用统一的后台输出入口覆盖同名/内嵌 TTML、原始缓存、自动获取、手动选择、后台质量升级和单曲偏移更新：

1. 保存原始 XML，并保留现有普通歌词输出或可恢复的转换路径。没有原始 TTML 时继续普通歌词流程；不要把 SPL 转回 TTML 冒充原始歌词。
2. 提交前后核对歌曲 ID、路径和选择版本，忽略切歌或撤回后的异步结果。同一首歌的新旧结果也应按版本区分。提交、撤回和重试通过同一队列串行执行，避免旧任务清除新选择。
3. 传递未改写的 XML 和独立单曲偏移；偏移改变时重新提交。即使接收成功，也可以继续向宿主输出普通歌词时间轴，供其他歌词界面、插件停用后的回退等场景使用。
4. 接收器后启用或重新注册时，重新提交当前选择；暂停时也允许提交。可监听 `MBeanServerDelegate` 的注册/注销通知并更新实例代号，或定期重新检测。仅缓存“存在”这一布尔值会漏掉两次检测之间的停用再启用。
5. 用户明确切换到普通歌词时，调用 `select` 并传入空字符串；撤回外部选择或发送端停用时，调用 `clear`。接收器停用、卸载或权限撤销后继续普通歌词输出，清理监听器和后台任务；再次可用后重新协商。
