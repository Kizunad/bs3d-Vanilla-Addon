package dev.kizuna.bs3d.vanilla.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.kizuna.backpack3d.client.BagAnimation;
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
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.BagDestination;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.PlayerSlot;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.OpenSceneRequest;
import dev.kizuna.bs3d.vanilla.client.mixin.RecipeBookScreenAccess;
import dev.kizuna.inventoryui.client.InventoryUiClient;
import dev.kizuna.inventoryui.client.status.StatusLayout.Area;
import dev.kizuna.inventoryui.theme.ThemeTokens;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** 原版操作区两侧的玩家与背包场景；不重绘工作站槽位，也不接管配方按钮。 */
public final class StationPanel implements WornPreview.EquipmentActions {
    private static final int GAP_PIXELS = 4;
    private static final int BUTTON_PIXELS = 16;
    private static final int DRAG_THRESHOLD_SQUARED_PIXELS = 9;
    private static final int TOOLTIP_OFFSET_PIXELS = 8;
    private static final float PLAYER_BASELINE_RATIO = 0.84f;
    private static final float PLAYER_HEIGHT_RATIO = 0.36f;
    private static final float PLAYER_WIDTH_RATIO = 0.45f;
    private static final float NANOS_PER_SECOND = 1_000_000_000f;
    private static final int INFO_RADIUS_PIXELS = 7;
    private static final String LOCAL_CURSOR_DETAIL = "请先把光标上的物品放进槽位";
    private final AbstractContainerScreen<?> screen;
    private final StationHost host;
    private final VanillaClient addon;
    private final VolumeModule volume;
    private final WornPreview player;
    private final Map<String, BagAnimation> animations = new HashMap<>();
    private final Map<String, InteriorRenderer> interiors = new HashMap<>();
    private final Map<String, LayerRangeSlider> ranges = new HashMap<>();
    private String active = "";
    private boolean minimized;
    private boolean help;
    private boolean rotatingPlayer;
    private boolean rotatingInterior;
    private boolean sliding;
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

    public StationPanel(AbstractContainerScreen<?> screen) {
        this.screen = screen;
        host = (StationHost) screen;
        addon = VanillaClient.instance();
        volume = addon.volume();
        player = new WornPreview(volume, this);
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
        if (!active.isEmpty() && findContainer(active) != null) {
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
        if (!enabled()) {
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
        drawPlayer(context, layout.player(), mx, my);
        drawInterior(context, layout.interior(), mx, my);
        drawInfo(context, layout);
        player.drawDropTarget(context, Minecraft.getInstance().font, mx, my);
        drawFeedback(context, layout, mx, my);
        player.drawEquipmentMenu(context, new Rect(0, 0, screen.width, screen.height), mx, my);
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
        if (!addon.detail().isBlank()) {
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
        interior.draw(context, volume, container, viewport, mx, my, "", null, orientation);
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
                Component.literal(
                        "原版格子上的操作全照原版。\n"
                                + b + "+左键：原版格子、手里、身上的物品收进随身容器；内景物品取回背包。\n"
                                + b + "+R / " + b + "+T：转待放物品，加 Shift 反向。\n"
                                + "拖物品到人物、容器模型或内景格子放入；拖空白处转场景，滚轮缩放。\n"
                                + "右键人物：脱装备。ESC 关闭。"),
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
        var layout = layout();
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && x >= screen.width - BUTTON_PIXELS - StationLayout.MARGIN_PIXELS
                && y < StationLayout.HEADER_PIXELS) {
            help = !help;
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

    private boolean overVanillaFrame(double x, double y) {
        int left = host.stationLeft();
        int top = host.stationTop();
        return x >= left && x < left + host.stationWidth() && y >= top && y < top + host.stationHeight();
    }

    private void quickStore(Slot pressed) {
        // 按住打开背包键点原版格子：整格直接收进随身容器，由服务器自动寻位。
        orientation = 0;
        var source = DragTransfer.newBuilder().setSlot(menuSlot(pressed));
        submit(source.setBag(automatic(Volumes.CARRIED)));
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
            if (cursor.isEmpty()) {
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
            orientation = volume.state().getItemsList().stream()
                    .filter(value -> value.getId().equals(item))
                    .findFirst()
                    .orElseThrow()
                    .getOrientation();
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
        // 模型落点不提交切片和格位，服务端保留朝向搜索完整容量。
        return BagDestination.newBuilder()
                .setContainer(container)
                .setOrientation(orientation)
                .setAutoPlace(true /* autoPlace */)
                .build();
    }

    private BagDestination manual(double x, double y) {
        // 只有内景具体格位使用手动放置，合盖模型由 automatic 处理。
        if (active.isEmpty() || minimized || !viewport().contains(x, y)) {
            return null;
        }
        var interior = interiors.get(active);
        if (interior == null) {
            return null;
        }
        var cell = interior.cellAt(x, y);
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
        var target = manual(x, y);
        if (target != null) {
            submit(DragTransfer.newBuilder()
                    .setCursor(true /* cursor */)
                    .setBag(target));
        }
    }

    private void submit(DragTransfer.Builder transfer) {
        // 创造穿戴先经原版写槽，其余请求不预测修改光标；回执不再补客户端点击。
        if (localCursor()) {
            var request = transfer.build();
            if (request.hasCursor() && request.hasWorn()) {
                CreativeEquipment.wear(screen, request);
            } else {
                addon.reject(LOCAL_CURSOR_DETAIL);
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
        if (sliding) {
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
            addon.reject(LOCAL_CURSOR_DETAIL);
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
        return onInfo || inScene(x, y);
    }

    private boolean inScene(double x, double y) {
        var layout = layout();
        if (layout.player().contains(x, y)) {
            return true;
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
        var target = manual(x, y);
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
        if (event.key() == GLFW.GLFW_KEY_ESCAPE
                || Minecraft.getInstance().options.keyInventory.matches(event)) {
            resetCapture();
            return false;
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
        player.closeEquipmentMenu();
        resetCapture();
    }

    private void resetCapture() {
        // 一并清掉旋转、滑块和本地选择，窗口消失后不能沿用旧命中。
        selection = null;
        rotatingPlayer = false;
        rotatingInterior = false;
        sliding = false;
    }

    private ItemStack hovered(double x, double y) {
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
