/** 仅演示频谱数据格式。用自己在后台算好的频谱帧替换示例数组。 */
public final class SpectrumExample {
    public interface Source {
        Object[] spectrum(String path, long positionMs);
    }

    public static class Demo implements Source {
        public Object[] spectrum(String path, long positionMs) {
            // 只响应示例曲目的第一秒。其他曲目或暂时没有数据时返回 null。
            if (!"demo.flac".equals(path) || positionMs < 0 || positionMs >= 1000) return null;
            float[] bins = new float[512];
            bins[4] = 0.8f;
            bins[12] = 0.3f;
            // 顺序固定：采样率（整数 Hz）、线性 FFT 幅值、可选的短窗口细节数组。
            return new Object[]{48000, bins, null};
        }
    }
}
