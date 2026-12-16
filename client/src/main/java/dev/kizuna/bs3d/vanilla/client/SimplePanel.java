package dev.kizuna.bs3d.vanilla.client;

import dev.kizuna.backpack3d.client.ContainerDetails;
import dev.kizuna.backpack3d.client.InteriorRenderer;
import dev.kizuna.backpack3d.client.InteriorRenderer.Rect;
import dev.kizuna.backpack3d.client.ViewGlyphs;
import dev.kizuna.backpack3d.client.VolumeModule;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Accessory;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.AccessorySlot;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Item;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.QuickSlotRef;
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
    /** 块标题里「展开内层容器」的小三角：占标题文字前面这么宽，三角本身这么大。 */
    private static final int EXPAND_PIXELS = 8;
    private static final int EXPAND_GLYPH_PIXELS = 5;
    /** 悬停清单：一行多高、四周留多少、最多显示几行、离鼠标多远。 */
    private static final int LIST_ROW_PIXELS = 10;
    private static final int LIST_PAD_PIXELS = 3;
    private static final int LIST_ROWS = 10;
    private static final int LIST_OFFSET_PIXELS = 10;
    /** 数量条：整块的宽高，和里面滑块、数字框、两个按钮的位置（相对数量条左上角）。 */
    private static final int TAKE_WIDTH_PIXELS = 132;
    private static final int TAKE_HEIGHT_PIXELS = 53;
    private static final int TAKE_NAME_PIXELS = 11;
    private static final int TAKE_PAD_PIXELS = 6;
    private static final int TAKE_ROW_PIXELS = 12;
    private static final int TAKE_SLIDER_PIXELS = 72;
    private static final int TAKE_TRACK_PIXELS = 3;
    private static final int TAKE_KNOB_WIDTH_PIXELS = 3;
    private static final int TAKE_BOX_X = 84;
    private static final int TAKE_BOX_PIXELS = 24;
    private static final int TAKE_BUTTON_Y = 35;
    private static final int TAKE_BUTTON_PIXELS = 57;
    private static final int TAKE_EDGE_GAP_PIXELS = 2;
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
    /** 挂件一格多大（物品 16 像素加一圈边），挂件和上面的容器块、挂件和挂件之间空多少。 */
    private static final int QUICK_SLOT_PIXELS = 18;
    private static final int QUICK_ITEM_INSET = 1;
    private static final int QUICK_GAP_PIXELS = 3;
    private static final int OPAQUE_RGB = 0xFF000000;

    private final VolumeModule volume;
    private final Set<String> expanded = new HashSet<>();
    private final Map<String, InteriorRenderer> interiors = new HashMap<>();
    private final Map<String, Integer> groundDistances = new HashMap<>();
    private long groundRead;
    private List<Block> blocks = List.of();
    private List<SimpleLayout.Tile> tiles = List.of();
    /** 容器块下面一件挂件一行：标题加一排快捷格。 */
    private List<AccessoryRow> accessoryRows = List.of();
    /** 栏里内容的总高（容器块加挂件行），滚动按它算。 */
    private int contentPixels;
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
    /** 滚轮高亮：哪一块里的哪一件物品；没有高亮时两个都是空串。 */
    private String pickedContainer = "";
    private String picked = "";
    /** 悬停清单上一次画到的下沿（GUI 像素）；还没画过是 0。 */
    private int listBottom;
    /** 开着的数量条；没开是 null。 */
    private Take take;

    /**
     * 页面给栏的地方。
     *
     * @param base 起始位置和最小尺寸
     * @param bounds 内容多了能长到的最大范围
     */
    record Place(Rect base, Rect bounds) {}

    /** 一块要画的容器：depth 是嵌套层数。 */
    private record Block(Container container, int depth) {}

    /**
     * 一件身上挂件的一行：top 相对内容顶，perLine 一行排几格，格多了折行。
     */
    private record AccessoryRow(Accessory accessory, int top, int height, int perLine) {}

    /**
     * 开着的数量条。
     *
     * @param item 要取的那一组的实例号
     * @param container 它所在的那一块
     * @param quantity 现在选的数量
     * @param whole 只能整组取（容器本身、地面背包里的物品）：确认时走整组取回
     */
    record Take(String item, String container, TakeQuantity quantity, boolean whole) {}

    /** 数量条上能点到的东西。 */
    enum TakePart {
        /** 数量条外面。 */
        OUTSIDE,
        /** 数量条里的空白处。 */
        INSIDE,
        SLIDER,
        CONFIRM,
        CANCEL
    }

    /** 栏上能点到的东西。 */
    enum Target {
        NONE,
        FULL_VIEW,
        INFO,
        /** 块标题前面的小三角：展开或收起这一块里的内层容器。 */
        EXPAND,
        TITLE,
        ITEM,
        /** 挂件的一格：container 是挂件实例号，item 是格序号。 */
        QUICK,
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

        /** 点在某一块容器上（标题、内景或内景里的物品）；挂件的格不算。 */
        boolean onBlock() {
            return !container.isEmpty() && target != Target.QUICK;
        }

        /** 点在挂件的哪一格；不是挂件格返回 null。 */
        QuickSlotRef quickRef() {
            if (target != Target.QUICK) {
                return null;
            }
            return QuickSlotRef.newBuilder().setAccessory(container).setSlot(Integer.parseInt(item)).build();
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
        syncPick(shown);
        tiles = SimpleLayout.arrange(place.base().width() - SIDE_PIXELS * 2, entries);
        accessoryRows = accessoryRows(place.base().width() - SIDE_PIXELS * 2, SimpleLayout.height(tiles),
                state.getAccessoriesList());
        int content = accessoryRows.isEmpty() ? SimpleLayout.height(tiles)
                : accessoryRows.getLast().top() + accessoryRows.getLast().height();
        contentPixels = content;
        int chrome = VIEWPORT_TOP + headerExtra + CONTENT_PAD_PIXELS * 2 + STATUS_PIXELS + BOTTOM_PAD_PIXELS;
        frame = SimpleLayout.frame(place.base(), place.bounds(), chrome + content);
        scroll = SimpleLayout.clampScroll(scroll, content, contentHeight());
    }

    /** 挂件排在容器块下面，按挂件栏的顺序一件一行；格子从左往右排，一行排不下就折行。 */
    private static List<AccessoryRow> accessoryRows(int width, int below, List<Accessory> accessories) {
        var rows = new ArrayList<AccessoryRow>();
        int perLine = Math.max(1, width / QUICK_SLOT_PIXELS);
        int top = below == 0 ? 0 : below + QUICK_GAP_PIXELS;
        for (Accessory accessory : accessories) {
            int lines = Math.max(1, (accessory.getSlotsCount() + perLine - 1) / perLine);
            int height = SimpleLayout.TITLE_PIXELS + lines * QUICK_SLOT_PIXELS;
            rows.add(new AccessoryRow(accessory, top, height, perLine));
            top += height + QUICK_GAP_PIXELS;
        }
        return List.copyOf(rows);
    }

    private int rowY(AccessoryRow row) {
        return viewport().y() + CONTENT_PAD_PIXELS + row.top() - scroll;
    }

    /** 挂件某一格里的东西；格不存在或空着返回空栈。 */
    ItemStack quickStack(QuickSlotRef ref) {
        for (Accessory accessory : volume.state().getAccessoriesList()) {
            if (accessory.getId().equals(ref.getAccessory()) && ref.getSlot() < accessory.getSlotsCount()) {
                return decode(accessory.getSlots(ref.getSlot()));
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack decode(AccessorySlot slot) {
        var player = Minecraft.getInstance().player;
        if (slot.getStackNbt().isEmpty() || player == null) {
            return ItemStack.EMPTY;
        }
        return StackCodec.decode(slot.getStackNbt(), player.registryAccess());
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

    /** 高亮和数量条跟着快照走：那一块不在了、那件物品不在了或数量变了，就收掉，不留在旧数据上。 */
    private void syncPick(Set<String> shown) {
        if (!picked.isEmpty() && (!shown.contains(pickedContainer) || !inContainer(picked, pickedContainer))) {
            clearPick();
        }
        if (take != null && (!shown.contains(take.container()) || !inContainer(take.item(), take.container())
                || volume.stack(take.item()).getCount() != take.quantity().max())) {
            take = null;
        }
    }

    private boolean inContainer(String item, String container) {
        for (Item value : volume.state().getItemsList()) {
            if (value.getId().equals(item)) {
                return value.getContainer().equals(container);
            }
        }
        return false;
    }

    /** 这一块里直接装着的内层容器。 */
    private List<String> childContainers(String container) {
        var result = new ArrayList<String>();
        for (Item item : SimplePick.ordered(volume.state().getItemsList(), container)) {
            if (isContainer(item.getId())) {
                result.add(item.getId());
            }
        }
        return result;
    }

    /** 这件容器是不是在地面背包里（它自己或它的某一级上级是地面上的根容器）。 */
    private boolean grounded(String container) {
        var byId = new HashMap<String, Container>();
        for (Container value : volume.state().getContainersList()) {
            byId.put(value.getId(), value);
        }
        Container current = byId.get(container);
        while (current != null) {
            if (current.getGrounded()) {
                return true;
            }
            current = byId.get(current.getParent());
        }
        return false;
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
        return SimpleText.totalLabel() + SimpleText.kilograms(load.totalGrams());
    }

    private static String effectiveText(ContainerDetails.Load load) {
        return SimpleText.effectiveLabel() + SimpleText.kilograms(load.effectiveGrams());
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
                boolean onGlyph = x >= left + STRIP_WIDTH_PIXELS && x < left + TITLE_TEXT_X + EXPAND_PIXELS
                        && !childContainers(tile.container()).isEmpty();
                return new Hit(onGlyph ? Target.EXPAND : Target.TITLE, tile.container(), "");
            }
            // 物品的命中用上一帧画内景时算出的投影，和眼睛看到的是同一份。
            var interior = interiors.get(tile.container());
            String item = interior == null ? "" : interior.itemAt(x, y);
            return new Hit(item.isEmpty() ? Target.VIEW : Target.ITEM, tile.container(), item);
        }
        int left = frame.x() + SIDE_PIXELS;
        for (AccessoryRow row : accessoryRows) {
            int top = rowY(row) + SimpleLayout.TITLE_PIXELS;
            if (y < top || y >= rowY(row) + row.height() || x < left) {
                continue;
            }
            int column = (int) ((x - left) / QUICK_SLOT_PIXELS);
            int index = (int) ((y - top) / QUICK_SLOT_PIXELS) * row.perLine() + column;
            if (column < row.perLine() && index < row.accessory().getSlotsCount()) {
                return new Hit(Target.QUICK, row.accessory().getId(), Integer.toString(index));
            }
        }
        return new Hit(Target.BACKGROUND, "", "");
    }

    /** 这一点上的物品；不在物品上返回空栈。给页面出原版物品提示用。 */
    ItemStack stackAt(Place place, double x, double y) {
        var hit = hit(place, x, y);
        if (take != null || !picked.isEmpty()) {
            // 滚轮高亮或数量条开着时，这一块由清单和数量条说明，不再叠一个原版提示。
            return ItemStack.EMPTY;
        }
        if (hit.target() == Target.QUICK) {
            return quickStack(hit.quickRef());
        }
        return hit.target() == Target.ITEM ? volume.stack(hit.item()) : ItemStack.EMPTY;
    }

    // ---------- 输入 ----------

    /**
     * 栏上的滚轮：数量条开着时加减数量；指着某一块的内景时在这块的物品之间换高亮（往下滚是下一件，到头绕回去）；
     * 指着别处（顶行、块标题、块之间、状态行）时上下滚栏的内容。
     */
    boolean scroll(Place place, double x, double y, double amount) {
        rebuild(place);
        if (take != null) {
            take.quantity().nudge(amount > 0 ? 1 : -1);
            return true;
        }
        if (!frame.contains(x, y)) {
            return false;
        }
        var hit = hit(place, x, y);
        if (hit.target() == Target.ITEM || hit.target() == Target.VIEW) {
            var ids = SimplePick.ordered(volume.state().getItemsList(), hit.container()).stream()
                    .map(Item::getId).toList();
            String current = pickedContainer.equals(hit.container()) ? picked : "";
            picked = SimplePick.step(ids, current, amount < 0 /* forward */);
            pickedContainer = picked.isEmpty() ? "" : hit.container();
            return true;
        }
        scroll = SimpleLayout.clampScroll(scroll - (int) Math.round(amount * SimpleLayout.SCROLL_STEP_PIXELS),
                contentPixels, contentHeight());
        return true;
    }

    void toggleHelp() {
        help = !help;
    }

    /** 现在滚轮高亮的那件物品在不在这一块里。 */
    boolean pickedIn(String container) {
        return !picked.isEmpty() && pickedContainer.equals(container);
    }

    /** 滚轮高亮的那件物品的实例号；没有高亮为空串。 */
    String picked() {
        return picked;
    }

    void clearPick() {
        picked = "";
        pickedContainer = "";
    }

    /**
     * 对高亮的那件物品开数量条，默认选整组。容器本身和地面背包里的物品只能整组取，数量固定。
     * 没有高亮时什么都不做。
     */
    void openTake() {
        if (picked.isEmpty()) {
            return;
        }
        int count = volume.stack(picked).getCount();
        if (count < 1) {
            return;
        }
        boolean whole = isContainer(picked) || grounded(pickedContainer);
        take = new Take(picked, pickedContainer, whole ? TakeQuantity.whole(count) : new TakeQuantity(count), whole);
        help = false;
    }

    /** 开着的数量条；没开返回 null。 */
    Take take() {
        return take;
    }

    void closeTake() {
        take = null;
    }

    /** 数量条现在画在哪：贴着它那一块的内景上沿，左右居中，不出栏、不出屏幕。那一块没排出来或滚出视口时返回 null。 */
    private Rect takeBounds() {
        if (take == null) {
            return null;
        }
        Rect view = viewport();
        for (SimpleLayout.Tile tile : tiles) {
            if (!tile.container().equals(take.container())) {
                continue;
            }
            int wellTop = tileY(tile) + SimpleLayout.TITLE_PIXELS;
            if (wellTop >= view.bottom() || tileY(tile) + tile.height() <= view.y()) {
                return null;
            }
            var window = Minecraft.getInstance().getWindow();
            int x = tileX(tile) + (tile.width() - TAKE_WIDTH_PIXELS) / 2;
            if (frame.width() >= TAKE_WIDTH_PIXELS + 2 * TAKE_EDGE_GAP_PIXELS) {
                // 两列时一块比数量条窄：数量条留在栏里，不压到左边的原版窗口上。
                x = Math.max(frame.x() + TAKE_EDGE_GAP_PIXELS,
                        Math.min(x, frame.right() - TAKE_EDGE_GAP_PIXELS - TAKE_WIDTH_PIXELS));
            }
            x = Math.max(TAKE_EDGE_GAP_PIXELS,
                    Math.min(x, window.getGuiScaledWidth() - TAKE_EDGE_GAP_PIXELS - TAKE_WIDTH_PIXELS));
            int y = Math.max(TAKE_EDGE_GAP_PIXELS, Math.min(wellTop + TAKE_EDGE_GAP_PIXELS,
                    window.getGuiScaledHeight() - TAKE_EDGE_GAP_PIXELS - TAKE_HEIGHT_PIXELS));
            return new Rect(x, y, TAKE_WIDTH_PIXELS, TAKE_HEIGHT_PIXELS);
        }
        return null;
    }

    private static Rect takeSlider(Rect bounds) {
        return new Rect(bounds.x() + TAKE_PAD_PIXELS, bounds.y() + TAKE_PAD_PIXELS + TAKE_NAME_PIXELS,
                TAKE_SLIDER_PIXELS, TAKE_ROW_PIXELS);
    }

    private static Rect takeBox(Rect bounds) {
        return new Rect(bounds.x() + TAKE_BOX_X, bounds.y() + TAKE_PAD_PIXELS + TAKE_NAME_PIXELS, TAKE_BOX_PIXELS,
                TAKE_ROW_PIXELS);
    }

    private static Rect takeConfirm(Rect bounds) {
        return new Rect(bounds.x() + TAKE_PAD_PIXELS, bounds.y() + TAKE_BUTTON_Y, TAKE_BUTTON_PIXELS,
                TAKE_ROW_PIXELS);
    }

    private static Rect takeCancel(Rect bounds) {
        return new Rect(bounds.right() - TAKE_PAD_PIXELS - TAKE_BUTTON_PIXELS, bounds.y() + TAKE_BUTTON_Y,
                TAKE_BUTTON_PIXELS, TAKE_ROW_PIXELS);
    }

    /** 这一点在数量条的哪一部分；数量条没开或没画出来时是 OUTSIDE。 */
    TakePart takePart(Place place, double x, double y) {
        rebuild(place);
        Rect bounds = takeBounds();
        if (bounds == null || !bounds.contains(x, y)) {
            return TakePart.OUTSIDE;
        }
        if (takeConfirm(bounds).contains(x, y)) {
            return TakePart.CONFIRM;
        }
        if (takeCancel(bounds).contains(x, y)) {
            return TakePart.CANCEL;
        }
        if (takeSlider(bounds).contains(x, y)) {
            return TakePart.SLIDER;
        }
        return TakePart.INSIDE;
    }

    /** 滑块被按在或拖到横坐标 x：按它在滑槽上的位置改数量。 */
    void slideTake(Place place, double x) {
        rebuild(place);
        Rect bounds = takeBounds();
        if (bounds == null) {
            return;
        }
        Rect slider = takeSlider(bounds);
        // 滑块中心能走的范围比滑槽两头各短半个滑块，鼠标对着的就是滑块中心。
        double travel = slider.width() - TAKE_KNOB_WIDTH_PIXELS;
        take.quantity().slide((x - slider.x() - TAKE_KNOB_WIDTH_PIXELS / 2.0) / travel);
    }

    /** 展开或收起这一块里的全部内层容器：有一件展开着就全收起，否则全展开。 */
    void toggleChildren(String container) {
        var children = childContainers(container);
        if (children.stream().anyMatch(expanded::contains)) {
            children.forEach(expanded::remove);
        } else {
            expanded.addAll(children);
        }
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
                    scroll = SimpleLayout.clampScroll(tile.top(), contentPixels, height);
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
        if (take == null && !picked.isEmpty() && !hovered.container().equals(pickedContainer)) {
            // 高亮只在鼠标停在那一块上时有效，挪开就没了。
            clearPick();
        }
        if (help) {
            drawHelp(context, font, view);
        } else if (blocks.isEmpty() && accessoryRows.isEmpty()) {
            drawEmpty(context, view);
        } else {
            context.enableScissor(view.x(), view.y(), view.right(), view.bottom());
            try {
                for (int index = 0; index < tiles.size(); index++) {
                    drawTile(context, font, view, tiles.get(index), blocks.get(index), hovered);
                }
                for (AccessoryRow row : accessoryRows) {
                    drawAccessory(context, font, view, row, hovered);
                }
            } finally {
                context.disableScissor();
            }
            drawScrollbar(context, view);
        }
        drawStatus(context, font);
        if (take != null) {
            drawTake(context, font, mouseX, mouseY);
        } else if (tooltips && hovered.target() == Target.TITLE) {
            drawTitleTooltip(context, font, hovered.container(), mouseX, mouseY);
        } else if (tooltips && hovered.target() == Target.EXPAND) {
            context.setTooltipForNextFrame(font, Component.literal(SimpleText.expandHint()), mouseX, mouseY);
        } else if (tooltips && !help && (hovered.target() == Target.VIEW || pickedIn(hovered.container()))) {
            drawList(context, font, hovered.container(), mouseX, mouseY);
        }
    }

    /**
     * 悬停清单：鼠标停在一块的内景上（没指着具体物品），或者滚轮已经高亮了一件时，在鼠标旁边列出这一块里
     * 直接装着的东西，一行一件，高亮的那一行亮着。内景里的物品画得小，认不清的时候看这里。
     */
    private void drawList(GuiGraphicsExtractor context, Font font, String container, int mouseX, int mouseY) {
        var items = SimplePick.ordered(volume.state().getItemsList(), container);
        if (items.isEmpty()) {
            return;
        }
        int lit = -1;
        var lines = new ArrayList<String>();
        for (int index = 0; index < items.size(); index++) {
            String id = items.get(index).getId();
            if (id.equals(picked)) {
                lit = index;
            }
            ItemStack stack = volume.stack(id);
            lines.add(SimpleText.listRow(stack.getHoverName().getString(), stack.getCount()));
        }
        // 东西多了只显示一段，高亮的那一行保持在里面。
        int first = Math.max(0, Math.min(Math.max(lit, 0) - LIST_ROWS / 2, lines.size() - LIST_ROWS));
        int last = Math.min(lines.size(), first + LIST_ROWS);
        int width = 0;
        for (int index = first; index < last; index++) {
            width = Math.max(width, font.width(lines.get(index)));
        }
        width += LIST_PAD_PIXELS * 2;
        int height = (last - first) * LIST_ROW_PIXELS + LIST_PAD_PIXELS * 2;
        var window = Minecraft.getInstance().getWindow();
        int x = mouseX + LIST_OFFSET_PIXELS;
        if (x + width > window.getGuiScaledWidth()) {
            x = mouseX - LIST_OFFSET_PIXELS - width;
        }
        // 清单的下沿停在状态行上面：被拒绝的原因写在状态行里，不能让清单盖住。
        int y = Math.max(0, Math.min(mouseY + LIST_OFFSET_PIXELS, listFloor() - height));
        listBottom = y + height;
        context.fill(x, y, x + width, y + height, color(ThemeTokens.MENU));
        context.outline(x, y, width, height, color(ThemeTokens.MENU_BORDER));
        for (int index = first; index < last; index++) {
            int rowY = y + LIST_PAD_PIXELS + (index - first) * LIST_ROW_PIXELS;
            if (index == lit) {
                context.fill(x + 1, rowY - 1, x + width - 1, rowY + LIST_ROW_PIXELS - 1,
                        color(ThemeTokens.CONTROL_HOVER));
            }
            context.text(font, lines.get(index), x + LIST_PAD_PIXELS, rowY,
                    color(index == lit ? ThemeTokens.TEXT : ThemeTokens.MUTED_TEXT), false /* shadow */);
        }
    }

    /** 清单最低能画到哪：状态行的上沿，再不够就是屏幕下沿。 */
    private int listFloor() {
        var window = Minecraft.getInstance().getWindow();
        return Math.min(statusRow().y(), window.getGuiScaledHeight());
    }

    /** 数量条：最上面一行写取的是哪件，下面是滑块、数字框（后面写这组一共多少）、「取出」「取消」。画法是框架展开菜单的那一套令牌。 */
    private void drawTake(GuiGraphicsExtractor context, Font font, int mouseX, int mouseY) {
        Rect bounds = takeBounds();
        if (bounds == null) {
            return;
        }
        var quantity = take.quantity();
        context.fill(bounds.x(), bounds.y(), bounds.right(), bounds.bottom(), color(ThemeTokens.MENU));
        context.outline(bounds.x(), bounds.y(), bounds.width(), bounds.height(), color(ThemeTokens.MENU_BORDER));
        context.text(font, fitted(font, takeName(), bounds.width() - TAKE_PAD_PIXELS * 2),
                bounds.x() + TAKE_PAD_PIXELS, bounds.y() + TAKE_PAD_PIXELS - 1, color(ThemeTokens.TEXT),
                false /* shadow */);
        Rect slider = takeSlider(bounds);
        int trackY = slider.y() + (slider.height() - TAKE_TRACK_PIXELS) / 2;
        int knobX = slider.x() + (int) Math.round(quantity.fraction() * (slider.width() - TAKE_KNOB_WIDTH_PIXELS));
        context.fill(slider.x(), trackY, slider.right(), trackY + TAKE_TRACK_PIXELS, color(ThemeTokens.PROGRESS_TRACK));
        context.fill(slider.x(), trackY, knobX, trackY + TAKE_TRACK_PIXELS, color(ThemeTokens.PROGRESS_FILL));
        context.fill(knobX, slider.y() + 1, knobX + TAKE_KNOB_WIDTH_PIXELS, slider.bottom() - 1,
                color(quantity.fixed() ? ThemeTokens.MUTED_TEXT : ThemeTokens.TEXT));
        Rect box = takeBox(bounds);
        context.fill(box.x(), box.y(), box.right(), box.bottom(), color(ThemeTokens.CONTROL));
        context.outline(box.x(), box.y(), box.width(), box.height(),
                color(quantity.fixed() ? ThemeTokens.INVENTORY_BORDER : ThemeTokens.INVENTORY_HOVER_BORDER));
        String number = quantity.text();
        context.text(font, number, box.right() - 3 - font.width(number), box.y() + 2,
                color(quantity.fixed() ? ThemeTokens.MUTED_TEXT : ThemeTokens.TEXT), false /* shadow */);
        context.text(font, "/" + quantity.max(), box.right() + 2, box.y() + 2, color(ThemeTokens.MUTED_TEXT),
                false /* shadow */);
        drawTakeButton(context, font, takeConfirm(bounds), SimpleText.take(), quantity.valid(), mouseX, mouseY);
        drawTakeButton(context, font, takeCancel(bounds), SimpleText.cancel(), true /* enabled */, mouseX, mouseY);
    }

    /** 数量条正在取的那件物品的名字；数量条没开时是空串。 */
    String takeName() {
        return take == null ? "" : volume.stack(take.item()).getHoverName().getString();
    }

    private static void drawTakeButton(GuiGraphicsExtractor context, Font font, Rect button, String label,
                                       boolean enabled, int mouseX, int mouseY) {
        boolean over = enabled && button.contains(mouseX, mouseY);
        context.fill(button.x(), button.y(), button.right(), button.bottom(),
                color(over ? ThemeTokens.CONTROL_HOVER : ThemeTokens.CONTROL));
        context.outline(button.x(), button.y(), button.width(), button.height(),
                color(over ? ThemeTokens.INVENTORY_HOVER_BORDER : ThemeTokens.INVENTORY_BORDER));
        context.text(font, label, button.x() + (button.width() - font.width(label)) / 2, button.y() + 2,
                color(enabled ? ThemeTokens.TEXT : ThemeTokens.MUTED_TEXT), false /* shadow */);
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
        context.text(font, SimpleText.effectiveLabel(), x, y, color(ThemeTokens.TEXT), false /* shadow */);
        x += font.width(SimpleText.effectiveLabel());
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
            context.setTooltipForNextFrame(font, Component.literal(SimpleText.helpHint()), mouseX, mouseY);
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
        // 亮哪一件：滚轮高亮的优先；没有高亮时是鼠标指着的那件。
        String lit = pickedIn(id) ? picked
                : hovered.target() == Target.ITEM && hovered.container().equals(id) ? hovered.item() : "";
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

    /** 挂件的一行：标题条（左侧色条是挂件自己的颜色），下面一排快捷格，格里画物品和数量。 */
    private void drawAccessory(GuiGraphicsExtractor context, Font font, Rect view, AccessoryRow row, Hit hovered) {
        int left = frame.x() + SIDE_PIXELS;
        int top = rowY(row);
        if (top >= view.bottom() || top + row.height() <= view.y()) {
            return;
        }
        int right = left + frame.width() - SIDE_PIXELS * 2;
        int bottom = top + SimpleLayout.TITLE_PIXELS;
        var accessory = row.accessory();
        context.fillGradient(left, top, right, bottom, color(ThemeTokens.HEADER), color(ThemeTokens.HEADER_BOTTOM));
        context.fill(left, top, left + STRIP_WIDTH_PIXELS, bottom, OPAQUE_RGB | accessory.getColor());
        int textLeft = left + TITLE_TEXT_X;
        context.text(font, fitted(font, accessory.getTitle(), right - textLeft), textLeft, top + TITLE_TEXT_Y,
                color(ThemeTokens.TEXT), false /* shadow */);
        for (int index = 0; index < accessory.getSlotsCount(); index++) {
            int x = left + index % row.perLine() * QUICK_SLOT_PIXELS;
            int y = bottom + index / row.perLine() * QUICK_SLOT_PIXELS;
            boolean over = hovered.target() == Target.QUICK && hovered.container().equals(accessory.getId())
                    && hovered.item().equals(Integer.toString(index));
            context.fill(x, y, x + QUICK_SLOT_PIXELS, y + QUICK_SLOT_PIXELS, color(ThemeTokens.PREVIEW_BACKGROUND));
            context.outline(x, y, QUICK_SLOT_PIXELS, QUICK_SLOT_PIXELS,
                    color(over ? ThemeTokens.INVENTORY_HOVER_BORDER : ThemeTokens.INVENTORY_BORDER));
            ItemStack stack = decode(accessory.getSlots(index));
            if (!stack.isEmpty()) {
                context.item(stack, x + QUICK_ITEM_INSET, y + QUICK_ITEM_INSET);
                context.itemDecorations(font, stack, x + QUICK_ITEM_INSET, y + QUICK_ITEM_INSET);
            }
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
        var children = childContainers(id);
        if (!children.isEmpty()) {
            // 这一块里有内层容器：标题前面一个小三角，朝右是都收着，朝下是有展开的。
            drawExpandGlyph(context, textLeft, top + (SimpleLayout.TITLE_PIXELS - EXPAND_GLYPH_PIXELS) / 2,
                    children.stream().anyMatch(expanded::contains));
            textLeft += EXPAND_PIXELS;
        }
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

    /** 用像素画的小三角，不依赖字体里有没有这个符号。open 为 true 朝下，否则朝右。 */
    private static void drawExpandGlyph(GuiGraphicsExtractor context, int x, int y, boolean open) {
        int tint = color(ThemeTokens.TEXT);
        int half = EXPAND_GLYPH_PIXELS / 2;
        for (int step = 0; step <= half; step++) {
            if (open) {
                // 朝下：第 step 行从两边各缩进 step。
                context.fill(x + step, y + 1 + step, x + EXPAND_GLYPH_PIXELS - step, y + 2 + step, tint);
            } else {
                // 朝右：第 step 列从上下各缩进 step。
                context.fill(x + 1 + step, y + step, x + 2 + step, y + EXPAND_GLYPH_PIXELS - step, tint);
            }
        }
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
        int content = contentPixels;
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

    /** 悬停清单上一次画到的下沿和状态行的上沿，验收用来核对清单没盖住状态行。 */
    int listBottom() {
        return listBottom;
    }

    int statusTop() {
        return statusRow().y();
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
                Component.literal(preferred ? SimpleText.preferredOnHint() : SimpleText.preferredOffHint()));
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

    /**
     * 物品在它那一块内景里露出来、点得到的一个点：每隔一个像素看一遍这块内景，取露出来的那些点里最靠中间的。
     * 投影中心被别的物品挡住时 itemPoint 给不出来，这里还找得到；一点都没露出来返回 null。
     */
    double[] visiblePoint(Place place, String item) {
        rebuild(place);
        Rect view = viewport();
        for (SimpleLayout.Tile tile : tiles) {
            var interior = interiors.get(tile.container());
            if (interior == null || !inContainer(item, tile.container())) {
                continue;
            }
            var hits = new ArrayList<double[]>();
            for (int y = tileY(tile) + SimpleLayout.TITLE_PIXELS; y < tileY(tile) + tile.height(); y++) {
                for (int x = tileX(tile); x < tileX(tile) + tile.width(); x++) {
                    if (view.contains(x, y) && interior.itemAt(x, y).equals(item)) {
                        hits.add(new double[] {x, y});
                    }
                }
            }
            if (hits.isEmpty()) {
                return null;
            }
            double centreX = hits.stream().mapToDouble(hit -> hit[0]).average().orElseThrow();
            double centreY = hits.stream().mapToDouble(hit -> hit[1]).average().orElseThrow();
            return hits.stream()
                    .min(Comparator.comparingDouble(
                            hit -> Math.hypot(hit[0] - centreX, hit[1] - centreY)))
                    .orElseThrow();
        }
        return null;
    }

    /** 某一块内景的中心；没排出来或不在视口里返回 null。 */
    /** 栏里列出的挂件实例号，从上到下。 */
    List<String> accessories(Place place) {
        rebuild(place);
        return accessoryRows.stream().map(row -> row.accessory().getId()).toList();
    }

    /** 把这件挂件的一行滚到看得见的地方。 */
    void revealAccessory(Place place, String accessory) {
        rebuild(place);
        for (AccessoryRow row : accessoryRows) {
            if (row.accessory().getId().equals(accessory)) {
                int height = contentHeight();
                if (row.top() < scroll || row.top() + row.height() > scroll + height) {
                    scroll = SimpleLayout.clampScroll(row.top(), contentPixels, height);
                }
                return;
            }
        }
    }

    /** 挂件某一格的中心（GUI 坐标）；没排出来或滚出视口返回 null。 */
    double[] quickPoint(Place place, String accessory, int index) {
        rebuild(place);
        Rect view = viewport();
        for (AccessoryRow row : accessoryRows) {
            if (row.accessory().getId().equals(accessory) && index < row.accessory().getSlotsCount()) {
                double x = frame.x() + SIDE_PIXELS + index % row.perLine() * QUICK_SLOT_PIXELS
                        + QUICK_SLOT_PIXELS / 2.0;
                double y = rowY(row) + SimpleLayout.TITLE_PIXELS + index / row.perLine() * QUICK_SLOT_PIXELS
                        + QUICK_SLOT_PIXELS / 2.0;
                return view.contains(x, y) ? new double[] {x, y} : null;
            }
        }
        return null;
    }

    double[] wellPoint(Place place, String container) {
        rebuild(place);
        Rect view = viewport();
        for (SimpleLayout.Tile tile : tiles) {
            if (tile.container().equals(container)) {
                double x = tileX(tile) + tile.width() / 2.0;
                double y = tileY(tile) + (SimpleLayout.TITLE_PIXELS + tile.height()) / 2.0;
                return view.contains(x, y) ? new double[] {x, y} : null;
            }
        }
        return null;
    }

    /** 某一块标题里展开三角的中心；这一块里没有内层容器、没排出来或不在视口里返回 null。 */
    double[] expandPoint(Place place, String container) {
        rebuild(place);
        Rect view = viewport();
        for (SimpleLayout.Tile tile : tiles) {
            if (tile.container().equals(container) && !childContainers(container).isEmpty()) {
                double x = tileX(tile) + TITLE_TEXT_X + EXPAND_GLYPH_PIXELS / 2.0;
                double y = tileY(tile) + SimpleLayout.TITLE_PIXELS / 2.0;
                return view.contains(x, y) ? new double[] {x, y} : null;
            }
        }
        return null;
    }

    /** 滚轮在这一块里换高亮时走的顺序。 */
    List<String> pickOrder(String container) {
        return SimplePick.ordered(volume.state().getItemsList(), container).stream().map(Item::getId).toList();
    }

    /** 数量条滑槽上数量占 fraction（0 到 1）时滑块中心在哪；数量条没画出来返回 null。 */
    double[] takeSliderPoint(Place place, double fraction) {
        rebuild(place);
        Rect bounds = takeBounds();
        if (bounds == null) {
            return null;
        }
        Rect slider = takeSlider(bounds);
        double travel = slider.width() - TAKE_KNOB_WIDTH_PIXELS;
        return new double[] {
            slider.x() + TAKE_KNOB_WIDTH_PIXELS / 2.0 + fraction * travel, slider.y() + slider.height() / 2.0
        };
    }

    /** 数量条上「取出」（confirm 为 true）或「取消」按钮的中心；数量条没画出来返回 null。 */
    double[] takeButtonPoint(Place place, boolean confirm) {
        rebuild(place);
        Rect bounds = takeBounds();
        if (bounds == null) {
            return null;
        }
        Rect button = confirm ? takeConfirm(bounds) : takeCancel(bounds);
        return new double[] {button.x() + button.width() / 2.0, button.y() + button.height() / 2.0};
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
