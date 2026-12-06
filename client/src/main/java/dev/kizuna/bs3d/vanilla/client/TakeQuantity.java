package dev.kizuna.bs3d.vanilla.client;

/**
 * 数量条上的那个数：1 到这组的数量之间，拖滑块、滚轮、打数字都改它。只管数值，不画也不发请求。
 * 数字框可以被删空；空着的时候没有可取的数量，「取出」不可用。
 */
final class TakeQuantity {
    private static final int DECIMAL = 10;
    private final int max;
    /** 只能取整组：容器本身、地面背包里的物品。滑块、数字框都不动。 */
    private final boolean locked;
    private int value;
    /** 下一个打进来的数字是替换现在的数，还是接在后面。刚打开和拖过滑块之后是替换。 */
    private boolean fresh = true;

    /** @param max 这组的数量，至少是 1；刚打开时选的是整组 */
    TakeQuantity(int max) {
        this(max, false /* locked */);
    }

    private TakeQuantity(int max, boolean locked) {
        if (max < 1) {
            throw new IllegalArgumentException("这组物品的数量应当至少是 1：" + max);
        }
        this.max = max;
        this.locked = locked;
        this.value = max;
    }

    /** 只能整组取的那种：数量固定在 count 上。 */
    static TakeQuantity whole(int count) {
        return new TakeQuantity(count, true /* locked */);
    }

    int max() {
        return max;
    }

    /** 现在选的数量；数字框被删空时是 0。 */
    int value() {
        return value;
    }

    /** 数字框里显示的字；删空了是空串。 */
    String text() {
        return value == 0 ? "" : Integer.toString(value);
    }

    /** 现在的数量能不能取：1 到 max 之间。 */
    boolean valid() {
        return value >= 1;
    }

    /** 只有一个可选的数量（只有一个，或者只能整组取）：滑块和数字框不可改。 */
    boolean fixed() {
        return locked || max == 1;
    }

    /** 打一个数字。超过这组的数量时停在这组的数量上；开头的 0 不收。 */
    void type(int digit) {
        if (digit < 0 || digit >= DECIMAL) {
            throw new IllegalArgumentException("不是一位数字：" + digit);
        }
        if (locked) {
            return;
        }
        long next = fresh ? digit : (long) value * DECIMAL + digit;
        fresh = false;
        value = (int) Math.min(next, max);
    }

    /** 删掉最后一位；删到没有就空着。 */
    void backspace() {
        if (locked) {
            return;
        }
        fresh = false;
        value /= DECIMAL;
    }

    /** 滑块拖到这个位置：0 是最左（1 个），1 是最右（整组）。 */
    void slide(double fraction) {
        if (locked) {
            return;
        }
        double clamped = Math.max(0, Math.min(1, fraction));
        value = 1 + (int) Math.round(clamped * (max - 1));
        fresh = true;
    }

    /** 滚轮或方向键加减；空着的时候从 1 起。 */
    void nudge(int delta) {
        if (locked) {
            return;
        }
        value = Math.max(1, Math.min(max, Math.max(value, 0) + delta));
        fresh = true;
    }

    /** 现在的数量在滑块上的位置，0 到 1；只有一个可选数量时在最右。 */
    double fraction() {
        if (fixed()) {
            return 1;
        }
        return (Math.max(value, 1) - 1) / (double) (max - 1);
    }
}
