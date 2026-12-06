package dev.kizuna.bs3d.vanilla.client;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 简化视图里随身容器栏上的文字，集中在一处；数字只做排版，不参与任何计算。 */
final class SimpleText {
    static final String HELP_HINT = "展开或收起说明";
    static final String TOTAL_LABEL = "实重 ";
    static final String EFFECTIVE_LABEL = "负重 ";
    static final String PREFERRED_ON_HINT = "优先存入，再点取消";
    static final String PREFERRED_OFF_HINT = "点击设为优先存入";
    /** 数量条上的两个按钮（用户 12-06 原话里的叫法）。 */
    static final String TAKE = "取出";
    static final String CANCEL = "取消";
    /** 块标题前小三角的提示。事实稿，待 Gemini。 */
    static final String EXPAND_HINT = "展开或收起内层容器";
    private static final int GRAM_DECIMALS = 3;
    private static final int SHOWN_DECIMALS = 2;

    private SimpleText() {}

    /** 展开的内层容器那一块的标题：前面带折线。它紧跟在上一级的块后面，不再写装在哪里。 */
    static String childTitle(String title) {
        return "└ " + title;
    }

    /** 地面背包块的标题：带离玩家几个方块。「格」在栏里专指容器的格子，距离不用这个字。 */
    static String groundTitle(String title, int blocks) {
        return title + "（距离 " + blocks + " 方块）";
    }

    /** 悬停清单的一行：物品名，多于一个时后面带数量。 */
    static String listRow(String name, int count) {
        return count > 1 ? name + " ×" + count : name;
    }

    /** 说明卡，一行一条操作；openKey 是打开背包键现在绑的键名。 */
    static String help(String openKey) {
        return "按住 " + openKey + " 左键点物品栏物品，整叠收进随身容器\n"
                + "面板内按住 " + openKey + " 左键物品可取回物品栏\n"
                + "左键拿起内景物品，持物点击容器自动存入\n"
                + "鼠标停在容器内景上滚动滚轮，逐件高亮里面的物品\n"
                + "有高亮时点右键选数量，点「取出」或按回车取回物品栏\n"
                + "对内层容器点右键，或点块标题前的三角，展开或收起内景\n"
                + "左键点容器块标题可设置或取消「优先存入」\n"
                + "鼠标停在块标题上滚动滚轮，上下滚动面板内容\n"
                + openKey + "+C 或右上角按钮换到完整视图，转动镜头、自己摆放\n"
                + "按下并松开 " + openKey + " 关闭界面";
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
