package dev.kizuna.bs3d.vanilla.smoke;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.FormattedCharSequence;

/**
 * 语言验收用：开着的时候记下这一帧往界面上画的每一段字（{@link dev.kizuna.bs3d.vanilla.smoke.mixin.DrawnTextMixin}
 * 从 GuiGraphicsExtractor 的 text 各入口喂进来）。只在冒烟源集里。绘制在客户端主线程，不用同步。
 */
public final class DrawnText {
    private static boolean recording;
    private static final List<String> TEXTS = new ArrayList<>();

    private DrawnText() {}

    public static void start() {
        TEXTS.clear();
        recording = true;
    }

    public static List<String> stop() {
        recording = false;
        return List.copyOf(TEXTS);
    }

    public static void add(String text) {
        if (recording && text != null && !text.isBlank()) {
            TEXTS.add(text);
        }
    }

    public static void add(FormattedCharSequence text) {
        if (!recording || text == null) {
            return;
        }
        var out = new StringBuilder();
        text.accept((index, style, codePoint) -> {
            out.appendCodePoint(codePoint);
            return true;
        });
        add(out.toString());
    }
}
