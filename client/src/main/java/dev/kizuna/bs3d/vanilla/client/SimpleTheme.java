package dev.kizuna.bs3d.vanilla.client;

import dev.kizuna.inventoryui.client.InventoryUiClient;

import java.util.Map;

/**
 * 简化视图里随身容器栏的颜色令牌。主题在自己的颜色表里写了这些键就用主题的，没写用这里的缺省值：
 * 缺省值是原版容器窗口的中性配色，栏和原版窗口并排时看起来是一套。
 */
public final class SimpleTheme {
    /** 栏底。 */
    public static final String PANEL = "bs3d.simple.panel";
    /** 分隔线、滚动条的槽、空栏里的小人。 */
    public static final String RULE = "bs3d.simple.rule";
    /** 每块内景的底：比栏底深一档，三维格线和物品在上面看得清。 */
    public static final String WELL = "bs3d.simple.well";
    /** 暗边：栏外框、内景底的上边和左边。 */
    public static final String EDGE_DARK = "bs3d.simple.edge.dark";
    /** 亮边：栏内侧高光、内景底的下边和右边。 */
    public static final String EDGE_LIGHT = "bs3d.simple.edge.light";
    /** 文字。 */
    public static final String TEXT = "bs3d.simple.text";
    /** 块标题左侧的色条：普通容器。 */
    public static final String STRIP = "bs3d.simple.strip";
    /** 块标题左侧的色条：设成「优先存入」的容器。 */
    public static final String STRIP_PREFERRED = "bs3d.simple.strip.preferred";
    /** 「优先存入」的块标题底。 */
    public static final String TITLE_PREFERRED = "bs3d.simple.title.preferred";
    /** 鼠标停在块标题上的底。 */
    public static final String HOVER = "bs3d.simple.hover";
    /** 负重条的槽。 */
    public static final String LOAD_TRACK = "bs3d.simple.load.track";
    /** 负重三档：正常、偏重、超重。 */
    public static final String LOAD_NORMAL = "bs3d.simple.load.normal";
    public static final String LOAD_HEAVY = "bs3d.simple.load.heavy";
    public static final String LOAD_OVERLOADED = "bs3d.simple.load.overloaded";
    /** 放不下时来源上的一圈边和状态行的字。 */
    public static final String REJECT = "bs3d.simple.reject";

    private static final Map<String, Integer> DEFAULTS = Map.ofEntries(
            Map.entry(PANEL, 0xFFC6C6C6),
            Map.entry(RULE, 0xFF8B8B8B),
            Map.entry(WELL, 0xFF2B2B2B),
            Map.entry(EDGE_DARK, 0xFF373737),
            Map.entry(EDGE_LIGHT, 0xFFFFFFFF),
            Map.entry(TEXT, 0xFF404040),
            Map.entry(STRIP, 0xFF555555),
            Map.entry(STRIP_PREFERRED, 0xFFFFFFFF),
            Map.entry(TITLE_PREFERRED, 0xFFDADADA),
            Map.entry(HOVER, 0xFFD2D2D2),
            Map.entry(LOAD_TRACK, 0xFF8B8B8B),
            Map.entry(LOAD_NORMAL, 0xFF5FC3A6),
            Map.entry(LOAD_HEAVY, 0xFFE0B040),
            Map.entry(LOAD_OVERLOADED, 0xFFC62F2F),
            Map.entry(REJECT, 0xFFC62F2F));

    private SimpleTheme() {}

    public static int color(String token) {
        Integer fallback = DEFAULTS.get(token);
        if (fallback == null) {
            throw new IllegalArgumentException("不是随身容器栏的颜色令牌：" + token);
        }
        var runtime = InventoryUiClient.runtime();
        var theme = runtime.catalog().themes().get(runtime.theme());
        if (theme == null) {
            return fallback;
        }
        return theme.colors().getOrDefault(token, fallback);
    }

    /** 缺省颜色，给不经过界面框架的单测核对。 */
    static int fallback(String token) {
        return DEFAULTS.get(token);
    }
}
