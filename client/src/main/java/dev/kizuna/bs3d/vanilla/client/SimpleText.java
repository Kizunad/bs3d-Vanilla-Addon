package dev.kizuna.bs3d.vanilla.client;

import java.math.BigDecimal;
import java.math.RoundingMode;
import net.minecraft.client.resources.language.I18n;

/** 简化视图里随身容器栏上的文字，集中在一处；数字只做排版，不参与任何计算。 */
final class SimpleText {
    /** 语言键前缀；中文沿用原来的字，见 assets/bs3d_vanilla_addon/lang/zh_cn.json。 */
    private static final String KEY = "bs3d_vanilla.simple.";

    static String helpHint() {
        return I18n.get(KEY + "help_hint");
    }

    static String totalLabel() {
        return I18n.get(KEY + "total_label");
    }

    static String effectiveLabel() {
        return I18n.get(KEY + "effective_label");
    }

    static String preferredOnHint() {
        return I18n.get(KEY + "preferred_on");
    }

    static String preferredOffHint() {
        return I18n.get(KEY + "preferred_off");
    }

    /** 数量条上的两个按钮（用户 12-06 原话里的叫法）。 */
    static String take() {
        return I18n.get(KEY + "take");
    }

    static String cancel() {
        return I18n.get(KEY + "cancel");
    }

    /** 块标题前小三角的提示。 */
    static String expandHint() {
        return I18n.get(KEY + "expand_hint");
    }

    private static final int GRAM_DECIMALS = 3;
    private static final int SHOWN_DECIMALS = 2;

    private SimpleText() {}

    /** 展开的内层容器那一块的标题：前面带折线。它紧跟在上一级的块后面，不再写装在哪里。 */
    static String childTitle(String title) {
        return "└ " + title;
    }

    /** 地面背包块的标题：带离玩家几个方块。「格」在栏里专指容器的格子，距离不用这个字。 */
    static String groundTitle(String title, int blocks) {
        return I18n.get(KEY + "ground_title", title, blocks);
    }

    /** 悬停清单的一行：物品名，多于一个时后面带数量。 */
    static String listRow(String name, int count) {
        return count > 1 ? name + " ×" + count : name;
    }

    /** 说明卡，一行一条操作；openKey 是打开背包键现在绑的键名。 */
    static String help(String openKey) {
        return I18n.get(KEY + "help", openKey);
    }

    /** 克数写成千克，留到 10 克，去掉末尾的零；十进制换算，不经过浮点。 */
    static String kilograms(long grams) {
        var value = BigDecimal.valueOf(grams, GRAM_DECIMALS).setScale(SHOWN_DECIMALS, RoundingMode.HALF_UP);
        if (value.signum() == 0) {
            return "0 kg";
        }
        return value.stripTrailingZeros().toPlainString() + " kg";
    }
}
