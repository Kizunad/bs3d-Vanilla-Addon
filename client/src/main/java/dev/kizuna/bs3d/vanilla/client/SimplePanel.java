package dev.kizuna.bs3d.vanilla.client;

import dev.kizuna.backpack3d.client.ContainerDetails;
import dev.kizuna.backpack3d.client.InteriorRenderer;
import dev.kizuna.backpack3d.client.InteriorRenderer.Rect;
import dev.kizuna.backpack3d.client.ViewGlyphs;
import dev.kizuna.backpack3d.client.VolumeModule;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Item;
import dev.kizuna.backpack3d.world.GroundBagBlockEntity;
import dev.kizuna.inventoryui.client.InventoryUiClient;
import dev.kizuna.inventoryui.client.PanelFrame;
import dev.kizuna.inventoryui.theme.ThemeTokens;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

/**
 * 简化视图里原版页面右侧的随身容器栏：身上每件容器一块，每块是一小块固定镜头的三维内景，物品照真实位置摆。
 * 这里不能转镜头、不能选格子；物品靠快捷操作自动存取，要自己摆去完整视图。
 * 只读 BS3D 的权威快照来画，不保存任何库存；位置由 {@link SimpleLayout} 算。
 *
 * <p>画法是界面框架的那一套：外框交给 {@link PanelFrame}，颜色全部读框架的主题令牌，这里没有颜色字面量。
 * 玩家换主题或换界面版本，下一帧就跟着变。
 */
final class SimplePanel {
    // 以下尺寸都是 GUI 逻辑像素，相对栏的左上角。
    private static final int SIDE_PIXELS = 7;
    private static final int TOP_TEXT_Y = 5;
    private static final int LOAD_GAP_PIXELS = 8;
    private static final int LOAD_LINE_PIXELS = 10;
    private static final int TOOL_ROW_Y = 18;
    private static final int BUTTON_GAP_PIXELS = 2;
    private static final int BAR_Y = 22;
    private static final int BAR_WIDTH_PIXELS = 100;
    private static final int BAR_HEIGHT_PIXELS = 3;
    private static final int BAR_BUTTON_GAP_PIXELS = 6;
    private static final int RULE_Y = 32;
    private static final int VIEWPORT_TOP = 34;
    /** 第一行块和分隔线之间、最后一行块和状态行之间的空。 */
    private static final int CONTENT_PAD_PIXELS = 2;
    private static final int STATUS_PIXELS = 10;
    private static final int BOTTOM_PAD_PIXELS = 4;
    private static final int STRIP_WIDTH_PIXELS = 2;
    /** 负重条上档位刻度比条高出多少。 */
    private static final int TICK_OVERHANG_PIXELS = 1;
    /** 放不下时那一圈边：粗两像素、断成一段一段，不只靠颜色和占用轮廓区分。 */
    private static final int REJECT_EDGE_PIXELS = 2;
    private static final int REJECT_DASH_PIXELS = 4;
    private static final int REJECT_GAP_PIXELS = 2;
    private static final int TITLE_TEXT_X = 5;
    private static final int TITLE_TEXT_Y = 2;
    private static final int TITLE_GAP_PIXELS = 4;
    private static final int SCROLLBAR_WIDTH_PIXELS = 2;
    private static final int SCROLLBAR_MIN_PIXELS = 8;
    private static final int HELP_LINE_GAP_PIXELS = 2;
    /** 鼠标不在任何内景上时传给渲染器的坐标：固定镜头的内景不提示落点格。 */
    private static final int NOWHERE = -10_000;
    /** 地面背包的距离每隔这么久重找一次，毫秒。 */
    private static final long GROUND_REFRESH_MILLIS = 500;
    /** 地面背包最远在这么多格内，再远服务器就收回访问。 */
    private static final int GROUND_REACH_BLOCKS = 6;
    private static final long BLINK_MILLIS = 500;
    /** 放不下时抖动持续几刻、左右各偏几像素。 */
    private static final int SHAKE_TICKS = 6;
    private static final int SHAKE_PIXELS = 2;
    /** 状态行显示多少刻（三秒），其中最后多少刻用来淡出。按游戏刻计，游戏暂停时不走。 */
    private static final int STATUS_TICKS = 60;
    private static final int STATUS_FADE_TICKS = 10;
    private static final int OPAQUE = 0xFF;
    private static final int RGB_MASK = 0x00FFFFFF;
    private static final int ALPHA_SHIFT = 24;
    /** 文字的不透明度低于这个值时原版当成全透明处理，淡出到这里就不画了。 */
    private static final int MIN_TEXT_ALPHA = 8;

    private final VolumeModule volume;
    private final Set<String> expanded = new HashSet<>();
    private final Map<String, InteriorRenderer> interiors = new HashMap<>();
    private final Map<String, Integer> groundDistances = new HashMap<>();
    private long groundRead;
    private List<Block> blocks = List.of();
    private List<SimpleLayout.Tile> tiles = List.of();
    private Rect frame = new Rect(0, 0, 0, 0);
    private int scroll;
    private boolean help;
    /** 顶行两个数一行写不下时分成两行，下面的按钮、负重条和内容整体下移这么多。 */
    private int headerExtra;
    private String status = "";
    /** 状态行已经显示了多少刻。 */
    private int statusAge;
    /** 最近一次放不下时要抖的那一块；来源不是内景里的物品时为空串。 */
    private String shaken = "";

    /**
     * 页面给栏的地方。
     *
     * @param base 起始位置和最小尺寸
     * @param bounds 内容多了能长到的最大范围
     */
    record Place(Rect base, Rect bounds) {}

    /** 一块要画的容器：depth 是嵌套层数。 */
    private record Block(Container container, int depth) {}

    /** 栏上能点到的东西。 */
    enum Target {
        NONE,
        FULL_VIEW,
        INFO,
        TITLE,
        ITEM,
        /** 某一块的内景里，但没点在物品上。 */
        VIEW,
        BACKGROUND
    }

    /**
     * 一次命中。
     *
     * @param container 命中的那一块的容器实例号；按钮和空白处为空串
     * @param item 命中的物品实例号；没点在物品上为空串
     */
    record Hit(Target target, String container, String item) {
        static final Hit NONE = new Hit(Target.NONE, "", "");

        /** 点在某一块上（标题、内景或内景里的物品）。 */
        boolean onBlock() {
            return !container.isEmpty();
        }
    }

    SimplePanel(VolumeModule volume) {
        this.volume = volume;
    }

    boolean helpVisible() {
        return help;
    }

    void closeHelp() {
        help = false;
    }

    // ---------- 数据 ----------

    private void rebuild(Place place) {
        // 每帧和每次输入前都按最新快照重排，栏自己不缓存库存。
        headerExtra = loadFitsOneLine(place.base().width()) ? 0 : LOAD_LINE_PIXELS;
        var state = volume.state();
        var byId = new HashMap<String, Container>();
        for (Container container : state.getContainersList()) {
            byId.put(container.getId(), container);
        }
        var children = new HashMap<String, List<Item>>();
        for (Item item : state.getItemsList()) {
            if (byId.containsKey(item.getId())) {
                children.computeIfAbsent(item.getContainer(), ignored -> new ArrayList<>()).add(item);
            }
        }
        expanded.retainAll(byId.keySet());
        var next = new ArrayList<Block>();
        for (Container root : SimpleLayout.roots(state.getContainersList())) {
            collect(root, 0, byId, children, next);
        }
        blocks = List.copyOf(next);
        var entries = new ArrayList<SimpleLayout.Entry>();
        var shown = new HashSet<String>();
        for (Block block : blocks) {
            float[] extent = InteriorRenderer.fixedExtent(block.container().getSize());
            entries.add(new SimpleLayout.Entry(block.container().getId(), block.depth(), extent[0], extent[1]));
            shown.add(block.container().getId());
        }
        interiors.keySet().retainAll(shown);
        tiles = SimpleLayout.arrange(place.base().width() - SIDE_PIXELS * 2, entries);
        int content = SimpleLayout.height(tiles);
        int chrome = VIEWPORT_TOP + headerExtra + CONTENT_PAD_PIXELS * 2 + STATUS_PIXELS + BOTTOM_PAD_PIXELS;
        frame = SimpleLayout.frame(place.base(), place.bounds(), chrome + content);
        scroll = SimpleLayout.clampScroll(scroll, content, contentHeight());
    }

    private void collect(Container container, int depth, Map<String, Container> byId,
                         Map<String, List<Item>> children, List<Block> result) {
        result.add(new Block(container, depth));
        var inside = new ArrayList<>(children.getOrDefault(container.getId(), List.of()));
        // 展开的内层容器紧跟在上一级的块后面；同一级里按摆放位置排，不因为别的物品进出而换位。
        inside.sort(Comparator.<Item>comparingInt(item -> item.getCell().getY())
                .thenComparingInt(item -> item.getCell().getZ())
                .thenComparingInt(item -> item.getCell().getX())
                .thenComparing(Item::getId));
        for (Item item : inside) {
            if (expanded.contains(item.getId())) {
                collect(byId.get(item.getId()), depth + 1, byId, children, result);
            }
        }
    }

    private boolean isContainer(String item) {
        return !item.isEmpty()
                && volume.state().getContainersList().stream().anyMatch(value -> value.getId().equals(item));
    }

    private Block block(String container) {
        for (Block block : blocks) {
            if (block.container().getId().equals(container)) {
                return block;
            }
        }
        return null;
    }

    // ---------- 区域 ----------

    /** 栏现在占的地方：内容多了会比页面给的起始尺寸高。 */
    Rect frame(Place place) {
        rebuild(place);
        return frame;
    }

    private boolean loadFitsOneLine(int width) {
        // 窄栏上「实重」「负重」并排放不下，各占一行。
        var load = ContainerDetails.load();
        if (load.isEmpty()) {
            return true;
        }
        var font = Minecraft.getInstance().font;
        int needed = font.width(totalText(load.get())) + LOAD_GAP_PIXELS + font.width(effectiveText(load.get()));
        return needed <= width - SIDE_PIXELS * 2;
    }

    private static String totalText(ContainerDetails.Load load) {
        return SimpleText.TOTAL_LABEL + SimpleText.kilograms(load.totalGrams());
    }

    private static String effectiveText(ContainerDetails.Load load) {
        return SimpleText.EFFECTIVE_LABEL + SimpleText.kilograms(load.effectiveGrams());
    }

    /** 顶行以下、状态行以上：块在这里面滚动。 */
    private Rect viewport() {
        int top = frame.y() + VIEWPORT_TOP + headerExtra;
        int bottom = frame.bottom() - STATUS_PIXELS - BOTTOM_PAD_PIXELS;
        return new Rect(frame.x(), top, frame.width(), Math.max(0, bottom - top));
    }

    private int contentHeight() {
        return Math.max(0, viewport().height() - CONTENT_PAD_PIXELS * 2);
    }

    private int tileX(SimpleLayout.Tile tile) {
        return frame.x() + SIDE_PIXELS + tile.left();
    }

    private int tileY(SimpleLayout.Tile tile) {
        return viewport().y() + CONTENT_PAD_PIXELS + tile.top() - scroll;
    }

    private int infoX() {
        return frame.right() - SIDE_PIXELS - ViewGlyphs.SIZE;
    }

    private int fullViewX() {
        return infoX() - BUTTON_GAP_PIXELS - ViewGlyphs.SIZE;
    }

    private int buttonY() {
        return frame.y() + TOOL_ROW_Y + headerExtra;
    }

    Hit hit(Place place, double x, double y) {
        rebuild(place);
        if (!frame.contains(x, y)) {
            return Hit.NONE;
        }
        if (ViewGlyphs.contains(fullViewX(), buttonY(), x, y)) {
            return new Hit(Target.FULL_VIEW, "", "");
        }
        if (ViewGlyphs.contains(infoX(), buttonY(), x, y)) {
            return new Hit(Target.INFO, "", "");
        }
        Rect view = viewport();
        if (help || !view.contains(x, y)) {
            return new Hit(Target.BACKGROUND, "", "");
        }
        for (SimpleLayout.Tile tile : tiles) {
            int left = tileX(tile);
            int top = tileY(tile);
            if (x < left || x >= left + tile.width() || y < top || y >= top + tile.height()) {
                continue;
            }
            if (y < top + SimpleLayout.TITLE_PIXELS) {
                return new Hit(Target.TITLE, tile.container(), "");
            }
            // 物品的命中用上一帧画内景时算出的投影，和眼睛看到的是同一份。
            var interior = interiors.get(tile.container());
            String item = interior == null ? "" : interior.itemAt(x, y);
            return new Hit(item.isEmpty() ? Target.VIEW : Target.ITEM, tile.container(), item);
        }
        return new Hit(Target.BACKGROUND, "", "");
    }

    /** 这一点上的物品；不在物品上返回空栈。给页面出原版物品提示用。 */
    ItemStack stackAt(Place place, double x, double y) {
        var hit = hit(place, x, y);
        return hit.target() == Target.ITEM ? volume.stack(hit.item()) : ItemStack.EMPTY;
    }

    // ---------- 输入 ----------

    boolean scroll(Place place, double x, double y, double amount) {
        rebuild(place);
        if (!frame.contains(x, y)) {
            return false;
        }
        scroll = SimpleLayout.clampScroll(scroll - (int) Math.round(amount * SimpleLayout.SCROLL_STEP_PIXELS),
                SimpleLayout.height(tiles), contentHeight());
        return true;
    }

    void toggleHelp() {
        help = !help;
    }

    /** 右键内景里的内层容器：展开或收起它的块。返回 true 表示点中的确实是一件容器。 */
    boolean toggleChild(Hit hit) {
        if (hit.target() != Target.ITEM || !isContainer(hit.item())) {
            return false;
        }
        if (!expanded.remove(hit.item())) {
            expanded.add(hit.item());
        }
        return true;
    }

    /** 把指定容器的块滚到看得见的地方；它是没展开的内层容器时什么都不做。 */
    void reveal(Place place, String container) {
        rebuild(place);
        help = false;
        for (SimpleLayout.Tile tile : tiles) {
            if (tile.container().equals(container)) {
                int height = contentHeight();
                if (tile.top() < scroll || tile.bottom() > scroll + height) {
                    scroll = SimpleLayout.clampScroll(tile.top(), SimpleLayout.height(tiles), height);
                }
                return;
            }
        }
    }

    /**
     * 一次操作被拒绝：状态行写原因，来源是内景里的物品时它那一块抖一下、描红边。
     *
     * @param container 来源物品所在的容器实例号；来源不在内景里传空串
     */
    void rejected(String container, String reason) {
        status = reason;
        statusAge = 0;
        shaken = container;
    }

    /** 每个客户端刻调一次：状态行和抖动按刻计时，到时间清掉。 */
    void tick() {
        if (status.isEmpty()) {
            return;
        }
        statusAge++;
        if (statusAge >= STATUS_TICKS) {
            status = "";
            shaken = "";
        }
    }

    // ---------- 绘制 ----------

    /**
     * @param interactive 鼠标悬停要不要高亮物品、标题和按钮
     * @param tooltips 要不要出标题提示；光标上带着物品或正等回执时不出
     */
    void draw(GuiGraphicsExtractor context, Place place, int mouseX, int mouseY, boolean interactive,
              boolean tooltips) {
        rebuild(place);
        var font = Minecraft.getInstance().font;
        drawFrame(context);
        drawLoad(context, font);
        drawButtons(context, font, mouseX, mouseY, interactive);
        Rect view = viewport();
        Hit hovered = interactive ? hit(place, mouseX, mouseY) : Hit.NONE;
        if (help) {
            drawHelp(context, font, view);
        } else if (blocks.isEmpty()) {
            drawEmpty(context, view);
        } else {
            context.enableScissor(view.x(), view.y(), view.right(), view.bottom());
            try {
                for (int index = 0; index < tiles.size(); index++) {
                    drawTile(context, font, view, tiles.get(index), blocks.get(index), hovered);
                }
            } finally {
                context.disableScissor();
            }
            drawScrollbar(context, view);
        }
        drawStatus(context, font);
        if (tooltips && hovered.target() == Target.TITLE) {
            drawTitleTooltip(context, font, hovered.container(), mouseX, mouseY);
        }
    }

    private void drawFrame(GuiGraphicsExtractor context) {
        // 外框和界面框架的窗口是同一段画法：阴影、底、边都按现在的界面版本和主题来。
        PanelFrame.draw(context, InventoryUiClient.runtime(), frame.x(), frame.y(), frame.width(), frame.height());
        int rule = frame.y() + RULE_Y + headerExtra;
        context.fill(frame.x() + SIDE_PIXELS, rule, frame.right() - SIDE_PIXELS, rule + 1,
                color(ThemeTokens.HEADER_RULE));
    }

    private void drawLoad(GuiGraphicsExtractor context, Font font) {
        // 重量还没同步或算不出时两个数都不画，不把未知显示成 0。
        Optional<ContainerDetails.Load> reading = ContainerDetails.load();
        if (reading.isEmpty()) {
            return;
        }
        var load = reading.get();
        int x = frame.x() + SIDE_PIXELS;
        int y = frame.y() + TOP_TEXT_Y;
        String total = totalText(load);
        context.text(font, total, x, y, color(ThemeTokens.TEXT), false /* shadow */);
        if (headerExtra > 0) {
            y += LOAD_LINE_PIXELS;
        } else {
            x += font.width(total) + LOAD_GAP_PIXELS;
        }
        context.text(font, SimpleText.EFFECTIVE_LABEL, x, y, color(ThemeTokens.TEXT), false /* shadow */);
        x += font.width(SimpleText.EFFECTIVE_LABEL);
        context.text(font, SimpleText.kilograms(load.effectiveGrams()), x, y, loadTextColor(load),
                false /* shadow */);
        drawLoadBar(context, load);
    }

    private static int loadTextColor(ContainerDetails.Load load) {
        // 没有档位或落在正常档时数字用普通文字色，偏重和超重跟负重条同色。
        return switch (load.level()) {
            case NORMAL -> color(ThemeTokens.TEXT);
            case HEAVY -> color(ThemeTokens.WARNING);
            case OVERLOADED -> color(ThemeTokens.INPUT_ERROR);
        };
    }

    private static int loadBarColor(ContainerDetails.Level level) {
        // 正常用主题的进度色，偏重用警示色，超重用错误色。
        return switch (level) {
            case NORMAL -> color(ThemeTokens.PROGRESS_FILL);
            case HEAVY -> color(ThemeTokens.WARNING);
            case OVERLOADED -> color(ThemeTokens.INPUT_ERROR);
        };
    }

    private void drawLoadBar(GuiGraphicsExtractor context, ContainerDetails.Load load) {
        // 档位由做惩罚的附属登记；一条都没有时不知道满格是多少，负重条不亮。
        if (load.tiers().isEmpty()) {
            return;
        }
        long full = load.tiers().getLast().fromGrams();
        if (full <= 0) {
            return;
        }
        int left = frame.x() + SIDE_PIXELS;
        int top = frame.y() + BAR_Y + headerExtra;
        int width = Math.min(BAR_WIDTH_PIXELS, fullViewX() - BAR_BUTTON_GAP_PIXELS - left);
        if (width <= 0) {
            return;
        }
        context.fill(left, top, left + width, top + BAR_HEIGHT_PIXELS, color(ThemeTokens.PROGRESS_TRACK));
        // 最后一档的起点画在条的最右端：到了那里条就满了。
        long shown = Math.min(load.effectiveGrams(), full);
        int filled = (int) (shown * width / full);
        context.fill(left, top, left + filled, top + BAR_HEIGHT_PIXELS, loadBarColor(load.level()));
        for (var tier : load.tiers()) {
            if (tier.fromGrams() <= 0 || tier.fromGrams() >= full) {
                continue;
            }
            int line = left + (int) (tier.fromGrams() * width / full);
            // 刻度比条上下各高出一像素：条填过去以后还看得见档位在哪。
            context.fill(line, top - TICK_OVERHANG_PIXELS, line + 1, top + BAR_HEIGHT_PIXELS + TICK_OVERHANG_PIXELS,
                    color(ThemeTokens.MUTED_TEXT));
        }
    }

    private void drawButtons(GuiGraphicsExtractor context, Font font, int mouseX, int mouseY, boolean interactive) {
        int y = buttonY();
        int fullX = fullViewX();
        int infoX = infoX();
        boolean overFull = interactive && ViewGlyphs.contains(fullX, y, mouseX, mouseY);
        boolean overInfo = interactive && ViewGlyphs.contains(infoX, y, mouseX, mouseY);
        ViewGlyphs.draw(context, ViewGlyphs.Glyph.FULL, fullX, y, buttonColors(overFull));
        // 「i」按钮和视图按钮同一个底，只把图形换成字母。
        var infoColors = buttonColors(overInfo || help);
        context.fill(infoX, y, infoX + ViewGlyphs.SIZE, y + ViewGlyphs.SIZE, infoColors.face());
        context.outline(infoX, y, ViewGlyphs.SIZE, ViewGlyphs.SIZE, infoColors.edge());
        context.text(font, "i", infoX + (ViewGlyphs.SIZE - font.width("i")) / 2 + 1,
                y + (ViewGlyphs.SIZE - font.lineHeight) / 2 + 1, infoColors.ink(), false /* shadow */);
        if (overFull) {
            context.setTooltipForNextFrame(font, Component.literal(ViewGlyphs.Glyph.FULL.hint()), mouseX, mouseY);
        } else if (overInfo) {
            context.setTooltipForNextFrame(font, Component.literal(SimpleText.HELP_HINT), mouseX, mouseY);
        }
    }

    private static ViewGlyphs.Colors buttonColors(boolean lit) {
        return new ViewGlyphs.Colors(
                color(lit ? ThemeTokens.CONTROL_HOVER : ThemeTokens.CONTROL),
                color(ThemeTokens.INVENTORY_BORDER),
                color(ThemeTokens.TEXT));
    }

    private void drawTile(GuiGraphicsExtractor context, Font font, Rect view, SimpleLayout.Tile tile, Block block,
                          Hit hovered) {
        int left = tileX(tile);
        int top = tileY(tile);
        String id = tile.container();
        var interior = interiors.computeIfAbsent(id, ignored -> new InteriorRenderer());
        if (top >= view.bottom() || top + tile.height() <= view.y()) {
            // 滚出视口的块不画，上一帧留下的投影也作废，免得点到看不见的物品。
            interior.invalidateHits();
            return;
        }
        boolean overTitle = hovered.target() == Target.TITLE && hovered.container().equals(id);
        drawTitle(context, font, tile, block, left, top, overTitle);
        boolean rejecting = rejecting() && shaken.equals(id);
        int shift = rejecting ? shake() : 0;
        int wellTop = top + SimpleLayout.TITLE_PIXELS;
        // 内景的底和框架里的模型预览同一个底色；边是一圈细线，鼠标在这一块上时换成悬停边。
        context.fill(left, wellTop, left + tile.width(), top + tile.height(), color(ThemeTokens.PREVIEW_BACKGROUND));
        String lit = hovered.target() == Target.ITEM && hovered.container().equals(id) ? hovered.item() : "";
        interior.drawFixed(context, volume, block.container(),
                new Rect(left + shift, wellTop, tile.width(), tile.viewHeight()), NOWHERE, NOWHERE, lit,
                tile.cellPixels());
        if (rejecting) {
            drawRejectEdge(context, left + shift, wellTop, tile.width(), tile.viewHeight());
        } else {
            boolean over = hovered.container().equals(id);
            context.outline(left, wellTop, tile.width(), tile.height() - SimpleLayout.TITLE_PIXELS,
                    color(over ? ThemeTokens.INVENTORY_HOVER_BORDER : ThemeTokens.INVENTORY_BORDER));
        }
    }

    /**
     * 放不下时来源那一块的边：错误色、粗两像素、四角实心、四条边断成一段一段。强调色偏红的主题里，
     * 占用轮廓也是红的细实线，靠粗细和断续还分得出来。
     */
    private static void drawRejectEdge(GuiGraphicsExtractor context, int x, int y, int width, int height) {
        int tint = color(ThemeTokens.INPUT_ERROR);
        int edge = REJECT_EDGE_PIXELS;
        int corner = REJECT_DASH_PIXELS;
        int right = x + width;
        int bottom = y + height;
        for (int cx : new int[] {x, right - corner}) {
            context.fill(cx, y, cx + corner, y + edge, tint);
            context.fill(cx, bottom - edge, cx + corner, bottom, tint);
        }
        for (int cy : new int[] {y, bottom - corner}) {
            context.fill(x, cy, x + edge, cy + corner, tint);
            context.fill(right - edge, cy, right, cy + corner, tint);
        }
        int step = REJECT_DASH_PIXELS + REJECT_GAP_PIXELS;
        for (int dx = x + corner + REJECT_GAP_PIXELS; dx + REJECT_DASH_PIXELS <= right - corner - REJECT_GAP_PIXELS;
                dx += step) {
            context.fill(dx, y, dx + REJECT_DASH_PIXELS, y + edge, tint);
            context.fill(dx, bottom - edge, dx + REJECT_DASH_PIXELS, bottom, tint);
        }
        for (int dy = y + corner + REJECT_GAP_PIXELS; dy + REJECT_DASH_PIXELS <= bottom - corner - REJECT_GAP_PIXELS;
                dy += step) {
            context.fill(x, dy, x + edge, dy + REJECT_DASH_PIXELS, tint);
            context.fill(right - edge, dy, right, dy + REJECT_DASH_PIXELS, tint);
        }
    }

    /** 抖动这一刻往哪边偏：头几刻左右交替各偏两像素，过后归零。 */
    private int shake() {
        if (statusAge >= SHAKE_TICKS) {
            return 0;
        }
        return statusAge % 2 == 0 ? SHAKE_PIXELS : -SHAKE_PIXELS;
    }

    /** 放不下时来源往哪边偏；没在抖返回 0。给页面抖原版格子上的红框用，和内景的抖动同一个节拍。 */
    int shakeOffset() {
        return rejecting() ? shake() : 0;
    }

    /** 放不下的反馈还在显示。 */
    boolean rejecting() {
        return !status.isEmpty();
    }

    private void drawTitle(GuiGraphicsExtractor context, Font font, SimpleLayout.Tile tile, Block block, int left,
                           int top, boolean hovered) {
        String id = tile.container();
        boolean preferred = volume.preferredContainer().equals(id);
        int right = left + tile.width();
        int bottom = top + SimpleLayout.TITLE_PIXELS;
        // 标题底是框架窗口标题栏的那两色渐变；主题把它设成透明（琉璃）就只剩字和色条。
        context.fillGradient(left, top, right, bottom, color(ThemeTokens.HEADER), color(ThemeTokens.HEADER_BOTTOM));
        if (hovered) {
            context.fill(left, top, right, bottom, color(ThemeTokens.CONTROL_HOVER));
        }
        // 「优先存入」：左侧色条换成强调色，标题下再压一道强调色的线；不靠底色深浅区分。
        context.fill(left, top, left + STRIP_WIDTH_PIXELS, bottom,
                color(preferred ? ThemeTokens.ACCENT : ThemeTokens.BORDER));
        if (preferred) {
            context.fill(left + STRIP_WIDTH_PIXELS, bottom - 1, right, bottom, color(ThemeTokens.ACCENT));
        }
        String weight = weightText(id);
        int textLeft = left + TITLE_TEXT_X;
        int room = right - textLeft;
        // 先保重量：名字和重量并排放不下时截短名字；连重量自己都放不下才不写重量。
        if (!weight.isEmpty() && font.width(weight) + TITLE_GAP_PIXELS + font.width("…") <= room) {
            context.text(font, weight, right - font.width(weight) - 1, top + TITLE_TEXT_Y,
                    color(ThemeTokens.MUTED_TEXT), false /* shadow */);
            room -= font.width(weight) + TITLE_GAP_PIXELS;
        }
        context.text(font, fitted(font, title(block), room), textLeft, top + TITLE_TEXT_Y, color(ThemeTokens.TEXT),
                false /* shadow */);
    }

    private static String weightText(String container) {
        var grams = ContainerDetails.containerGrams(container);
        return grams.isPresent() ? SimpleText.kilograms(grams.getAsLong()) : "";
    }

    private String title(Block block) {
        String name = block.container().getTitle();
        if (block.depth() > 0) {
            return SimpleText.childTitle(name);
        }
        if (block.container().getGrounded()) {
            Integer distance = groundDistance(block.container().getId());
            if (distance != null) {
                return SimpleText.groundTitle(name, distance);
            }
        }
        return name;
    }

    private static String fitted(Font font, String text, int room) {
        if (font.width(text) <= room) {
            return text;
        }
        String mark = "…";
        return font.plainSubstrByWidth(text, Math.max(0, room - font.width(mark))) + mark;
    }

    private Integer groundDistance(String container) {
        // 地面背包的位置不在快照里，从客户端已加载的方块实体里找；半秒找一次，不每帧扫方块。
        long now = System.currentTimeMillis();
        if (now - groundRead >= GROUND_REFRESH_MILLIS) {
            groundRead = now;
            groundDistances.clear();
            var player = Minecraft.getInstance().player;
            if (player != null) {
                BlockPos center = player.blockPosition();
                for (BlockPos position : BlockPos.betweenClosed(
                        center.offset(-GROUND_REACH_BLOCKS, -GROUND_REACH_BLOCKS, -GROUND_REACH_BLOCKS),
                        center.offset(GROUND_REACH_BLOCKS, GROUND_REACH_BLOCKS, GROUND_REACH_BLOCKS))) {
                    if (player.level().getBlockEntity(position) instanceof GroundBagBlockEntity bag) {
                        double distance = Math.sqrt(position.distToCenterSqr(player.position()));
                        groundDistances.put(bag.container(), (int) Math.round(distance));
                    }
                }
            }
        }
        return groundDistances.get(container);
    }

    private void drawScrollbar(GuiGraphicsExtractor context, Rect view) {
        int content = SimpleLayout.height(tiles);
        int shown = contentHeight();
        if (content <= shown || shown <= 0) {
            return;
        }
        int x = frame.right() - SIDE_PIXELS + 2;
        int top = view.y() + CONTENT_PAD_PIXELS;
        int thumb = Math.max(SCROLLBAR_MIN_PIXELS, shown * shown / content);
        int travel = shown - thumb;
        int offset = travel * scroll / (content - shown);
        context.fill(x, top, x + SCROLLBAR_WIDTH_PIXELS, top + shown, color(ThemeTokens.PROGRESS_TRACK));
        context.fill(x, top + offset, x + SCROLLBAR_WIDTH_PIXELS, top + offset + thumb,
                color(ThemeTokens.MUTED_TEXT));
    }

    private static void drawEmpty(GuiGraphicsExtractor context, Rect view) {
        // 身上一件容器都没有：只画一个小人，腰间一圈轮廓一亮一灭，示意容器挂在这里；不写说明文字。
        int figure = color(ThemeTokens.BORDER);
        int centerX = view.x() + view.width() / 2;
        int top = view.y() + Math.max(0, (view.height() - 44) / 2);
        context.fill(centerX - 4, top, centerX + 4, top + 8, figure);
        context.fill(centerX - 6, top + 10, centerX + 6, top + 26, figure);
        context.fill(centerX - 10, top + 10, centerX - 7, top + 24, figure);
        context.fill(centerX + 7, top + 10, centerX + 10, top + 24, figure);
        context.fill(centerX - 6, top + 27, centerX - 1, top + 44, figure);
        context.fill(centerX + 1, top + 27, centerX + 6, top + 44, figure);
        boolean lit = System.currentTimeMillis() / BLINK_MILLIS % 2 == 0;
        int outline = color(lit ? ThemeTokens.ACCENT : ThemeTokens.MUTED_TEXT);
        context.outline(centerX - 8, top + 20, 16, 8, outline);
        context.outline(centerX + 6, top + 22, 7, 9, outline);
    }

    private void drawHelp(GuiGraphicsExtractor context, Font font, Rect view) {
        int width = view.width() - SIDE_PIXELS * 2;
        int y = view.y() + HELP_LINE_GAP_PIXELS;
        context.enableScissor(view.x(), view.y(), view.right(), view.bottom());
        try {
            var text = Component.literal(SimpleText.help(volume.openKeyName()));
            for (FormattedCharSequence line : font.split(text, width)) {
                context.text(font, line, view.x() + SIDE_PIXELS, y, color(ThemeTokens.TEXT), false /* shadow */);
                y += font.lineHeight + HELP_LINE_GAP_PIXELS;
            }
        } finally {
            context.disableScissor();
        }
    }

    private void drawStatus(GuiGraphicsExtractor context, Font font) {
        // 原因显示三秒，最后半秒淡出；过后这一行空着。
        if (status.isEmpty()) {
            return;
        }
        int alpha = OPAQUE;
        int left = STATUS_TICKS - statusAge;
        if (left < STATUS_FADE_TICKS) {
            alpha = OPAQUE * left / STATUS_FADE_TICKS;
        }
        if (alpha < MIN_TEXT_ALPHA) {
            return;
        }
        Rect row = statusRow();
        int tint = color(ThemeTokens.INPUT_ERROR) & RGB_MASK | alpha << ALPHA_SHIFT;
        context.text(font, fitted(font, status, row.width()), row.x(), row.y(), tint, false /* shadow */);
    }

    private Rect statusRow() {
        return new Rect(frame.x() + SIDE_PIXELS, frame.bottom() - STATUS_PIXELS - BOTTOM_PAD_PIXELS + 1,
                frame.width() - SIDE_PIXELS * 2, STATUS_PIXELS);
    }

    private void drawTitleTooltip(GuiGraphicsExtractor context, Font font, String container, int mouseX,
                                  int mouseY) {
        Block block = block(container);
        if (block == null) {
            return;
        }
        // 标题可能被截短，提示里给全名；第二行说点一下会怎样。
        boolean preferred = volume.preferredContainer().equals(container);
        List<Component> lines = List.of(
                Component.literal(title(block)),
                Component.literal(preferred ? SimpleText.PREFERRED_ON_HINT : SimpleText.PREFERRED_OFF_HINT));
        context.setTooltipForNextFrame(font, lines, Optional.empty(), mouseX, mouseY);
    }

    // ---------- 给验收探针定位用（探针用真鼠标点，要知道东西画在哪） ----------

    /** 物品在内景里的投影中心，屏幕 GUI 坐标；没画出来（块没展开、滚出视口）或中心被别的物品挡住返回 null。 */
    double[] itemPoint(Place place, String item) {
        rebuild(place);
        Rect view = viewport();
        for (var entry : interiors.entrySet()) {
            float[] center = entry.getValue().itemCenter(item);
            if (center != null && view.contains(center[0], center[1])
                    && entry.getValue().itemAt(center[0], center[1]).equals(item)) {
                return new double[] {center[0], center[1]};
            }
        }
        return null;
    }

    /** 某一块标题的中心；这一块没排出来或滚出视口返回 null。 */
    double[] titlePoint(Place place, String container) {
        rebuild(place);
        Rect view = viewport();
        for (SimpleLayout.Tile tile : tiles) {
            if (tile.container().equals(container)) {
                double x = tileX(tile) + tile.width() / 2.0;
                double y = tileY(tile) + SimpleLayout.TITLE_PIXELS / 2.0;
                return view.contains(x, y) ? new double[] {x, y} : null;
            }
        }
        return null;
    }

    /** 「改用完整视图」按钮的中心。 */
    double[] fullViewPoint(Place place) {
        rebuild(place);
        return new double[] {fullViewX() + ViewGlyphs.SIZE / 2.0, buttonY() + ViewGlyphs.SIZE / 2.0};
    }

    /** 现在排出来的各块，读的顺序（先左后右、先上后下）。 */
    List<SimpleLayout.Tile> tiles(Place place) {
        rebuild(place);
        return tiles;
    }

    /** 状态行上现在写着的原因；没有或已经淡出为空串。 */
    String status() {
        return rejecting() ? status : "";
    }

    private static int color(String token) {
        return InventoryUiClient.runtime().color(token);
    }
}
