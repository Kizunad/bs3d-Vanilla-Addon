package dev.kizuna.bs3d.vanilla.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.kizuna.backpack3d.client.BagAnimation;
import dev.kizuna.backpack3d.client.BagView;
import dev.kizuna.backpack3d.client.OpenKeyHold;
import dev.kizuna.backpack3d.client.ViewGlyphs;
import dev.kizuna.backpack3d.client.InteriorRenderer;
import dev.kizuna.backpack3d.client.LayerRangeSlider;
import dev.kizuna.backpack3d.client.ModelResources;
import dev.kizuna.backpack3d.client.ModelEquipment;
import dev.kizuna.backpack3d.client.VolumeModule;
import dev.kizuna.backpack3d.client.WornPreview;
import dev.kizuna.backpack3d.client.InteriorRenderer.Rect;
import dev.kizuna.backpack3d.item.ContainerSounds;
import dev.kizuna.backpack3d.protocol.OrthogonalRotation;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.Volumes;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.DragTransfer;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.MenuSlot;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.PlayerSlotStack;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.BagDestination;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.PlayerSlot;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.OpenSceneRequest;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.TakeCount;
import dev.kizuna.bs3d.vanilla.client.mixin.RecipeBookScreenAccess;
import dev.kizuna.inventoryui.client.BackpackWindows;
import dev.kizuna.inventoryui.client.InventoryUiClient;
import dev.kizuna.inventoryui.client.status.StatusLayout.Area;
import dev.kizuna.inventoryui.theme.ThemeTokens;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** 原版操作区两侧的玩家与背包场景；不重绘工作站槽位，也不接管配方按钮。 */
public final class StationPanel implements WornPreview.EquipmentActions {
    private static final int GAP_PIXELS = 4;
    private static final int BUTTON_PIXELS = 16;
    /** 配方书取料提示：显示多久、最后多久淡出、字到边的空。 */
    private static final int NOTICE_TICKS = 60;
    private static final int NOTICE_FADE_TICKS = 10;
    private static final int NOTICE_PAD_PIXELS = 4;
    private static final int ALPHA_SHIFT = 24;
    private static final int RGB_MASK = 0x00FFFFFF;
    /** 原版格子里物品图标的边长。 */
    private static final int SLOT_ICON_PIXELS = 16;
    private static final int DRAG_THRESHOLD_SQUARED_PIXELS = 9;
    private static final int TOOLTIP_OFFSET_PIXELS = 8;
    private static final float PLAYER_BASELINE_RATIO = 0.84f;
    private static final float PLAYER_HEIGHT_RATIO = 0.36f;
    private static final float PLAYER_WIDTH_RATIO = 0.45f;
    private static final float NANOS_PER_SECOND = 1_000_000_000f;
    private static final int INFO_RADIUS_PIXELS = 7;
    /** 手动内景时「返回简化视图」按钮和右上角说明按钮之间的空。 */
    private static final int VIEW_SWITCH_GAP_PIXELS = 6;
    /** 原版格子连边框的边长。 */
    private static final int SLOT_FRAME_PIXELS = 18;
    /** Inventory UI 图标列里「外观」那一格的身份，见 BackpackWindows.entryBounds。 */
    private static final String RAIL_APPEARANCE = "kiui:appearance";
    private final AbstractContainerScreen<?> screen;
    private final StationHost host;
    private final VanillaClient addon;
    private final VolumeModule volume;
    private final WornPreview player;
    private final SimplePanel simple;
    private final WornLids lids;
    /** 打开背包键在这一页里的一次按下：按一下松开关页，按着点过东西的那次不关。只用在玩家背包页。 */
    private final OpenKeyHold openKeyHold = new OpenKeyHold();
    private final Map<String, BagAnimation> animations = new HashMap<>();
    private final Map<String, InteriorRenderer> interiors = new HashMap<>();
    private final Map<String, LayerRangeSlider> ranges = new HashMap<>();
    private String active = "";
    private boolean minimized;
    private boolean help;
    private boolean rotatingPlayer;
    private boolean rotatingInterior;
    private boolean sliding;
    /** 正拖着数量条上的滑块。 */
    private boolean slidingTake;
    private boolean moved;
    private boolean equipmentClick;
    private double pressX;
    private double pressY;
    private int mouseX;
    private int mouseY;
    private int orientation;
    private DragTransfer selection;
    /** 正按着的这次手势：按下时的情况和归谁；没按着时为 null。 */
    private StationGesture.Press gesture;
    private StationGesture.Owner owner;
    /** 归原版的按下落在哪个原版槽位上；松开时场景接走拖进 3D 要用它当来源（创造页）。 */
    private Slot pressedSlot;
    private long lastFrame;
    private String sceneMenu = "";
    /** 已经出过反馈的最后一次拒绝；新页面从当前序号起算，不重播上一页的拒绝。 */
    private long seenRejection;
    /** 最近一次被拒绝的操作来自哪个菜单槽，描红边用；不是原版格子时为 -1。 */
    private int rejectedSlot = -1;
    /** 已经提示过的最后一次「配方书从随身容器取料」；新页面从当前序号起算，不重播上一页的。 */
    private long seenBagTake;
    private String bagTakeText = "";
    private int bagTakeTicks;

    public StationPanel(AbstractContainerScreen<?> screen) {
        this.screen = screen;
        host = (StationHost) screen;
        addon = VanillaClient.instance();
        volume = addon.volume();
        player = new WornPreview(volume, this);
        simple = new SimplePanel(volume);
        lids = new WornLids(volume::ready, volume::lid);
        seenRejection = addon.rejection().serial();
        seenBagTake = addon.bagTake().serial();
        if (addon.takeOpenedByKey()) {
            // 这一页是按打开背包键开出来的：键多半还按着，这一次松开不关页。
            openKeyHold.opened(volume.openKeyDown());
        }
    }

    /** 这一页右侧能在随身容器栏和手动内景之间切换：页面允许，而且放得下栏。 */
    private boolean simpleSwitchable() {
        return host.stationSimple() && layout().simpleAvailable();
    }

    /** 右侧现在画的是简化视图的随身容器栏。页面要按它给自己的控件让位置（Pocket 的合成格）。 */
    public boolean simpleShown() {
        return enabled() && simpleSwitchable() && volume.bagView() == BagView.SIMPLE;
    }

    /** 玩家选的是简化视图、这一页也允许出栏；页面排版要在栏显示之前就知道。 */
    public boolean simplePreferred() {
        return host.stationSimple() && volume.bagView() == BagView.SIMPLE;
    }

    private void switchView() {
        // 选择立刻落盘。物品都在原处，换的只是怎么看、怎么摆。
        boolean fromSimple = volume.bagView() == BagView.SIMPLE;
        resetCapture();
        simple.closeHelp();
        simple.closeTake();
        simple.clearPick();
        if (fromSimple && screen instanceof InventoryScreen) {
            // 玩家背包页换到完整视图：打开独立的三维页。先照原版关页，光标上的物品由服务器放回物品栏，再开。
            Minecraft.getInstance().player.closeContainer();
            volume.switchToFull();
            return;
        }
        // 熔炉、箱子这些页离不开：右侧原地在随身容器栏和手动内景之间换。
        if (!fromSimple && !active.isEmpty()) {
            closeInterior();
        }
        volume.bagView(fromSimple ? BagView.VOLUME : BagView.SIMPLE);
    }

    /** 随身容器栏本体；同包的验收探针用它定位物品和按钮。 */
    SimplePanel simple() {
        return simple;
    }

    /** 页面给随身容器栏的地方：起始位置和能长到的范围。 */
    SimplePanel.Place place() {
        var layout = layout();
        return new SimplePanel.Place(layout.simple(), layout.interior());
    }

    int viewSwitchX() {
        return screen.width - StationLayout.MARGIN_PIXELS - INFO_RADIUS_PIXELS * 2 - 1
                - VIEW_SWITCH_GAP_PIXELS - ViewGlyphs.SIZE;
    }

    int viewSwitchY() {
        return INFO_RADIUS_PIXELS + GAP_PIXELS - ViewGlyphs.SIZE / 2;
    }

    /** 手动内景时右上角有一个「返回简化视图」的按钮；随身容器栏自己带「改用完整视图」的按钮。 */
    private boolean viewSwitchShown() {
        return simpleSwitchable() && volume.bagView() == BagView.VOLUME;
    }

    private void drawViewSwitch(GuiGraphicsExtractor context, int mx, int my) {
        if (!viewSwitchShown()) {
            return;
        }
        int x = viewSwitchX();
        int y = viewSwitchY();
        boolean hovered = ViewGlyphs.contains(x, y, mx, my);
        ViewGlyphs.draw(context, ViewGlyphs.Glyph.SIMPLE, x, y, new ViewGlyphs.Colors(
                color(ThemeTokens.HUD_BACKGROUND),
                color(hovered ? ThemeTokens.ACCENT : ThemeTokens.BORDER),
                color(ThemeTokens.TEXT)));
        if (hovered && !help) {
            context.setTooltipForNextFrame(
                    Minecraft.getInstance().font, Component.literal(ViewGlyphs.Glyph.SIMPLE.hint()), mx, my);
        }
    }

    /** 每 tick 一次，页面显不显示两侧场景都调：放不下的反馈按刻计时；打开背包键按一下松开关掉玩家背包页。 */
    public void tick() {
        simple.tick();
        tickBagTake();
        if (!(screen instanceof InventoryScreen)) {
            return;
        }
        var client = Minecraft.getInstance();
        if (!client.isWindowActive()) {
            openKeyHold.cancel();
        }
        if (openKeyHold.released(volume.openKeyDown())) {
            screen.onClose();
        }
    }

    private StationLayout layout() {
        // 页面提供区域，人物和内景继续使用同一套渲染与拖放逻辑。
        return host.stationLayout();
    }

    public boolean interiorOpen() {
        // 玩家 E 页用内景替换合成展示，合成库存仍由原版持有。
        return !active.isEmpty();
    }

    public boolean enabled() {
        // 页签不承载玩家库存、高 GUI 缩放或展开配方书挤占空间时，保留完整原版交互，不叠压模型到槽位上。
        if (!host.stationActive()) {
            return false;
        }
        if (screen instanceof RecipeBookScreenAccess recipes
                && recipes.bs3dVanilla$recipeBook().isVisible()) {
            return false;
        }
        return addon.ready(screen) && layout().visible();
    }

    public List<Area> statusBlockers() {
        // 原版布局不占位；空的右侧场景仍可放图标，打开容器后才让出整块内景和底边反馈。
        if (!enabled()) {
            return List.of();
        }
        List<Area> blocked = new ArrayList<>();
        blocked.add(infoButtonArea());
        if (help) {
            Rect playerArea = layout().player();
            var font = Minecraft.getInstance().font;
            int height = helpLines(playerArea.width()).size() * (font.lineHeight + GAP_PIXELS) + GAP_PIXELS * 2;
            blocked.add(new Area(playerArea.x(), playerArea.y(), playerArea.width(), height));
        }
        if (simpleShown()) {
            Rect panel = simple.frame(place());
            blocked.add(new Area(panel.x(), panel.y(), panel.width(), panel.height()));
        } else if (!active.isEmpty() && findContainer(active) != null) {
            blocked.add(interiorArea());
        }
        return List.copyOf(blocked);
    }

    public Area infoButtonArea() {
        // 点击范围一直延伸到右边缘；圆形绘制的最下方可能比标题栏多一像素。
        int width = BUTTON_PIXELS + StationLayout.MARGIN_PIXELS;
        int paintedHeight = GAP_PIXELS + INFO_RADIUS_PIXELS * 2 + 1;
        int height = Math.max(StationLayout.HEADER_PIXELS, paintedHeight);
        return new Area(screen.width - width, 0, width, height);
    }

    public Area interiorArea() {
        // 标题、可见层范围条、内景和操作反馈都画在布局给出的同一块区域里。
        Rect area = layout().interior();
        return new Area(area.x(), area.y(), area.width(), area.height());
    }

    public void draw(GuiGraphicsExtractor context, int mx, int my) {
        // 页面状态就绪后绘制人物、内景与同一事务的反馈。
        drawScene(context, mx, my);
        // 配方书展开时两侧场景整个收起，取料提示要在这时候看得到，所以不跟着场景走。
        drawBagTake(context);
    }

    private void tickBagTake() {
        var latest = addon.bagTake();
        if (latest.serial() != seenBagTake) {
            seenBagTake = latest.serial();
            bagTakeText = I18n.get("bs3d_vanilla.recipe_book.from_bags", latest.count());
            bagTakeTicks = NOTICE_TICKS;
        } else if (bagTakeTicks > 0) {
            bagTakeTicks--;
        }
    }

    /** 正显示着的取料提示；没有时为空串。同包的验收探针也读它。 */
    String bagTakeNotice() {
        // 旧版界面保持原样，只在新版界面提示。
        return bagTakeTicks > 0 && InventoryUiClient.usesModernWindows() ? bagTakeText : "";
    }

    private void drawBagTake(GuiGraphicsExtractor context) {
        String text = bagTakeNotice();
        if (text.isEmpty()) {
            return;
        }
        // 贴在原版窗口下沿外面、左右居中，不压格子；最后几刻淡出。
        var font = Minecraft.getInstance().font;
        int width = font.width(text) + NOTICE_PAD_PIXELS * 2;
        int height = font.lineHeight + NOTICE_PAD_PIXELS * 2;
        int x = host.stationLeft() + (host.stationWidth() - width) / 2;
        int y = Math.min(host.stationTop() + host.stationHeight() + GAP_PIXELS, screen.height - height);
        context.fill(x, y, x + width, y + height, faded(ThemeTokens.HUD_BACKGROUND));
        context.outline(x, y, width, height, faded(ThemeTokens.BORDER));
        context.text(font, text, x + NOTICE_PAD_PIXELS, y + NOTICE_PAD_PIXELS + 1, faded(ThemeTokens.TEXT),
                false /* shadow */);
    }

    private int faded(String token) {
        int tint = color(token);
        int alpha = (tint >>> ALPHA_SHIFT) * Math.min(bagTakeTicks, NOTICE_FADE_TICKS) / NOTICE_FADE_TICKS;
        return alpha << ALPHA_SHIFT | tint & RGB_MASK;
    }

    private void drawScene(GuiGraphicsExtractor context, int mx, int my) {
        if (!enabled()) {
            // 配方书展开、页签不带玩家库存时右侧不画，世界里的盖子也合上。
            lids.show(Set.of());
            return;
        }
        // 新页面首次绘制时建立地面租约，不在渲染循环里重复扫描世界目录。
        String menu = addon.state().getMenu();
        if (!sceneMenu.equals(menu) && openScene()) {
            sceneMenu = menu;
        }
        mouseX = mx;
        mouseY = my;
        syncAnimations();
        var layout = layout();
        observeRejection();
        boolean column = simpleShown();
        if (column && !active.isEmpty()) {
            // 随身容器栏和手动内景占同一块地方：栏显示时内景收起，不留一个看不见却还开着的容器。
            animations.get(active).close();
            active = "";
        }
        // 栏里每只身上的包都摊开着；手动内景只开着 active 那一只。
        Set<String> worn = WornLids.worn(volume.state().getContainersList());
        if (!column) {
            worn.retainAll(Set.of(active));
        }
        lids.show(worn);
        drawPlayer(context, layout.player(), mx, my);
        if (column) {
            boolean interactive = !help && !player.equipmentMenuVisible();
            simple.draw(context, place(), mx, my, interactive,
                    interactive && !busy() && screen.getMenu().getCarried().isEmpty());
        } else {
            drawInterior(context, layout.interior(), mx, my);
        }
        drawRejectedSlot(context);
        drawViewSwitch(context, mx, my);
        drawInfo(context, layout);
        player.drawDropTarget(context, Minecraft.getInstance().font, mx, my);
        drawFeedback(context, layout, mx, my);
        player.drawEquipmentMenu(context, equipmentMenuArea(), mx, my);
    }

    private Rect equipmentMenuArea() {
        // 「外观」格每次都在图标列里，用它找整列现在的位置；旧版界面没有图标列。
        Rect area = BackpackWindows.entryBounds(screen, RAIL_APPEARANCE)
                .map(cell -> StationLayout.equipmentMenuArea(screen.width, screen.height,
                        cell.x(), cell.x() + cell.width()))
                .orElseGet(() -> StationLayout.equipmentMenuArea(screen.width, screen.height, 0, 0));
        // 列表画在原版格子之前，盖到格子上会被格子压住，所以往上让开快捷栏和背包格。
        var slots = new java.util.ArrayList<Rect>();
        for (var slot : screen.getMenu().slots) {
            if (slot.isActive() && PlayerInventoryView.visible(screen, slot)) {
                slots.add(new Rect(host.stationLeft() + slot.x, host.stationTop() + slot.y, SLOT_ICON_PIXELS,
                        SLOT_ICON_PIXELS));
            }
        }
        return StationLayout.equipmentMenuAbove(area, slots);
    }

    private void observeRejection() {
        // 每次拒绝出一次反馈：状态行写原因，来源抖一下、描红边，播一次失败声。
        var latest = addon.rejection();
        if (latest.serial() == seenRejection) {
            return;
        }
        seenRejection = latest.serial();
        rejectedSlot = latest.menuSlot();
        String container = "";
        for (var item : volume.state().getItemsList()) {
            if (item.getId().equals(latest.item())) {
                container = item.getContainer();
            }
        }
        simple.rejected(container, latest.detail());
        RejectSound.play();
    }

    private void drawRejectedSlot(GuiGraphicsExtractor context) {
        // 来源是原版格子：在那一格外沿描一圈两像素粗的错误色边，和栏里的内景同一个节拍左右抖。
        if (rejectedSlot < 0 || !simple.rejecting()) {
            return;
        }
        int index = rejectedSlot;
        Slot slot = findPageSlot(target -> target.index == index);
        if (slot == null || !host.stationSlotVisible(slot)) {
            return;
        }
        int x = host.stationLeft() + slot.x - 1 + simple.shakeOffset();
        int y = host.stationTop() + slot.y - 1;
        int tint = InventoryUiClient.runtime().color(ThemeTokens.INPUT_ERROR);
        context.outline(x, y, SLOT_FRAME_PIXELS, SLOT_FRAME_PIXELS, tint);
        context.outline(x - 1, y - 1, SLOT_FRAME_PIXELS + 2, SLOT_FRAME_PIXELS + 2, tint);
    }

    private boolean openScene() {
        // 本地光标携物时服务器光标为空，场景请求会被指纹拒绝；放下物品后的下一帧再建立。
        if (localCursor()) {
            return false;
        }
        return addon.action(screen, request -> request.setOpenScene(OpenSceneRequest.getDefaultInstance()));
    }

    private void drawPlayer(GuiGraphicsExtractor context, Rect body, int mx, int my) {
        // 抓取来源使模型高亮变为可落色，网络等待仍保留权威来源占位。
        int scale =
                (int)
                        Math.min(
                                body.width() * PLAYER_WIDTH_RATIO,
                                body.height() * PLAYER_HEIGHT_RATIO);
        String source = "";
        if (selection != null) {
            source = selection.getItem();
            if (source.isEmpty()) {
                source = "cursor";
            }
        } else if (!screen.getMenu().getCarried().isEmpty()) {
            source = "cursor";
        }
        ItemStack stack = screen.getMenu().getCarried();
        if (selection != null) {
            stack = sourceStack(selection);
        }
        player.dropSource(source, stack);
        // 画中画铺满整个页面且不加平移，命中缓存与鼠标同为屏幕坐标，人物也不会被裁在小框里。
        player.draw(
                context,
                screen.width,
                screen.height,
                body.x() + body.width() / 2,
                body.y() + (int) (body.height() * PLAYER_BASELINE_RATIO),
                scale,
                mx,
                my,
                !help && !busy() && !player.equipmentMenuVisible() && body.contains(mx, my),
                animations);
    }

    private void drawFeedback(GuiGraphicsExtractor context, StationLayout layout, int mx, int my) {
        // 拒绝原因贴在内景区域底边，原版槽位排在场景下方时也不会被背景盖住。
        var font = Minecraft.getInstance().font;
        // 随身容器栏自己有一行状态行，原因由栏来写、过几秒淡出；这里只管手动内景。
        if (!addon.detail().isBlank() && !simpleShown()) {
            context.text(
                    font,
                    font.plainSubstrByWidth(addon.detail(), layout.interior().width()),
                    layout.interior().x(),
                    layout.interior().bottom() - font.lineHeight,
                    color(ThemeTokens.ACCENT));
        }
        // 模型和内景共用原版物品 tooltip，简介由 BS3D 已注册的回调追加。
        if (!busy() && screen.getMenu().getCarried().isEmpty() && !help && !player.equipmentMenuVisible()) {
            ItemStack hovered = hovered(mx, my);
            if (!hovered.isEmpty()) {
                context.setTooltipForNextFrame(font, hovered, mx, my);
            }
        }
    }

    private void syncAnimations() {
        // 物品被原版移走后及时清理内景，不能继续点击上一个快照留下的投影。
        long now = System.nanoTime();
        float seconds = lastFrame == 0 ? 0 : (now - lastFrame) / NANOS_PER_SECOND;
        lastFrame = now;
        animations.keySet().removeIf(id -> findContainer(id) == null);
        for (Container container : volume.state().getContainersList()) {
            var animation =
                    animations.computeIfAbsent(container.getId(), ignored -> new BagAnimation());
            animation.configure(ModelResources.find(container.getModel()));
            animation.advance(seconds);
        }
        interiors.keySet().retainAll(animations.keySet());
        ranges.keySet().retainAll(animations.keySet());
        if (!active.isEmpty() && findContainer(active) == null) {
            resetCapture();
            active = "";
        }
    }

    private Container findContainer(String id) {
        // 未打开内景和来源已移走都属于正常状态，不调用要求实例必定存在的查询入口。
        return volume.state().getContainersList().stream()
                .filter(container -> container.getId().equals(id))
                .findFirst()
                .orElse(null);
    }

    private void drawInterior(GuiGraphicsExtractor context, Rect area, int mx, int my) {
        var container = findContainer(active);
        if (container == null) {
            return;
        }
        var font = Minecraft.getInstance().font;
        int headerBottom = area.y() + StationLayout.HEADER_PIXELS;
        context.fill(
                area.x(), area.y(), area.right(), headerBottom, color(ThemeTokens.HUD_BACKGROUND));
        context.text(
                font,
                font.plainSubstrByWidth(container.getTitle(), area.width() - BUTTON_PIXELS * 2),
                area.x() + GAP_PIXELS,
                area.y() + GAP_PIXELS,
                color(ThemeTokens.TEXT),
                false);
        context.text(
                font,
                minimized ? "+" : "−",
                area.right() - BUTTON_PIXELS * 2,
                area.y() + GAP_PIXELS,
                color(ThemeTokens.TEXT),
                false);
        context.text(
                font,
                "×",
                area.right() - BUTTON_PIXELS,
                area.y() + GAP_PIXELS,
                color(ThemeTokens.TEXT),
                false);
        if (minimized || !animations.get(active).ready()) {
            return;
        }
        var interior = interiors.computeIfAbsent(active, ignored -> new InteriorRenderer());
        var range =
                ranges.computeIfAbsent(active, ignored -> new LayerRangeSlider(interior.layers()));
        interior.layers().resize(container.getSize().getHeight());
        range.layout(new Rect(area.x(), headerBottom, area.width(), LayerRangeSlider.HEIGHT));
        range.draw(context, font);
        Rect viewport = viewport();
        // 手里拿着东西又指着没满的同种物品时，那一件描边：松手会并进去。
        var moving = selection == null ? DragTransfer.newBuilder().setCursor(true /* cursor */).build() : selection;
        var held = interior.mergeTarget(volume, sourceStack(moving), moving.getItem(), mx, my);
        interior.draw(context, volume, container, viewport, mx, my, held == null ? "" : held.getId(), null, orientation);
    }

    private void drawInfo(GuiGraphicsExtractor context, StationLayout layout) {
        // 圆形信息按钮只在需要时展开操作说明，不增加常驻底栏。
        var font = Minecraft.getInstance().font;
        int centerX = screen.width - StationLayout.MARGIN_PIXELS - INFO_RADIUS_PIXELS;
        int centerY = INFO_RADIUS_PIXELS + GAP_PIXELS;
        for (int dy = -INFO_RADIUS_PIXELS; dy <= INFO_RADIUS_PIXELS; dy++) {
            int span = (int) Math.sqrt(INFO_RADIUS_PIXELS * INFO_RADIUS_PIXELS - dy * dy);
            context.fill(
                    centerX - span,
                    centerY + dy,
                    centerX + span + 1,
                    centerY + dy + 1,
                    color(ThemeTokens.HUD_BACKGROUND));
        }
        context.text(
                font,
                "i",
                centerX - font.width("i") / 2,
                centerY - font.lineHeight / 2,
                color(ThemeTokens.TEXT),
                false);
        if (help) {
            Rect area = layout.player();
            var lines = helpLines(area.width());
            int bottom = area.y() + lines.size() * (font.lineHeight + GAP_PIXELS) + GAP_PIXELS * 2;
            context.fill(
                    area.x(), area.y(), area.right(), bottom, color(ThemeTokens.HUD_BACKGROUND));
            int y = area.y() + GAP_PIXELS;
            for (var line : lines) {
                context.text(
                        font, line, area.x() + GAP_PIXELS, y, color(ThemeTokens.TEXT), false);
                y += font.lineHeight + GAP_PIXELS;
            }
        }
    }

    private List<FormattedCharSequence> helpLines(int width) {
        // 说明绘制和占位测量共用同一次折行规则，按键名称与窗口宽度变化时保持一致。
        // bs3d 自己的操作一律是按住打开背包键（默认 B）再按别的（用户 12-02）。
        String b = volume.openKeyName();
        return Minecraft.getInstance().font.split(
                Component.translatable("bs3d_vanilla.station.help", b),
                width);
    }

    public boolean press(double x, double y, int button) {
        // 按下时定归属（见 StationGesture）：原版槽位上的手势交给原版，场景里的归场景，拖动和松开跟着按下走。
        gesture = null;
        owner = null;
        pressedSlot = null;
        if (!enabled()) {
            return false;
        }
        pressX = x;
        pressY = y;
        moved = false;
        if (volume.quickMoveHeld()) {
            // 按着打开背包键点东西：这次按键是修饰键，松开时不关页。
            openKeyHold.usedAsModifier();
        }
        if (player.clickEquipmentMenu(x, y, button)) {
            resetCapture();
            equipmentClick = true;
            owner = StationGesture.Owner.SCENE;
            return true;
        }
        if (addon.busy()) {
            // 上一次转移还在等服务器回执：这次手势整个吞掉，不让原版和场景在旧快照上动物品。
            owner = StationGesture.Owner.SCENE;
            return true;
        }
        if (simpleShown() && simple.take() != null) {
            // 数量条开着：这次按下只归它，点在外面就是取消。
            owner = StationGesture.Owner.SCENE;
            pressTake(x, y, button);
            return true;
        }
        var layout = layout();
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && x >= screen.width - BUTTON_PIXELS - StationLayout.MARGIN_PIXELS
                && y < StationLayout.HEADER_PIXELS) {
            help = !help;
            owner = StationGesture.Owner.SCENE;
            return true;
        }
        if (viewSwitchShown() && ViewGlyphs.contains(viewSwitchX(), viewSwitchY(), x, y)) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                switchView();
            }
            owner = StationGesture.Owner.SCENE;
            return true;
        }
        if (selection != null) {
            owner = StationGesture.Owner.SCENE;
            return true;
        }
        Slot slot = host.stationSlotAt(x, y);
        // 场景要是压在原版界面框（格子、人物预览）上，重叠处的普通点击还给原版，按住 B 才归场景（用户 12-02）。
        boolean inScene = slot == null && inScene(x, y) && (!overVanillaFrame(x, y) || volume.quickMoveHeld());
        ItemStack cursor = screen.getMenu().getCarried();
        gesture = new StationGesture.Press(
                button,
                slot != null,
                slot != null && slot.hasItem(),
                slot != null && slot.hasItem() && menuSlot(slot) != null,
                inScene,
                cursor.isEmpty(),
                volume.quickMoveHeld(),
                Minecraft.getInstance().hasShiftDown());
        owner = StationGesture.owner(gesture);
        if (owner == StationGesture.Owner.VANILLA) {
            pressedSlot = slot;
            return false;
        }
        if (slot != null) {
            quickStore(slot);
            return true;
        }
        if (simpleShown() && simple.frame(place()).contains(x, y)) {
            return pressSimple(x, y, button);
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && layout.player().contains(x, y)) {
                // 人物右拖旋转，没拖动的松开打开装备列表。
                rotatingPlayer = true;
            }
            return true;
        }
        if (layout.player().contains(x, y)) {
            return pressPlayer(x, y);
        }
        return pressInterior(x, y, layout.interior());
    }

    private boolean pressSimple(double x, double y, int button) {
        // 栏上的按下都归场景，没有拖动：存取都是点一下，位置和朝向由服务器找。别的位置只是吞掉，不让原版当成点在界面外。
        var hit = simple.hit(place(), x, y);
        boolean left = button == GLFW.GLFW_MOUSE_BUTTON_LEFT;
        boolean carrying = !screen.getMenu().getCarried().isEmpty();
        switch (hit.target()) {
            case FULL_VIEW -> {
                if (left) {
                    switchView();
                }
            }
            case INFO -> {
                if (left) {
                    simple.toggleHelp();
                }
            }
            case EXPAND -> {
                if (left && carrying) {
                    storeInto(hit.container());
                } else if (left) {
                    simple.toggleChildren(hit.container());
                }
            }
            case TITLE -> {
                if (left && carrying) {
                    storeInto(hit.container());
                } else if (left) {
                    volume.togglePreferredContainer(hit.container());
                }
            }
            case ITEM -> {
                if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && !carrying && simple.pickedIn(hit.container())) {
                    // 滚轮高亮着这一块里的一件：右键对它开数量条（高亮的是内层容器时也是，数量固定为 1）。
                    simple.openTake();
                } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                    // 没有高亮：右键点内层容器照旧展开或收起它。
                    simple.toggleChild(hit);
                } else if (left && carrying) {
                    storeInto(hit.container());
                } else if (left && quickMove()) {
                    // 按着打开背包键点：整组取回物品栏，先并堆再找空格。
                    orientation = 0;
                    submit(DragTransfer.newBuilder().setItem(hit.item()).setPlayerInventory(true /* playerInventory */));
                } else if (left) {
                    // 不按键点：整组拿到光标上，之后照原版点格子放下。
                    addon.action(screen, request -> request.setTakeItem(hit.item()));
                }
            }
            case QUICK -> {
                // 挂件的格：光标上拿着东西就整组放进这一格，不收时状态行写原因；
                // 空手按着打开背包键点，整格取回物品栏（服务端先并堆再找空格）。
                if (left && carrying) {
                    submit(DragTransfer.newBuilder().setCursor(true /* cursor */).setQuick(hit.quickRef()));
                } else if (left && quickMove() && !simple.quickStack(hit.quickRef()).isEmpty()) {
                    volume.takeQuick(hit.quickRef());
                }
            }
            case VIEW -> {
                if (left && carrying) {
                    storeInto(hit.container());
                } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && !carrying && simple.pickedIn(hit.container())) {
                    simple.openTake();
                }
            }
            default -> {}
        }
        return true;
    }

    private void pressTake(double x, double y, int button) {
        boolean left = button == GLFW.GLFW_MOUSE_BUTTON_LEFT;
        switch (simple.takePart(place(), x, y)) {
            case SLIDER -> {
                if (left) {
                    slidingTake = true;
                    simple.slideTake(place(), x);
                }
            }
            case CONFIRM -> {
                if (left) {
                    confirmTake();
                }
            }
            case CANCEL, OUTSIDE -> simple.closeTake();
            case INSIDE -> {}
        }
    }

    /** 数量条点了「取出」或按了回车：数量有效就发请求并收起数量条；上一次操作还在等回执时不动。 */
    private void confirmTake() {
        var take = simple.take();
        if (take == null || !take.quantity().valid() || addon.busy()) {
            return;
        }
        if (take.whole()) {
            // 容器本身、地面背包里的物品：走已有的整组取回。
            orientation = 0;
            submit(DragTransfer.newBuilder().setItem(take.item()).setPlayerInventory(true /* playerInventory */));
        } else {
            int count = take.quantity().value();
            addon.action(screen, request -> request.setTakeCount(
                    TakeCount.newBuilder().setItem(take.item()).setCount(count)));
        }
        simple.closeTake();
    }

    /** 数量条开着时的按键；返回 true 表示这个键被数量条用掉了。 */
    private boolean keyTake(KeyEvent event) {
        var take = simple.take();
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            simple.closeTake();
            return true;
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            confirmTake();
            return true;
        }
        if (key == GLFW.GLFW_KEY_BACKSPACE) {
            take.quantity().backspace();
            return true;
        }
        if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
            take.quantity().nudge(key == GLFW.GLFW_KEY_RIGHT ? 1 : -1);
            return true;
        }
        int digit = key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9 ? key - GLFW.GLFW_KEY_0
                : key >= GLFW.GLFW_KEY_KP_0 && key <= GLFW.GLFW_KEY_KP_9 ? key - GLFW.GLFW_KEY_KP_0 : -1;
        if (digit >= 0) {
            take.quantity().type(digit);
            return true;
        }
        return false;
    }

    private void storeInto(String container) {
        // 光标上的物品放进指定的这件容器，位置和朝向由服务器找。
        orientation = 0;
        submit(DragTransfer.newBuilder().setCursor(true /* cursor */).setBag(automatic(container)));
    }

    private boolean overVanillaFrame(double x, double y) {
        int left = host.stationLeft();
        int top = host.stationTop();
        return x >= left && x < left + host.stationWidth() && y >= top && y < top + host.stationHeight();
    }

    private void quickStore(Slot pressed) {
        // 按住打开背包键点原版格子：身上挂件有格收这件就放进挂件（剑进剑匣、药进医药匣）；
        // 不然整格直接收进随身容器，由服务器自动寻位。
        // 用户 12-16 定：先进挂件，挂件满了或不收再进随身容器（简化视图和完整面板一样）。
        if (pressed.container instanceof Inventory && quickStoreAccessory(pressed)) {
            return;
        }
        orientation = 0;
        var source = DragTransfer.newBuilder().setSlot(menuSlot(pressed));
        submit(source.setBag(automatic(Volumes.CARRIED)));
    }

    private boolean quickStoreAccessory(Slot pressed) {
        var player = Minecraft.getInstance().player;
        if (player == null || pressed.getItem().isEmpty() || volume.busy()) {
            return false;
        }
        var source = PlayerSlotStack.newBuilder()
                .setPlayerSlot(pressed.getContainerSlot())
                .setStackNbt(StackCodec.encode(pressed.getItem(), player.registryAccess()))
                .build();
        var target = volume.quickTarget(source);
        if (target == null) {
            return false;
        }
        volume.storeQuick("", source, target);
        return true;
    }

    /** 在场景里按住打开背包键点物品：在 3D 和身上之间快速移动。Shift 不算（11-17 用户定的，见 BS3D-QUICKMOVE-KEY-TASK）。 */
    private boolean quickMove() {
        return volume.quickMoveHeld();
    }

    private boolean pressPlayer(double x, double y) {
        // 模型命中优先于身体部位，携物点击模型使用自动寻位。
        ItemStack cursor = screen.getMenu().getCarried();
        var worn = player.equipmentAt(x, y, cursor);
        if (worn != null) {
            submit(DragTransfer.newBuilder()
                    .setCursor(true /* cursor */)
                    .setWorn(worn));
            return true;
        }
        String bag = player.pick(x, y);
        if (!bag.isEmpty()) {
            if (cursor.isEmpty() && simpleShown()) {
                // 简化视图里点身上的容器：栏滚到它那一块。
                simple.reveal(place(), bag);
            } else if (cursor.isEmpty()) {
                open(bag);
            } else {
                var target = automatic(bag);
                submit(DragTransfer.newBuilder()
                        .setCursor(true /* cursor */)
                        .setBag(target));
            }
            return true;
        }
        int slot = player.slotAt(x, y);
        if (slot < 0) {
            rotatingPlayer = true;
        } else if (cursor.isEmpty()) {
            selectBody(slot);
        } else {
            dropOnBody(slot);
        }
        return true;
    }

    private void selectBody(int slot) {
        // 身体部位只记录来源，按着打开背包键直接选择随身自动目标。
        orientation = 0;
        var source = bodySlot(slot);
        selection = DragTransfer.newBuilder()
                .setBody(source)
                .build();
        if (quickMove()) {
            submit(selection.toBuilder().setBag(automatic(Volumes.CARRIED)));
        }
    }

    private void dropOnBody(int slot) {
        // 本地光标没有服务器对应物，穿戴改为点击对应的原版页面槽，盔甲槽规则仍由原版槽位判断。
        if (localCursor()) {
            Slot target = bodyPageSlot(slot);
            if (target != null) {
                host.stationClick(target);
            }
            return;
        }
        var target = bodySlot(slot);
        submit(DragTransfer.newBuilder()
                .setCursor(true /* cursor */)
                .setBodyDestination(target));
    }

    private boolean pressInterior(double x, double y, Rect area) {
        // 标题和切片控件先处理，只有可用内景才允许选择物品。
        if (active.isEmpty()) {
            return true;
        }
        if (y < area.y() + StationLayout.HEADER_PIXELS) {
            if (x >= area.right() - BUTTON_PIXELS) {
                closeInterior();
            } else if (x >= area.right() - BUTTON_PIXELS * 2) {
                minimized = !minimized;
            }
            return true;
        }
        if (minimized || !animations.get(active).ready()) {
            return true;
        }
        if (!interiors.containsKey(active)) {
            // 恢复窗口后的下一帧才建立投影，不能使用不存在或已被清理的命中数据。
            return true;
        }
        if (interiors.get(active).pressDirectionButton(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT)) {
            // 内景右上角的水平拖动方向按钮（bs3d 画的），点中只切换方向。
            return true;
        }
        var range = ranges.get(active);
        if (range != null && range.contains(x, y)) {
            sliding = true;
            range.press(x, y);
            interiors.get(active).invalidateHits();
            return true;
        }
        if (!screen.getMenu().getCarried().isEmpty()) {
            store(x, y);
            return true;
        }
        selectInteriorItem(x, y);
        return true;
    }

    private void selectInteriorItem(double x, double y) {
        // 内景保留物品朝向，空白处仅旋转相机。
        String item = interiors.get(active).itemAt(x, y);
        if (item.isEmpty()) {
            rotatingInterior = true;
        } else {
            selection = DragTransfer.newBuilder()
                    .setItem(item)
                    .build();
            // 命中用的是上一帧的投影，这件物品可能刚被服务器移走：找不到就按原始朝向，提交后由服务器拒绝。
            orientation = volume.state().getItemsList().stream()
                    .filter(value -> value.getId().equals(item))
                    .findFirst()
                    .map(value -> value.getOrientation())
                    .orElse(0);
            if (quickMove()) {
                submit(selection.toBuilder().setPlayerInventory(true /* playerInventory */));
            }
        }
    }

    public void open(String id) {
        // 切换内景只改变展示，不生成转移请求；空白点击不会自动移动任何物品。
        if (!active.isEmpty() && !active.equals(id)) {
            animations.get(active).close();
        }
        active = id;
        minimized = false;
        animations.computeIfAbsent(id, ignored -> new BagAnimation()).open();
        volume.containerSound(id, ContainerSounds.Action.OPEN);
    }

    private void closeInterior() {
        // 关闭只改变展示和声音，即时转移已经完成。
        animations.get(active).close();
        volume.containerSound(active, ContainerSounds.Action.CLOSE);
        active = "";
    }

    private PlayerSlot bodySlot(int slot) {
        // 模型部位使用真实玩家槽号，指纹固定在抓取或选择落点时。
        var stack = Minecraft.getInstance().player.getInventory().getItem(slot);
        return PlayerSlot.newBuilder()
                .setSlot(slot)
                .setFingerprint(StackCodec.fingerprint(stack, Minecraft.getInstance().player.registryAccess()))
                .build();
    }

    private MenuSlot menuSlot(Slot pageSlot) {
        // 原版页面槽号与 Inventory 槽号不同，协议明确区分；页面专有槽没有服务器槽，返回 null。
        Slot slot = host.stationMenuSlot(pageSlot);
        if (slot == null) {
            return null;
        }
        return MenuSlot.newBuilder()
                .setSlot(slot.index)
                .setFingerprint(StackCodec.fingerprint(slot.getItem(), Minecraft.getInstance().player.registryAccess()))
                .build();
    }

    private Slot findPageSlot(Predicate<Slot> menuSlot) {
        // 按服务器菜单槽反查页面上的点击入口，普通页面两者是同一个槽。
        for (Slot slot : screen.getMenu().slots) {
            Slot target = host.stationMenuSlot(slot);
            if (target != null && menuSlot.test(target)) {
                return slot;
            }
        }
        return null;
    }

    private Slot bodyPageSlot(int inventorySlot) {
        // 创造页的盔甲与副手槽虽不显示，仍是原版创造写入的入口。
        var inventory = Minecraft.getInstance().player.getInventory();
        return findPageSlot(target -> target.container == inventory && target.getContainerSlot() == inventorySlot);
    }

    private boolean localCursor() {
        // 创造页光标只在客户端，携物时提交事务会被指纹拒绝，随后的全量同步还会清掉本地光标。
        if (host.stationSharedCursor()) {
            return false;
        }
        return !screen.getMenu().getCarried().isEmpty();
    }

    private BagDestination automatic(String container) {
        // 自动落点不提交切片和格位：服务端先按这里给的朝向搜完整容量，放不下再试其余朝向。
        var destination = BagDestination.newBuilder()
                .setContainer(container)
                .setOrientation(orientation)
                .setAutoPlace(true /* autoPlace */)
                .setAnyOrientation(true /* anyOrientation */);
        if (container.equals(Volumes.CARRIED)) {
            // 没指定哪一件时，先试玩家设成「优先存入」的那件。
            destination.setPreferred(volume.preferredContainer());
        }
        return destination.build();
    }

    private BagDestination manual(DragTransfer source, double x, double y) {
        // 只有内景具体格位使用手动放置，合盖模型由 automatic 处理。
        if (active.isEmpty() || minimized || !viewport().contains(x, y)) {
            return null;
        }
        var interior = interiors.get(active);
        if (interior == null) {
            return null;
        }
        // 指着没满的同种物品就并进去，不然按指针下的格子放。
        var held = interior.mergeTarget(volume, sourceStack(source), source.getItem(), x, y);
        var cell = held == null ? interior.cellAt(x, y) : held.getCell();
        if (cell == null) {
            return null;
        }
        return BagDestination.newBuilder()
                .setContainer(active)
                .setX(cell.getX())
                .setY(cell.getY())
                .setZ(cell.getZ())
                .setOrientation(orientation)
                .build();
    }

    private void store(double x, double y) {
        // 原版光标来源同样只提交一次完整转移意图。
        var source = DragTransfer.newBuilder().setCursor(true /* cursor */);
        var target = manual(source.build(), x, y);
        if (target != null) {
            submit(source.setBag(target));
        }
    }

    private void submit(DragTransfer.Builder transfer) {
        // 创造穿戴先经原版写槽，其余请求不预测修改光标；回执不再补客户端点击。
        if (localCursor()) {
            var request = transfer.build();
            if (request.hasCursor() && request.hasWorn()) {
                CreativeEquipment.wear(screen, request);
            } else {
                addon.reject(I18n.get("bs3d_vanilla.station.cursor_first"));
            }
            resetCapture();
            return;
        }
        var request = transfer.build();
        addon.action(screen, action -> action.setTransfer(request));
        resetCapture();
    }

    public boolean drag(double x, double y, int button, double dx, double dy) {
        // 归原版的手势只记有没有拖动过，拖动本身（分堆、拖着物品走）交给原版。
        if (!enabled()) {
            return false;
        }
        double distanceX = x - pressX;
        double distanceY = y - pressY;
        moved |= distanceX * distanceX + distanceY * distanceY >= DRAG_THRESHOLD_SQUARED_PIXELS;
        if (owner != StationGesture.Owner.SCENE) {
            return false;
        }
        if (slidingTake) {
            simple.slideTake(place(), x);
        } else if (sliding) {
            ranges.get(active).drag(x);
            interiors.get(active).invalidateHits();
        } else if (rotatingPlayer) {
            player.rotate(dx, dy);
        } else if (rotatingInterior) {
            interiors.get(active).rotate(dx, dy);
        }
        return true;
    }

    public boolean release(double x, double y, int button) {
        // 归场景的手势松开一律由场景收尾并吞掉；归原版的交给原版，只有原版本来不处理的那种松开场景才接（拖进 3D）。
        var pressed = gesture;
        var pressedOwner = owner;
        var source = pressedSlot;
        gesture = null;
        owner = null;
        pressedSlot = null;
        if (!enabled()) {
            resetCapture();
            return pressedOwner == StationGesture.Owner.SCENE;
        }
        if (pressedOwner != StationGesture.Owner.SCENE) {
            boolean releaseInScene = host.stationSlotAt(x, y) == null && inScene(x, y);
            if (pressed != null && StationGesture.sceneTakesRelease(
                    pressed, moved, releaseInScene, screen.getMenu().getCarried().isEmpty())) {
                dropCursor(x, y, source);
                return true;
            }
            return false;
        }
        if (equipmentClick) {
            equipmentClick = false;
            return true;
        }
        if (rotatingPlayer && !moved && button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            player.openEquipmentMenu(x, y);
        }
        boolean camera = sliding || rotatingPlayer || rotatingInterior;
        slidingTake = false;
        sliding = false;
        rotatingPlayer = false;
        rotatingInterior = false;
        if (!camera && !addon.busy() && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            releaseSelection(x, y);
        }
        return true;
    }

    private void releaseSelection(double x, double y) {
        // 从人物或内景拿起的物品按松开处的落点提交一次转移；落点无效时只放弃这次选择。
        if (selection == null) {
            return;
        }
        if (!moved && selection.hasItem() && selection.getItem().equals(itemAt(x, y))) {
            return;
        }
        var target = destination(selection.toBuilder(), x, y);
        if (target != null) {
            submit(target);
        } else {
            resetCapture();
        }
    }

    private void dropCursor(double x, double y, Slot source) {
        // 原版刚把格子里的物品点起到光标上，拖到人物或内景松开：当作把它拖进 3D。
        var target = destination(DragTransfer.newBuilder().setCursor(true /* cursor */), x, y);
        if (target == null) {
            return;
        }
        if (!localCursor() || target.hasWorn()) {
            // 创造页的穿戴由 submit 先经原版创造写槽再提交。
            submit(target);
            return;
        }
        // 创造页的光标只在客户端，服务器看不到：先照原版点回原格，再以那一格为来源提交。
        if (source == null || host.stationMenuSlot(source) == null) {
            addon.reject(I18n.get("bs3d_vanilla.station.cursor_first"));
            return;
        }
        host.stationClick(source);
        var slot = menuSlot(source);
        var fromSlot = destination(DragTransfer.newBuilder().setSlot(slot), x, y);
        if (fromSlot != null) {
            submit(fromSlot);
        }
    }

    /**
     * 这一点落在两侧场景（人物、内景、右上角说明按钮）上。原版把界面框外的点击当成「丢出光标上的物品」，
     * 场景在框外，由 HandledScreenMixin 据此告诉原版这里不算框外。
     */
    public boolean covers(double x, double y) {
        if (!enabled()) {
            return false;
        }
        var info = infoButtonArea();
        boolean onInfo = x >= info.left() && x < info.right() && y >= info.top() && y < info.bottom();
        boolean onSwitch = viewSwitchShown() && ViewGlyphs.contains(viewSwitchX(), viewSwitchY(), x, y);
        return onInfo || onSwitch || inScene(x, y);
    }

    private boolean inScene(double x, double y) {
        var layout = layout();
        if (layout.player().contains(x, y)) {
            return true;
        }
        if (simpleShown()) {
            // 随身容器栏以外的右侧空地不是场景：带着物品点在那里照原版算界面外。
            return simple.frame(place()).contains(x, y);
        }
        return layout.interior().contains(x, y);
    }

    private DragTransfer.Builder destination(DragTransfer.Builder source, double x, double y) {
        // 原版槽、容器模型与具体内景格位按显示层次选择唯一落点；页面专有槽不接收事务。
        Slot slot = host.stationSlotAt(x, y);
        if (slot != null) {
            var target = menuSlot(slot);
            if (target == null) {
                return null;
            }
            return source.setDestination(target);
        }
        if (layout().player().contains(x, y)) {
            var worn = player.equipmentAt(x, y, sourceStack(source.build()));
            if (worn != null) {
                return source.setWorn(worn);
            }
            String bag = player.pick(x, y);
            if (!bag.isEmpty()) {
                return source.setBag(automatic(bag));
            }
            int body = player.slotAt(x, y);
            if (body >= 0) {
                return source.setBodyDestination(bodySlot(body));
            }
        }
        if (simpleShown()) {
            // 容器块没有具体格位：松在哪一块上就放进哪件容器。挂件一格一件，松在哪一格就放进哪一格。
            var hit = simple.hit(place(), x, y);
            if (hit.quickRef() != null) {
                return source.setQuick(hit.quickRef());
            }
            return hit.onBlock() ? source.setBag(automatic(hit.container())) : null;
        }
        var target = manual(source.build(), x, y);
        if (target != null) {
            return source.setBag(target);
        }
        return null;
    }

    private ItemStack sourceStack(DragTransfer source) {
        // 来源仍保留在真实槽位或光标，展示读取不改变原版栈。
        return switch (source.getSourceCase()) {
            case ITEM -> volume.stack(source.getItem());
            case BODY -> Minecraft.getInstance().player.getInventory().getItem(source.getBody().getSlot());
            case SLOT -> {
                Slot page = findPageSlot(target -> target.index == source.getSlot().getSlot());
                if (page == null) {
                    yield ItemStack.EMPTY;
                }
                yield page.getItem();
            }
            case CURSOR -> screen.getMenu().getCarried();
            default -> ItemStack.EMPTY;
        };
    }

    @Override
    public boolean busy() {
        return addon.busy() || volume.busy();
    }

    @Override
    public String status() {
        return addon.detail();
    }

    @Override
    public void unequip(String item, long revision) {
        // 卸装沿用当前页面的来源指纹、光标、归属与回滚规则。
        if (!enabled() || busy() || volume.state().getRevision() != revision
                || ModelEquipment.worn(volume.state()).stream().noneMatch(entry -> entry.id().equals(item))) {
            return;
        }
        submit(DragTransfer.newBuilder()
                .setItem(item)
                .setPlayerInventory(true /* playerInventory */));
    }

    private String itemAt(double x, double y) {
        // 仅查询当前已展开内景，不能沿用被关闭窗口的旧命中。
        if (active.isEmpty() || minimized || !viewport().contains(x, y)) {
            return "";
        }
        var interior = interiors.get(active);
        if (interior == null) {
            return "";
        }
        return interior.itemAt(x, y);
    }

    public boolean scroll(double x, double y, double amount) {
        if (enabled() && player.scrollEquipmentMenu(amount)) {
            return true;
        }
        if (simpleShown()) {
            // 栏上的滚轮翻块；栏外的留给原版。
            return simple.scroll(place(), x, y, amount);
        }
        if (enabled() && !active.isEmpty() && !minimized && viewport().contains(x, y)) {
            var interior = interiors.get(active);
            if (interior != null) {
                interior.zoom(amount);
            }
            return true;
        }
        return false;
    }

    public boolean key(KeyEvent event) {
        // 打开背包键按一下松开关页：这里只记按下，松开在 tick 里看。页面没显示场景时也算。
        if (volume.openKey().matches(event)) {
            openKeyHold.pressed();
        } else if (volume.quickMoveHeld()) {
            openKeyHold.usedAsModifier();
        }
        // 旋转键沿用 BS3D 配置，只有选中物品时消费输入。
        if (!enabled()) {
            return false;
        }
        if (player.equipmentMenuVisible()) {
            if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
                player.closeEquipmentMenu();
            }
            return true;
        }
        if (simpleShown() && simple.take() != null && keyTake(event)) {
            // 数量条开着：Esc 是取消数量条，不关页；回车、数字、退格、左右方向键归数量条。
            return true;
        }
        if (event.key() == GLFW.GLFW_KEY_ESCAPE
                || Minecraft.getInstance().options.keyInventory.matches(event)) {
            resetCapture();
            return false;
        }
        if (event.key() == GLFW.GLFW_KEY_C && volume.quickMoveHeld() && simpleSwitchable()) {
            // B+C：简化视图和完整视图互换，和栏上、右上角的按钮是同一件事。
            switchView();
            return true;
        }
        // 按住打开背包键（默认 B）+ R/T 才转物品，只在光标携物且鼠标位于内景时消费；
        // 不按 B 的 R/T 留给原版和别的模组（JEI 的 R/U、铁砧改名框打字）。
        if (!active.isEmpty()
                && volume.quickMoveHeld()
                && viewport().contains(mouseX, mouseY)
                && (selection != null || !screen.getMenu().getCarried().isEmpty())) {
            var pressedKey = InputConstants.getKey(event);
            boolean yaw = volume.rotateYaw().equals(pressedKey);
            boolean pitch = volume.rotatePitch().equals(pressedKey);
            if (yaw || pitch) {
                orientation =
                        OrthogonalRotation.turn(
                                orientation, pitch, event.hasShiftDown());
                return true;
            }
        }
        return addon.busy();
    }

    public void removed() {
        // 页面关闭立即释放地面访问，不让已消失的模型继续占用其他玩家的租约。
        volume.closeGround("");
        lids.closeAll();
        player.closeEquipmentMenu();
        simple.closeTake();
        simple.clearPick();
        resetCapture();
    }

    private void resetCapture() {
        // 一并清掉旋转、滑块和本地选择，窗口消失后不能沿用旧命中。
        selection = null;
        rotatingPlayer = false;
        rotatingInterior = false;
        sliding = false;
        slidingTake = false;
    }

    private ItemStack hovered(double x, double y) {
        if (simpleShown() && simple.frame(place()).contains(x, y)) {
            return simple.stackAt(place(), x, y);
        }
        if (layout().player().contains(x, y)) {
            String bag = player.pick(x, y);
            if (!bag.isEmpty()) {
                return volume.stack(bag);
            }
            int slot = player.slotAt(x, y);
            return slot < 0
                    ? ItemStack.EMPTY
                    : Minecraft.getInstance().player.getInventory().getItem(slot);
        }
        if (!active.isEmpty()
                && !minimized
                && interiors.containsKey(active)
                && viewport().contains(x, y)) {
            return volume.stack(interiors.get(active).itemAt(x, y));
        }
        return ItemStack.EMPTY;
    }

    private Rect viewport() {
        Rect area = layout().interior();
        int top = area.y() + StationLayout.HEADER_PIXELS + LayerRangeSlider.HEIGHT;
        return new Rect(
                area.x(),
                top,
                area.width(),
                Math.max(1, area.bottom() - top - TOOLTIP_OFFSET_PIXELS));
    }

    private static int color(String token) {
        return InventoryUiClient.runtime().color(token);
    }
}
