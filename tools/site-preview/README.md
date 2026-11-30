# 网站演示素材

网站用原生 Compose 播放页离屏渲染。演示使用设定好的时间轴、影像封面与插件内置诗词。影像来源及使用条款见 [第三方声明](../../THIRD_PARTY_NOTICES.md#官网与-readme-演示素材)。浏览器播放无音轨的 MP4。封装时将片尾和片头短暂叠接，保持循环边界连续。

需要项目使用的 JDK、Python、Pillow 和 imageio-ffmpeg。从仓库根目录运行，给中间帧指定仓库外的目录。

```powershell
python tools/site-preview/render.py "$env:TEMP/amll-site-capture"
```

使用 `--clip immersive` 只更新一个片段，可重复指定。已经导出原生帧时可加 `--encode-only`。MP4 与 WebP 封面输出到 `site/assets/demos/`。

更新首屏或沉浸切换视频时，脚本会同步导出 `site/assets/readme/` 中的 GIF。运行 `python tools/site-preview/render.py --readme-only` 可以从现有视频单独更新 README 动图。
