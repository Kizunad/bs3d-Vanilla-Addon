package dev.kizuna.bs3d.vanilla.smoke;

import dev.kizuna.bs3d.vanilla.client.StationHost;
import dev.kizuna.bs3d.vanilla.client.VanillaClient;
import dev.kizuna.inventoryui.client.InventoryUiClient;
import dev.kizuna.inventoryui.workspace.UiVersion;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.glfw.GLFW;

/**
 * 容器界面手势探针：单机世界里依次打开 E 背包（新版、旧版）、箱子、工作台，
 * 用 XTest 往 Xvfb 注入真鼠标键盘做每一个原版手势，按原版应有的结果和物品总数守恒判对错。
 * 不在第一处失败停下，全部跑完写 input-report.txt；全部通过才写 vanilla-ok.txt。
 * 只在 -Dvanilla.smoke.probe=input 时启用，这时常规冒烟不跑。
 */
public final class InputProbe implements ClientModInitializer {
    static final String PROPERTY = "vanilla.smoke.probe";
    private static final String WORLD = "input-probe";
    private static final long TIMEOUT_MILLIS = 600_000;
    private static final int SETTLE_TICKS = 20;
    private static final int RESULT_TICKS = 12;
    private static final int KEY_1 = 0x31;
    private static final int KEY_E = 0x65;
    private static final int KEY_F = 0x66;
    private static final int KEY_Q = 0x71;
    private static final int KEY_B = 0x62;
    private static final int HOTBAR = 0;
    private static final int MAIN = 9;
    private static final int OFFHAND = 40;

    /** 打开哪一种界面。 */
    enum Page { E_MODERN, E_CLASSIC, CHEST, CRAFTING, CREATIVE, VOLUME, E_MODERN_WIN, E_CLASSIC_WIN,
        BARREL, SHULKER, DOUBLE_CHEST;

        /** 方块容器页：箱子、木桶、潜影盒、大箱子。丢物手势（loss_）只在这几页跑。 */
        boolean box() {
            return this == CHEST || this == BARREL || this == SHULKER || this == DOUBLE_CHEST;
        }

        /** 打开时要摆方块、开服务器菜单的页（方块容器和工作台）。 */
        boolean block() {
            return box() || this == CRAFTING;
        }
    }

    /** 先开着 3D 背包的工作台窗口再按 E：E 页挂上窗口层时这个窗口拿到键盘焦点。只跑窗口手势。 */
    private static final java.util.Set<String> WINDOW_GESTURES = java.util.Set.of(
            "window_number_key", "window_shift", "window_e_closes");
    private static final String BS3D_FEATURE = "bs3d:open";
    /** 新版 E 背包左侧入口栏的「外观」格；拿它的位置看整列挪到哪了。 */
    private static final String APPEARANCE = "kiui:appearance";
    private static final int RAIL_DX = 300;
    private static final int RAIL_DY = 120;
    private static final int BIG_GUI_SCALE = 4;
    private static dev.kizuna.inventoryui.window.UiWindowManager.Rect railBefore;
    private static dev.kizuna.inventoryui.window.UiWindowManager.Rect railAfter;
    private static String railScaled;
    private static int savedGuiScale;

    /** 创造页的光标只在客户端、可以凭空复制，只跑这些手势；3D 背包界面没有原版格子，只跑场景手势。 */
    private static final java.util.Set<String> CREATIVE_GESTURES = java.util.Set.of(
            "shift_left", "click_place", "click_swap", "double_click", "left_drag_spread", "number_key",
            "scene_click_cursor", "open_key_click", "scene_shift_hand", "scene_openkey_hand");
    private static final java.util.Set<String> VOLUME_GESTURES = java.util.Set.of("scene_shift_hand", "scene_openkey_hand");

    /** 一个手势：摆好物品、做动作、判结果。check 返回 null 表示对，否则是哪里不对。 */
    record Gesture(String name, Consumer<Setup> setup, Consumer<Actions> actions, Function<Result, String> check) {}

    private final Deque<Step> steps = new ArrayDeque<>();
    private final List<String> report = new ArrayList<>();
    private XInput input;
    private long started;
    private boolean connected;
    private boolean failed;
    private int wait;

    @FunctionalInterface
    private interface Step {
        /** 返回 true 表示这一步做完了。 */
        boolean run(Minecraft client);
    }

    @Override
    public void onInitializeClient() {
        if (!"input".equals(System.getProperty(PROPERTY))) {
            return;
        }
        fillOpenedContainers();
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft client) {
        if (started == 0) {
            started = System.currentTimeMillis();
        }
        if (System.currentTimeMillis() - started > TIMEOUT_MILLIS) {
            throw new IllegalStateException("探针超时，剩 " + steps.size() + " 步");
        }
        if (client.gui.screen() instanceof AccessibilityOnboardingScreen) {
            client.gui.setScreen(new TitleScreen());
        }
        if (!connected) {
            if (client.gui.screen() instanceof TitleScreen && client.gui.overlay() == null) {
                connected = true;
                createWorld(client);
            }
            return;
        }
        var addon = VanillaClient.instance();
        if (client.player == null || addon == null || !addon.volume().ready()) {
            return;
        }
        if (input == null) {
            input = new XInput();
            var window = client.getWindow();
            SmokeRecorder.start("input-probe", window.getScreenWidth(), window.getScreenHeight());
            plan();
        }
        client.gui.toastManager().clear();
        if (wait > 0) {
            wait--;
            return;
        }
        while (!steps.isEmpty()) {
            if (!steps.peekFirst().run(client)) {
                return;
            }
            steps.removeFirst();
            if (wait > 0) {
                return;
            }
        }
    }

    private void createWorld(Minecraft client) {
        var info = new LevelSettings(WORLD, GameType.SURVIVAL,
                new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false),
                true /* allowCommands */, WorldDataConfiguration.DEFAULT);
        client.createWorldOpenFlows().createFreshLevel(WORLD, info, new WorldOptions(1L, false, false),
                registry -> registry.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                        .value().createWorldDimensions(),
                new TitleScreen());
    }

    // ---------------------------------------------------------------- 计划

    private void plan() {
        // 这里的手势都是对着两侧三维场景做的：先把背包视图定成三维，B 开独立三维页，容器页右侧画三维内景。
        VanillaClient.instance().volume().bagView(dev.kizuna.backpack3d.client.BagView.VOLUME);
        var pages = pages();
        var only = System.getProperty("vanilla.smoke.gestures", "");
        for (var page : pages) {
            for (var gesture : gestures()) {
                if (!only.isEmpty() && !List.of(only.split(",")).contains(gesture.name())) {
                    continue;
                }
                if (gesture.name().startsWith("rail_") && page != Page.E_MODERN
                        || gesture.name().startsWith("loss_") && !page.box()) {
                    continue;
                }
                boolean windowPage = page == Page.E_MODERN_WIN || page == Page.E_CLASSIC_WIN;
                if (windowPage != WINDOW_GESTURES.contains(gesture.name())) {
                    continue;
                }
                if (page == Page.CREATIVE && !CREATIVE_GESTURES.contains(gesture.name())
                        || page == Page.VOLUME && !VOLUME_GESTURES.contains(gesture.name())) {
                    continue;
                }
                schedule(page, gesture);
            }
        }
        steps.add(client -> {
            finish(client);
            return true;
        });
    }

    private static List<Page> pages() {
        var names = System.getProperty("vanilla.smoke.pages", "E_MODERN,E_CLASSIC,CHEST,CRAFTING,CREATIVE,VOLUME,E_MODERN_WIN,E_CLASSIC_WIN,BARREL,SHULKER,DOUBLE_CHEST");
        var pages = new ArrayList<Page>();
        for (var name : names.split(",")) {
            pages.add(Page.valueOf(name));
        }
        return pages;
    }

    private void schedule(Page page, Gesture gesture) {
        var label = page + " " + gesture.name();
        var before = new Snapshot[1];
        var setup = new Setup();
        gesture.setup().accept(setup);
        steps.add(client -> {
            System.out.println("INPUT_PROBE begin " + label);
            SmokeRecorder.mark(label);
            if (client.gui.screen() != null) {
                client.player.closeContainer();
            }
            return true;
        });
        steps.add(waitTicks(4));
        steps.add(client -> {
            server(client, player -> setup.apply(player, page));
            return true;
        });
        steps.add(waitTicks(4));
        if (setup.freshBag) {
            // 等客户端收到换囊后的快照：只剩那一个空囊。否则手势落在旧快照上，客户端以为囊里放不下。
            steps.add(client -> {
                var volume = VanillaClient.instance().volume();
                return volume.state().getItemsList().stream()
                        .filter(item -> !volume.stack(item.getId()).isEmpty()).count() == 1;
            });
        }
        steps.add(client -> {
            open(client, page);
            return true;
        });
        int[] settle = {0};
        steps.add(client -> {
            if (!pageReady(client, page)) {
                settle[0] = 0;
                return false;
            }
            return ++settle[0] >= SETTLE_TICKS;
        });
        steps.add(client -> {
            before[0] = snapshot(client);
            return true;
        });
        var actions = new Actions();
        gesture.actions().accept(actions);
        // 录像时动作前后各停一会儿，看得清前后的格子。
        steps.add(waitTicks(SmokeRecorder.stepTicks()));
        steps.addAll(actions.out);
        steps.add(waitTicks(SmokeRecorder.stepTicks() * 2));
        steps.add(waitTicks(RESULT_TICKS));
        steps.add(client -> !VanillaClient.instance().busy());
        // 客户端显示和服务器真实内容要一致：不一致时最多再等 40 tick（漏斗每 8 tick 送一个，中间总有对得上的时候）。
        String[] desync = {null};
        int[] tries = {0};
        steps.add(client -> {
            desync[0] = desync(client);
            if (desync[0] == null || ++tries[0] >= 40) {
                return true;
            }
            wait = 1;
            return false;
        });
        steps.add(client -> {
            var after = snapshot(client);
            String problem = conservation(before[0], after);
            if (problem == null && desync[0] != null) {
                problem = "客户端显示和服务器不一致：" + desync[0] + "；后 " + after;
            }
            if (problem == null) {
                problem = gesture.check().apply(new Result(before[0], after, client));
            }
            String line = (problem == null ? "PASS " : "FAIL ") + label + (problem == null ? "" : " — " + problem);
            report.add(line);
            System.out.println("INPUT_PROBE " + line);
            if (problem != null) {
                failed = true;
                shot(client, (page + "-" + gesture.name()).toLowerCase() + ".png");
            }
            // 光标上留着东西会带进下一个手势：放回服务器的玩家背包外清掉。
            server(client, player -> player.containerMenu.setCarried(ItemStack.EMPTY));
            return true;
        });
    }

    private Step waitTicks(int ticks) {
        return client -> {
            wait = ticks;
            return true;
        };
    }

    private void open(Minecraft client, Page page) {
        switch (page) {
            case E_MODERN, E_CLASSIC, CREATIVE, E_MODERN_WIN, E_CLASSIC_WIN -> {
                var runtime = InventoryUiClient.runtime();
                if (page != Page.CREATIVE) {
                    boolean modern = page == Page.E_MODERN || page == Page.E_MODERN_WIN;
                    runtime.uiVersion(modern ? UiVersion.MODERN : UiVersion.CLASSIC);
                }
                boolean windowOpen = runtime.workspace().windowBar().stream()
                        .anyMatch(state -> state.key().windowType().equals(bs3dWindowType()));
                if ((page == Page.E_MODERN_WIN || page == Page.E_CLASSIC_WIN) && !windowOpen) {
                    // 窗口缺省很大，会把主背包格全盖住：收小并推到屏幕右边，留出原版格子给手势用。
                    var state = runtime.open(BS3D_FEATURE, null);
                    var windows = runtime.workspace().windows();
                    windows.settleAt(state.key(), new dev.kizuna.inventoryui.window.UiWindowManager.Rect(10_000, 0, 160, 110));
                }
                pointAtCenter(client);
                input.tap(KEY_E);
            }
            case VOLUME -> {
                pointAtCenter(client);
                input.tap(KEY_B);
            }
            case CHEST, CRAFTING, BARREL, SHULKER, DOUBLE_CHEST -> server(client, player -> {
                var pos = player.blockPosition().east(2);
                var level = player.level();
                // 上一个手势的方块（容器、大箱子另一半、漏斗）先清空再拆，拆的时候不掉东西（掉的会被玩家捡回背包，混进下一个手势）。
                for (var spot : List.of(pos, pos.east(), pos.above())) {
                    if (level.getBlockEntity(spot) instanceof Container old) {
                        old.clearContent();
                    }
                    level.setBlockAndUpdate(spot, Blocks.AIR.defaultBlockState());
                }
                var chest = Blocks.CHEST.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH);
                switch (page) {
                    case CHEST -> level.setBlockAndUpdate(pos, chest);
                    case BARREL -> level.setBlockAndUpdate(pos, Blocks.BARREL.defaultBlockState());
                    case SHULKER -> level.setBlockAndUpdate(pos, Blocks.SHULKER_BOX.defaultBlockState());
                    case DOUBLE_CHEST -> {
                        // 朝北的大箱子：左半在 pos，右半在东边一格。
                        var type = net.minecraft.world.level.block.ChestBlock.TYPE;
                        level.setBlockAndUpdate(pos, chest.setValue(type,
                                net.minecraft.world.level.block.state.properties.ChestType.LEFT));
                        level.setBlockAndUpdate(pos.east(), chest.setValue(type,
                                net.minecraft.world.level.block.state.properties.ChestType.RIGHT));
                    }
                    default -> level.setBlockAndUpdate(pos, Blocks.CRAFTING_TABLE.defaultBlockState());
                }
                if (!pendingHopper.isEmpty()) {
                    // 漏斗压在容器上头往下送；拿物品的同时容器在被改。
                    level.setBlockAndUpdate(pos.above(), Blocks.HOPPER.defaultBlockState());
                    if (level.getBlockEntity(pos.above()) instanceof Container hopper) {
                        hopper.setItem(0, pendingHopper.copy());
                    }
                    pendingHopper = ItemStack.EMPTY;
                }
                player.openMenu(level.getBlockState(pos).getMenuProvider(level, pos));
            });
        }
    }

    private void pointAtCenter(Minecraft client) {
        var window = client.getWindow();
        int[] x = new int[1];
        int[] y = new int[1];
        GLFW.glfwGetWindowPos(window.handle(), x, y);
        input.move(x[0] + window.getScreenWidth() / 2, y[0] + window.getScreenHeight() / 2);
    }

    private static boolean pageReady(Minecraft client, Page page) {
        var screen = client.gui.screen();
        if (page == Page.VOLUME) {
            return screen instanceof dev.kizuna.backpack3d.client.VolumeScreen;
        }
        if (page == Page.CREATIVE && screen instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen creative
                && !creative.isInventoryOpen()) {
            // 创造页打开在上次的页签上：换到「物品栏」页签（原版私有方法，夹具里反射调用）。
            selectInventoryTab(creative);
            return false;
        }
        boolean kind = switch (page) {
            case VOLUME -> false;
            case CREATIVE -> screen instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
            case E_MODERN, E_CLASSIC, E_MODERN_WIN, E_CLASSIC_WIN -> screen instanceof InventoryScreen;
            case CHEST, BARREL -> screen instanceof ContainerScreen chest && chest.getMenu().getRowCount() == 3;
            case DOUBLE_CHEST -> screen instanceof ContainerScreen chest && chest.getMenu().getRowCount() == 6;
            case SHULKER -> screen instanceof net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen;
            case CRAFTING -> screen instanceof CraftingScreen;
        };
        if (!kind) {
            return false;
        }
        var handled = (AbstractContainerScreen<?>) screen;
        var panel = ((StationHost) handled).stationPanel();
        return VanillaClient.instance().ready(handled) && panel != null && panel.enabled();
    }

    private static String bs3dWindowType() {
        return InventoryUiClient.runtime().catalog().features().get(BS3D_FEATURE).windowType();
    }

    private static void selectInventoryTab(net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen screen) {
        try {
            var tab = BuiltInRegistries.CREATIVE_MODE_TAB.getValueOrThrow(
                    net.minecraft.world.item.CreativeModeTabs.INVENTORY);
            var method = net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen.class
                    .getDeclaredMethod("selectTab", net.minecraft.world.item.CreativeModeTab.class);
            method.setAccessible(true);
            method.invoke(screen, tab);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void finish(Minecraft client) {
        SmokeRecorder.stop();
        try {
            var directory = client.gameDirectory.toPath();
            Files.write(directory.resolve("input-report.txt"), report);
            if (!failed) {
                Files.writeString(directory.resolve("vanilla-ok.txt"), "input probe: " + report.size() + " gestures passed");
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        client.stop();
    }

    private static void shot(Minecraft client, String name) {
        Screenshot.grab(client.gameDirectory, name, client.gameRenderer.mainRenderTarget(), 1, message -> {});
    }

    private static void server(Minecraft client, Consumer<ServerPlayer> work) {
        var server = client.getSingleplayerServer();
        server.submit(() -> work.accept(server.getPlayerList().getPlayer(client.player.getUUID()))).join();
    }

    // ---------------------------------------------------------------- 摆放与快照

    /** 一个手势开始前玩家背包和打开的容器里放什么；没写的格子清空。 */
    static final class Setup {
        private final Map<Integer, ItemStack> inventory = new TreeMap<>();
        private final Map<Integer, ItemStack> container = new TreeMap<>();
        private GameType mode = GameType.SURVIVAL;
        private boolean freshBag;
        private ItemStack hopper = ItemStack.EMPTY;

        /** 容器上头放一个漏斗，里面装这些，手势进行时一直往容器里送。 */
        Setup hopper(Item item, int count) {
            hopper = new ItemStack(item, count);
            return this;
        }

        /** 换上一个空的腰挂灵草囊：存进随身容器的手势多跑几页也不会因为装满被拒。 */
        Setup freshBag() {
            freshBag = true;
            return this;
        }

        Setup inv(int slot, Item item, int count) {
            inventory.put(slot, new ItemStack(item, count));
            return this;
        }

        Setup box(int slot, Item item, int count) {
            container.put(slot, new ItemStack(item, count));
            return this;
        }

        void apply(ServerPlayer player, Page page) {
            player.setGameMode(page == Page.CREATIVE ? GameType.CREATIVE : mode);
            player.containerMenu.setCarried(ItemStack.EMPTY);
            var inv = player.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                inv.setItem(i, inventory.getOrDefault(i, ItemStack.EMPTY).copy());
            }
            for (var entity : player.level().getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(32))) {
                entity.discard();
            }
            if (freshBag) {
                emptyPouch(player);
            }
            pendingContainer = page.block() ? container : Map.of();
            pendingHopper = hopper;
            player.inventoryMenu.broadcastFullState();
        }
    }

    private static void emptyPouch(ServerPlayer player) {
        // 和 VanillaFixture 首次进入时一样经 bs3d 的账户事务提交；修订号变了，服务器会把新快照推给客户端。
        var account = new dev.kizuna.backpack3d.server.PlayerAccount(player);
        var pouch = dev.kizuna.backpack3d.item.ContainerItems.create(
                net.minecraft.resources.Identifier.fromNamespaceAndPath("bs3d", "herb_pouch"));
        var worn = dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.WornContainer.newBuilder()
                .setMount(dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Mount.WAIST_RIGHT_FRONT)
                .setStackNbt(dev.kizuna.backpack3d.protocol.StackCodec.encode(pouch, player.registryAccess()))
                .build();
        var data = account.data().toBuilder()
                .setRevision(account.data().getRevision() + 1)
                .clearWorn()
                .addWorn(worn)
                .build();
        try {
            account.commit(data, account.inventory());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** 箱子在打开以后才有：打开那一刻按这里摆。 */
    private static Map<Integer, ItemStack> pendingContainer = Map.of();
    private static ItemStack pendingHopper = ItemStack.EMPTY;

    /** 某一刻玩家能碰到的所有物品：背包、光标、打开的容器（不含合成结果格）、身边地上、随身 3D 容器里。 */
    record Snapshot(Map<Integer, ItemStack> inventory, ItemStack carried, Map<Integer, ItemStack> container,
                    Map<String, Integer> ground, Map<String, Integer> bags, Map<String, Integer> totals) {
        int count(Item item, int slot) {
            var stack = inventory.getOrDefault(slot, ItemStack.EMPTY);
            return stack.is(item) ? stack.getCount() : 0;
        }

        int boxCount(Item item, int slot) {
            var stack = container.getOrDefault(slot, ItemStack.EMPTY);
            return stack.is(item) ? stack.getCount() : 0;
        }

        int inMain(Item item) {
            int sum = 0;
            for (int slot = MAIN; slot < 36; slot++) {
                sum += count(item, slot);
            }
            return sum;
        }

        int inBox(Item item) {
            int sum = 0;
            for (var stack : container.values()) {
                if (stack.is(item)) {
                    sum += stack.getCount();
                }
            }
            return sum;
        }

        int onGround(Item item) {
            return ground.getOrDefault(id(item), 0);
        }

        int inBags(Item item) {
            return bags.getOrDefault(id(item), 0);
        }

        @Override
        public String toString() {
            var text = new StringBuilder("背包{");
            inventory.forEach((slot, stack) -> {
                if (!stack.isEmpty()) {
                    text.append(slot).append('=').append(describe(stack)).append(' ');
                }
            });
            text.append("} 光标=").append(describe(carried)).append(" 容器{");
            container.forEach((slot, stack) -> {
                if (!stack.isEmpty()) {
                    text.append(slot).append('=').append(describe(stack)).append(' ');
                }
            });
            return text.append("} 地上=").append(ground).append(" 随身容器=").append(bags).toString();
        }
    }

    private static Snapshot snapshot(Minecraft client) {
        // 背包和容器读服务器（权威）；随身 3D 容器读客户端已同步的快照。
        var holder = new Snapshot[1];
        var bags = new TreeMap<String, Integer>();
        var clientCarried = client.player.containerMenu.getCarried().copy();
        var volume = VanillaClient.instance().volume();
        for (var item : volume.state().getItemsList()) {
            var stack = volume.stack(item.getId());
            if (!stack.isEmpty()) {
                bags.merge(id(stack.getItem()), stack.getCount(), Integer::sum);
            }
        }
        server(client, player -> {
            var inventory = new TreeMap<Integer, ItemStack>();
            var inv = player.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                inventory.put(i, inv.getItem(i).copy());
            }
            var container = new TreeMap<Integer, ItemStack>();
            var loose = new ArrayList<ItemStack>();
            for (Slot slot : player.containerMenu.slots) {
                if (slot.container != inv && !(slot instanceof ResultSlot)) {
                    container.put(slot.getContainerSlot(), slot.getItem().copy());
                    // 方块容器（含大箱子两半）下面按方块实体整个数，这里只数不属于方块的（合成格）。
                    if (!(slot.container instanceof net.minecraft.world.level.block.entity.BlockEntity)
                            && !(slot.container instanceof net.minecraft.world.CompoundContainer)) {
                        loose.add(slot.getItem().copy());
                    }
                }
            }
            // 附近所有方块容器（打开的箱子、大箱子另一半、往里送东西的漏斗）都算进总数。
            var blocks = new ArrayList<ItemStack>();
            var origin = player.blockPosition();
            for (var spot : BlockPos.betweenClosed(origin.offset(-4, -2, -4), origin.offset(4, 3, 4))) {
                if (player.level().getBlockEntity(spot) instanceof Container block) {
                    for (int i = 0; i < block.getContainerSize(); i++) {
                        blocks.add(block.getItem(i).copy());
                    }
                }
            }
            var ground = new TreeMap<String, Integer>();
            for (var entity : player.level().getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(32))) {
                ground.merge(id(entity.getItem().getItem()), entity.getItem().getCount(), Integer::sum);
            }
            var carried = player.containerMenu.getCarried().copy();
            if (player.isCreative()) {
                // 创造页的光标只在客户端。
                carried = clientCarried;
            }
            var totals = new TreeMap<String, Integer>();
            inventory.values().forEach(stack -> add(totals, stack));
            loose.forEach(stack -> add(totals, stack));
            blocks.forEach(stack -> add(totals, stack));
            add(totals, carried);
            ground.forEach((key, value) -> totals.merge(key, value, Integer::sum));
            bags.forEach((key, value) -> totals.merge(key, value, Integer::sum));
            holder[0] = new Snapshot(inventory, carried, container, ground, bags, totals);
        });
        return holder[0];
    }

    /** 客户端界面上每一格、光标和服务器同一个菜单对不对得上；对得上返回 null。创造页的光标只在客户端，不比光标。 */
    private static String desync(Minecraft client) {
        var shown = client.player.containerMenu;
        var lines = new ArrayList<String>();
        server(client, player -> {
            var real = player.containerMenu;
            if (real.containerId != shown.containerId || real.slots.size() != shown.slots.size()) {
                return;
            }
            for (int i = 0; i < real.slots.size(); i++) {
                var a = shown.slots.get(i).getItem();
                var b = real.slots.get(i).getItem();
                if (!ItemStack.matches(a, b)) {
                    lines.add("槽 " + i + " 显示 " + a + " 实际 " + b);
                }
            }
            if (!player.isCreative() && !ItemStack.matches(shown.getCarried(), real.getCarried())) {
                lines.add("光标 显示 " + shown.getCarried() + " 实际 " + real.getCarried());
            }
        });
        return lines.isEmpty() ? null : String.join("，", lines);
    }

    private static void add(Map<String, Integer> totals, ItemStack stack) {
        if (!stack.isEmpty()) {
            totals.merge(id(stack.getItem()), stack.getCount(), Integer::sum);
        }
    }

    private static String conservation(Snapshot before, Snapshot after) {
        // 去掉随身容器本身（它是物品也是容器，穿戴时不在背包格里），其余按物品种类逐个比。
        if (!before.totals().equals(after.totals())) {
            return "物品总数变了：前 " + before.totals() + " 后 " + after.totals() + "；后 " + after;
        }
        return null;
    }

    static String id(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    static String describe(ItemStack stack) {
        return stack.isEmpty() ? "空" : BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath() + "×" + stack.getCount();
    }

    record Result(Snapshot before, Snapshot after, Minecraft client) {}

    // ---------------------------------------------------------------- 输入

    /**
     * 在当前界面上按玩家背包槽号或容器槽号做真实输入。每个动作排成一步，执行时才找界面和槽位；
     * 指针移过去以后等一帧，让界面画一次、记下悬停格（原版按键读的就是它），和真人先移后按一样。
     */
    final class Actions {
        final List<Step> out = new ArrayList<>();

        /** 指针移到玩家背包第 slot 格（0–8 快捷栏，9–35 主背包，40 副手）的中心。 */
        Actions hover(int slot) {
            out.add(client -> at(client, find(client, slot, true)));
            return pause(60);
        }

        /** 指针移到第一个没被窗口层盖住的主背包格（从 9 往后找）。 */
        Actions hoverFree() {
            out.add(client -> {
                var screen = (AbstractContainerScreen<?>) client.gui.screen();
                var host = (StationHost) screen;
                for (int index = MAIN; index < 36; index++) {
                    var slot = find(client, index, true);
                    double x = host.stationLeft() + slot.x + 8;
                    double y = host.stationTop() + slot.y + 8;
                    if (!dev.kizuna.inventoryui.client.BackpackWindows.blocksPointer(screen, x, y)) {
                        return at(client, slot);
                    }
                }
                throw new IllegalStateException("主背包格全被窗口盖住了");
            });
            return pause(60);
        }

        /** 指针移到打开的容器（箱子、合成格）第 slot 格的中心。 */
        Actions hoverBox(int slot) {
            out.add(client -> at(client, find(client, slot, false)));
            return pause(60);
        }

        /** 指针直接移到容器格，不停：接着的点击和移动落在同一帧里，比任何手速都快。 */
        Actions jumpBox(int slot) {
            out.add(client -> at(client, find(client, slot, false)));
            return this;
        }

        /** 等到下一个客户端 tick（约 50 毫秒）。 */
        Actions tick() {
            boolean[] waited = {false};
            out.add(client -> {
                if (!waited[0]) {
                    waited[0] = true;
                    return false;
                }
                return true;
            });
            return this;
        }

        private Slot find(Minecraft client, int index, boolean player) {
            var screen = (AbstractContainerScreen<?>) client.gui.screen();
            var inventory = client.player.getInventory();
            if (player && screen instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen) {
                // 创造页「物品栏」页签的槽是包装槽，槽号等于玩家背包菜单（InventoryMenu）里的序号，不是背包格号。
                int menuIndex = index < MAIN ? 36 + index : index == 40 ? 45 : index >= 36 ? 8 - (index - 36) : index;
                for (Slot slot : screen.getMenu().slots) {
                    // 包装槽的构造参数（Slot.slot）就是这个序号；Slot.index 没经 addSlot，不能用。
                    if (slot.getContainerSlot() == menuIndex && slot.container == inventory) {
                        return slot;
                    }
                }
            }
            for (Slot slot : screen.getMenu().slots) {
                if ((slot.container == inventory) == player && slot.getContainerSlot() == index
                        && !(slot instanceof ResultSlot)) {
                    return slot;
                }
            }
            throw new IllegalStateException("界面上没有槽 " + index + (player ? "（玩家）" : "（容器）"));
        }

        private boolean at(Minecraft client, Slot slot) {
            var host = (StationHost) client.gui.screen();
            double guiX = host.stationLeft() + slot.x + 8;
            double guiY = host.stationTop() + slot.y + 8;
            var window = client.getWindow();
            int[] x = new int[1];
            int[] y = new int[1];
            GLFW.glfwGetWindowPos(window.handle(), x, y);
            int scale = window.getGuiScale();
            input.move(x[0] + (int) Math.round(guiX * scale), y[0] + (int) Math.round(guiY * scale));
            return true;
        }

        private Actions now(Runnable action) {
            out.add(client -> {
                action.run();
                return true;
            });
            return this;
        }

        /** 指针在当前位置挪一个像素：按着键时原版据此把起点那一格算进拖动分堆，和真人手抖一样。 */
        Actions nudge() {
            out.add(client -> {
                double[] x = new double[1];
                double[] y = new double[1];
                GLFW.glfwGetCursorPos(client.getWindow().handle(), x, y);
                int[] wx = new int[1];
                int[] wy = new int[1];
                GLFW.glfwGetWindowPos(client.getWindow().handle(), wx, wy);
                input.move(wx[0] + (int) x[0] + 1, wy[0] + (int) y[0] + 1);
                return true;
            });
            return pause(60);
        }

        /** 指针移到场景里的一点（GUI 坐标），由 finder 在执行时按当前界面算。 */
        Actions point(Function<Minecraft, double[]> finder) {
            out.add(client -> {
                var gui = finder.apply(client);
                var window = client.getWindow();
                int[] x = new int[1];
                int[] y = new int[1];
                GLFW.glfwGetWindowPos(window.handle(), x, y);
                int scale = window.getGuiScale();
                input.move(x[0] + (int) Math.round(gui[0] * scale), y[0] + (int) Math.round(gui[1] * scale));
                return true;
            });
            return pause(60);
        }

        Actions click(int button) {
            return now(() -> input.click(button));
        }

        Actions press(int button) {
            return now(() -> input.button(button, true));
        }

        Actions release(int button) {
            return now(() -> input.button(button, false));
        }

        Actions hold(int keysym) {
            return now(() -> input.key(keysym, true));
        }

        Actions let(int keysym) {
            return now(() -> input.key(keysym, false));
        }

        Actions tap(int keysym) {
            return now(() -> input.tap(keysym));
        }

        /** 在客户端线程上做一件事（读界面状态、改 GUI 缩放）。 */
        Actions run(Consumer<Minecraft> action) {
            out.add(client -> {
                action.accept(client);
                return true;
            });
            return this;
        }

        /** 等这么多毫秒（至少跨一帧，GLFW 每帧取一次事件）再做下一个动作。 */
        Actions pause(long millis) {
            long[] end = {0};
            out.add(client -> {
                if (end[0] == 0) {
                    end[0] = System.currentTimeMillis() + millis;
                    return false;
                }
                return System.currentTimeMillis() >= end[0];
            });
            return this;
        }
    }

    // ---------------------------------------------------------------- 手势

    private List<Gesture> gestures() {
        var g = new ArrayList<Gesture>();
        var stone = Items.COBBLESTONE;
        var dirt = Items.DIRT;
        // 1. Shift+左键：快捷栏一组挪到另一边（E：主背包；箱子：箱子；工作台：主背包）。
        g.add(new Gesture("shift_left", s -> s.inv(HOTBAR, stone, 10),
                a -> a.hover(HOTBAR).hold(XInput.SHIFT).click(XInput.LEFT).let(XInput.SHIFT),
                r -> quickMoved(r, stone, 10)));
        // 2. Shift+右键：原版也是快速移动。
        g.add(new Gesture("shift_right", s -> s.inv(HOTBAR, stone, 10),
                a -> a.hover(HOTBAR).hold(XInput.SHIFT).click(XInput.RIGHT).let(XInput.SHIFT),
                r -> quickMoved(r, stone, 10)));
        // 3. 普通点起、点放，然后马上 Shift+左键另一组：两下都要生效。
        g.add(new Gesture("place_then_shift", s -> s.inv(HOTBAR, stone, 10).inv(1, dirt, 5),
                a -> a.hover(HOTBAR).click(XInput.LEFT).hover(MAIN + 4).click(XInput.LEFT)
                        .hover(1).hold(XInput.SHIFT).click(XInput.LEFT).let(XInput.SHIFT),
                r -> first(expect(r.after().count(stone, MAIN + 4) == 10, "点放没放进目标格", r),
                        expect(r.after().count(dirt, 1) == 0, "点放之后紧跟的 Shift+左键没挪走泥土", r))));
        // 4. 普通点起再点放（基线）。
        g.add(new Gesture("click_place", s -> s.inv(HOTBAR, stone, 10),
                a -> a.hover(HOTBAR).click(XInput.LEFT).hover(MAIN + 4).click(XInput.LEFT),
                r -> expect(r.after().count(stone, MAIN + 4) == 10 && r.after().carried().isEmpty(),
                        "点起点放结果不对", r)));
        // 5. 双击收集同类。
        g.add(new Gesture("double_click", s -> s.inv(MAIN, stone, 10).inv(MAIN + 1, stone, 10).inv(MAIN + 2, stone, 10),
                a -> a.hover(MAIN).click(XInput.LEFT).click(XInput.LEFT),
                r -> expect(r.after().carried().is(stone) && r.after().carried().getCount() == 30,
                        "双击没把三组收到光标上", r)));
        // 6. 左键拖分堆：光标 9 个拖过三格，每格 3 个。
        g.add(new Gesture("left_drag_spread", s -> s.inv(HOTBAR, stone, 9),
                a -> a.hover(HOTBAR).click(XInput.LEFT).pause(100)
                        .hover(MAIN).press(XInput.LEFT).nudge().hover(MAIN + 1).pause(60).hover(MAIN + 2).pause(60)
                        .release(XInput.LEFT),
                r -> expect(r.after().count(stone, MAIN) == 3 && r.after().count(stone, MAIN + 1) == 3
                        && r.after().count(stone, MAIN + 2) == 3, "左键拖没有平分到三格", r)));
        // 7. 右键拖：每格 1 个，光标剩 6。
        g.add(new Gesture("right_drag_spread", s -> s.inv(HOTBAR, stone, 9),
                a -> a.hover(HOTBAR).click(XInput.LEFT).pause(100)
                        .hover(MAIN).press(XInput.RIGHT).nudge().hover(MAIN + 1).pause(60).hover(MAIN + 2).pause(60)
                        .release(XInput.RIGHT),
                r -> expect(r.after().count(stone, MAIN) == 1 && r.after().count(stone, MAIN + 1) == 1
                        && r.after().count(stone, MAIN + 2) == 1 && r.after().carried().getCount() == 6,
                        "右键拖没有每格放一个", r)));
        // 8. 按住 Shift 拖：按下那一格快速移动，拖过的格子不动。
        g.add(new Gesture("shift_drag", s -> s.inv(HOTBAR, stone, 10).inv(1, dirt, 5),
                a -> a.hover(HOTBAR).hold(XInput.SHIFT).press(XInput.LEFT).pause(60).hover(1).pause(60)
                        .release(XInput.LEFT).let(XInput.SHIFT),
                r -> first(quickMoved(r, stone, 10), expect(r.after().count(dirt, 1) == 5, "拖过的泥土被动了", r))));
        // 9. Ctrl+左键：原版没有特别含义，等于点起。
        g.add(new Gesture("ctrl_left", s -> s.inv(MAIN, stone, 10),
                a -> a.hover(MAIN).hold(XInput.CONTROL).click(XInput.LEFT).let(XInput.CONTROL),
                r -> expect(r.after().carried().is(stone) && r.after().carried().getCount() == 10,
                        "Ctrl+左键没有点起", r)));
        // 10. 数字键 1：指着的格子和快捷栏第一格互换。
        g.add(new Gesture("number_key", s -> s.inv(MAIN, stone, 10).inv(HOTBAR, dirt, 5),
                a -> a.hover(MAIN).tap(KEY_1),
                r -> expect(r.after().count(stone, HOTBAR) == 10 && r.after().count(dirt, MAIN) == 5,
                        "数字键没换到快捷栏", r)));
        // 11. F：指着的格子和副手互换。
        g.add(new Gesture("swap_offhand", s -> s.inv(MAIN, stone, 10),
                a -> a.hover(MAIN).tap(KEY_F),
                r -> expect(r.after().count(stone, OFFHAND) == 10, "F 没换到副手", r)));
        // 12. Q 丢一个。
        g.add(new Gesture("drop_one", s -> s.inv(MAIN, stone, 10),
                a -> a.hover(MAIN).tap(KEY_Q),
                r -> expect(r.after().count(stone, MAIN) == 9 && r.after().onGround(stone) == 1, "Q 没丢出一个", r)));
        // 13. Ctrl+Q 丢一组。
        g.add(new Gesture("drop_stack", s -> s.inv(MAIN, stone, 10),
                a -> a.hover(MAIN).hold(XInput.CONTROL).tap(KEY_Q).let(XInput.CONTROL),
                r -> expect(r.after().count(stone, MAIN) == 0 && r.after().onGround(stone) == 10, "Ctrl+Q 没丢出一组", r)));
        // 14. 滚轮、Shift+滚轮：普通物品上什么都不发生。
        g.add(new Gesture("wheel", s -> s.inv(MAIN, stone, 10),
                a -> a.hover(MAIN).click(XInput.WHEEL_UP).click(XInput.WHEEL_DOWN)
                        .hold(XInput.SHIFT).click(XInput.WHEEL_UP).click(XInput.WHEEL_DOWN).let(XInput.SHIFT),
                r -> expect(r.after().count(stone, MAIN) == 10 && r.after().carried().isEmpty(), "滚轮动了物品", r)));
        // 15. 中键：生存模式下什么都不发生（创造模式才复制）。
        g.add(new Gesture("middle", s -> s.inv(MAIN, stone, 10),
                a -> a.hover(MAIN).click(XInput.MIDDLE),
                r -> expect(r.after().count(stone, MAIN) == 10 && r.after().carried().isEmpty(), "中键动了物品", r)));
        // 16. Shift 双击：只判物品守恒。26.2 原版第二下按下时把「上一次快速移动的物品」改记成那一格现在的内容（已经挪空），
        //     松开时就没有可收的同类：纯原版也是这样，不是附属造成的（改动后这个手势整个归原版）。
        g.add(new Gesture("shift_double", s -> s.inv(HOTBAR, stone, 10).inv(1, stone, 10).inv(2, stone, 10),
                a -> a.hover(HOTBAR).hold(XInput.SHIFT).click(XInput.LEFT).click(XInput.LEFT)
                        .let(XInput.SHIFT),
                r -> null));
        // 17. 光标带着物品点到别的物品上：原版互换。
        g.add(new Gesture("click_swap", s -> s.inv(HOTBAR, stone, 10).inv(MAIN, dirt, 5),
                a -> a.hover(HOTBAR).click(XInput.LEFT).hover(MAIN).click(XInput.LEFT),
                r -> expect(r.after().count(stone, MAIN) == 10 && r.after().carried().is(dirt)
                        && r.after().carried().getCount() == 5, "点放到别的物品上没有互换", r)));
        // 18. 光标点到同类、放不下整组：原版放满，光标留余数。
        g.add(new Gesture("click_merge_partial", s -> s.inv(HOTBAR, stone, 40).inv(MAIN, stone, 50),
                a -> a.hover(HOTBAR).click(XInput.LEFT).hover(MAIN).click(XInput.LEFT),
                r -> expect(r.after().count(stone, MAIN) == 64 && r.after().carried().getCount() == 26,
                        "点放到放不下整组的同类上没有放满留余数", r)));
        // 19. 光标带着物品点 3D 人物旁边的空处：不能当成丢到界面外。
        g.add(new Gesture("scene_click_cursor", s -> s.inv(MAIN, stone, 10),
                a -> a.hover(MAIN).click(XInput.LEFT).point(InputProbe::emptyScenePoint).click(XInput.LEFT),
                r -> expect(r.after().onGround(stone) == 0 && r.after().carried().getCount() == 10,
                        "带着物品点 3D 场景空处，物品被丢到地上或不见了", r)));
        // 20. 按住打开背包键（B）点原版格子：收进随身容器（bs3d 自己的手势，不能被这次改动弄坏）。
        g.add(new Gesture("open_key_click", s -> s.inv(MAIN, stone, 1).freshBag(),
                a -> a.hover(MAIN).hold(KEY_B).click(XInput.LEFT).let(KEY_B),
                r -> expect(r.after().count(stone, MAIN) == 0 && r.after().inBags(stone) == r.before().inBags(stone) + 1,
                        "按住 B 点原版格子没有收进随身容器", r)));
        // 21. Shift+左键点 3D 人物手里的物品：收进随身容器（3D 里「挪到另一边」）。
        // 人物上的快捷搬运只认打开背包键（11-17 用户把它从 Shift 改到 B）：Shift 点手什么都不搬，B 点手收进随身容器。
        g.add(new Gesture("scene_shift_hand", s -> s.inv(HOTBAR, stone, 1).freshBag(),
                a -> a.point(InputProbe::mainHandPoint).hold(XInput.SHIFT).click(XInput.LEFT).let(XInput.SHIFT),
                r -> expect(r.after().count(stone, HOTBAR) == 1 && r.after().inBags(stone) == r.before().inBags(stone),
                        "Shift+左键点人物手里的物品不该搬动", r)));
        g.add(new Gesture("scene_openkey_hand", s -> s.inv(HOTBAR, stone, 1).freshBag(),
                a -> a.point(InputProbe::mainHandPoint).hold(KEY_B).click(XInput.LEFT).let(KEY_B),
                r -> expect(r.after().count(stone, HOTBAR) == 0 && r.after().inBags(stone) == r.before().inBags(stone) + 1,
                        "按住 B 点人物手里的物品没有收进随身容器", r)));
        // 22–24. 开着 3D 背包工作台窗口时按 E 打开背包：窗口拿着键盘焦点，原版按键不能被它吞掉。
        g.add(new Gesture("window_number_key", s -> {
                    for (int slot = MAIN; slot < 36; slot++) {
                        s.inv(slot, dirt, 1);
                    }
                    s.inv(HOTBAR, stone, 10);
                },
                a -> a.hoverFree().tap(KEY_1),
                r -> expect(r.after().count(dirt, HOTBAR) == 1 && r.after().inMain(stone) == 10,
                        "开着工作台窗口时数字键没换到快捷栏", r)));
        g.add(new Gesture("window_shift", s -> {
                    for (int slot = MAIN; slot < 36; slot++) {
                        s.inv(slot, dirt, 1);
                    }
                },
                a -> a.hoverFree().hold(XInput.SHIFT).click(XInput.LEFT).let(XInput.SHIFT),
                r -> {
                    int hotbar = 0;
                    for (int slot = 0; slot < MAIN; slot++) {
                        hotbar += r.after().count(dirt, slot);
                    }
                    return expect(hotbar == 1, "开着工作台窗口时 Shift+左键没挪到快捷栏", r);
                }));
        g.add(new Gesture("window_e_closes", s -> {},
                a -> a.hoverFree().tap(KEY_E),
                r -> expect(r.client().gui.screen() == null, "开着工作台窗口时按 E 没关掉背包（界面还是 "
                        + r.client().gui.screen() + "）", r)));
        // 丢物（用户 12-02：「在箱子里有时候拿起一个物品，另一个物品会跟着一起消失」）。只在方块容器页跑；
        // 每个都靠通用的守恒（箱子 + 玩家 + 光标 + 地上 + 附近所有方块容器 + 随身容器）和客户端/服务器一致性判，
        // 这里的 check 只在「该不该有结果」上多看一眼。
        var gravel = Items.GRAVEL;
        g.add(new Gesture("loss_pick_then_other", s -> s.box(0, stone, 64).box(1, dirt, 64),
                a -> a.hoverBox(0).click(XInput.LEFT).hoverBox(1).click(XInput.LEFT).hoverBox(0).click(XInput.LEFT),
                r -> null));
        g.add(new Gesture("loss_rapid", s -> s.box(0, stone, 64).box(1, dirt, 32).box(3, gravel, 5),
                a -> a.hoverBox(0).click(XInput.LEFT).hoverBox(2).click(XInput.LEFT)
                        .hoverBox(1).click(XInput.LEFT).hoverBox(0).click(XInput.LEFT)
                        .hoverBox(3).click(XInput.LEFT).hoverBox(1).click(XInput.LEFT)
                        .hoverBox(2).click(XInput.LEFT).hoverBox(3).click(XInput.LEFT),
                r -> null));
        g.add(new Gesture("loss_jitter_onto_other", s -> s.box(0, stone, 64).box(1, dirt, 64),
                a -> a.hoverBox(0).press(XInput.LEFT).nudge().hoverBox(1).release(XInput.LEFT),
                r -> null));
        g.add(new Gesture("loss_jitter_onto_empty", s -> s.box(0, stone, 64),
                a -> a.hoverBox(0).press(XInput.LEFT).nudge().hoverBox(1).release(XInput.LEFT)
                        .hoverBox(0).click(XInput.LEFT),
                r -> null));
        g.add(new Gesture("loss_half_then_swap", s -> s.box(0, stone, 64).box(1, dirt, 10),
                a -> a.hoverBox(0).click(XInput.RIGHT).hoverBox(1).click(XInput.LEFT).hoverBox(2).click(XInput.LEFT),
                r -> null));
        g.add(new Gesture("loss_double_then_other", s -> s.box(0, stone, 10).box(1, stone, 10).box(2, dirt, 5),
                a -> a.hoverBox(0).click(XInput.LEFT).click(XInput.LEFT).hoverBox(2).click(XInput.LEFT)
                        .hoverBox(4).click(XInput.LEFT),
                r -> null));
        g.add(new Gesture("loss_hopper_pick", s -> s.box(0, stone, 10).box(1, dirt, 5).hopper(stone, 64),
                a -> a.hoverBox(0).click(XInput.LEFT).pause(250).hoverBox(3).click(XInput.LEFT).pause(250)
                        .hoverBox(1).click(XInput.LEFT).pause(250).hoverBox(0).click(XInput.LEFT).pause(250)
                        .hoverBox(4).click(XInput.LEFT).pause(400),
                r -> null));
        g.add(new Gesture("loss_hopper_half", s -> s.box(0, stone, 20).hopper(stone, 64),
                a -> a.hoverBox(0).click(XInput.RIGHT).pause(300).hoverBox(0).click(XInput.LEFT).pause(300)
                        .hoverBox(0).click(XInput.RIGHT).pause(300).hoverBox(2).click(XInput.RIGHT).pause(400),
                r -> null));
        g.add(new Gesture("loss_hopper_shift", s -> s.box(0, stone, 30).box(1, dirt, 7).hopper(stone, 64),
                a -> a.hoverBox(0).hold(XInput.SHIFT).click(XInput.LEFT).let(XInput.SHIFT).pause(300)
                        .hoverBox(1).click(XInput.LEFT).pause(300).hoverBox(0).click(XInput.LEFT).pause(400),
                r -> null));

        // 手速：同一帧里连点（0 毫秒）和每下隔一个 tick（约 50 毫秒）。
        g.add(new Gesture("loss_fast_same_frame", s -> s.box(0, stone, 64).box(1, dirt, 32).box(2, gravel, 5),
                a -> a.jumpBox(0).click(XInput.LEFT).jumpBox(3).click(XInput.LEFT).jumpBox(1).click(XInput.LEFT)
                        .jumpBox(0).click(XInput.LEFT).jumpBox(2).click(XInput.LEFT).jumpBox(1).click(XInput.LEFT)
                        .jumpBox(4).click(XInput.LEFT).jumpBox(2).click(XInput.LEFT).jumpBox(5).click(XInput.LEFT)
                        .pause(300),
                r -> null));
        g.add(new Gesture("loss_fast_per_tick", s -> s.box(0, stone, 64).box(1, dirt, 32).box(2, gravel, 5),
                a -> a.jumpBox(0).click(XInput.LEFT).tick().jumpBox(3).click(XInput.LEFT).tick()
                        .jumpBox(1).click(XInput.RIGHT).tick().jumpBox(0).click(XInput.LEFT).tick()
                        .jumpBox(2).click(XInput.LEFT).tick().jumpBox(1).click(XInput.LEFT).tick()
                        .jumpBox(4).click(XInput.LEFT).tick().jumpBox(5).click(XInput.LEFT).tick()
                        .jumpBox(6).click(XInput.LEFT).pause(300),
                r -> null));

        // 口袋附属（bs3d-Pocket，正式包里有）把主背包收成一排：18–35 格隐藏、不能点也不能自动放。
        var diamond = Items.DIAMOND;
        g.add(new Gesture("loss_pocket_shift_full", s -> {
                    for (int slot = 0; slot < 18; slot++) {
                        s.inv(slot, gravel, 64);
                    }
                    s.box(0, stone, 64);
                },
                a -> a.hoverBox(0).hold(XInput.SHIFT).click(XInput.LEFT).let(XInput.SHIFT),
                r -> null));
        g.add(new Gesture("loss_pocket_hidden_collect", s -> s.inv(20, stone, 10).inv(25, diamond, 3).box(0, stone, 5),
                a -> a.hoverBox(0).click(XInput.LEFT).click(XInput.LEFT).hoverBox(1).click(XInput.LEFT),
                r -> null));
        g.add(new Gesture("loss_pocket_hidden_pick", s -> s.inv(20, stone, 10).inv(25, diamond, 3).box(0, stone, 30)
                        .box(1, dirt, 8),
                a -> a.hoverBox(0).click(XInput.LEFT).hoverBox(1).click(XInput.LEFT).hoverBox(2).click(XInput.LEFT)
                        .hoverBox(1).hold(XInput.SHIFT).click(XInput.LEFT).let(XInput.SHIFT),
                r -> null));

        // 25–28. 新版 E 背包左侧入口栏：按住拖开、重进还在、放大 GUI 缩放后夹回屏幕、双击把手复位。
        //     拖动从「外观」格上开始：拖开了不能弹出外观菜单。
        g.add(new Gesture("rail_drag", s -> {},
                a -> a.run(client -> railBefore = appearance(client))
                        .point(client -> center(railBefore, 0, 0)).press(XInput.LEFT).pause(60)
                        .point(client -> center(railBefore, 2, 1)).pause(60)
                        .point(client -> center(railBefore, RAIL_DX / 2, RAIL_DY / 2)).pause(60)
                        .point(client -> center(railBefore, RAIL_DX, RAIL_DY)).pause(60)
                        .release(XInput.LEFT),
                r -> {
                    railAfter = appearance(r.client());
                    boolean menu = dev.kizuna.inventoryui.client.InventoryUiClient.runtime().contextMenu().isOpen();
                    return expect(railAfter.x() == railBefore.x() + RAIL_DX && railAfter.y() == railBefore.y() + RAIL_DY
                                    && !menu,
                            "入口栏没跟着拖到 +" + RAIL_DX + ",+" + RAIL_DY + "（前 " + railBefore + " 后 " + railAfter
                                    + "，外观菜单" + (menu ? "弹出来了" : "没弹") + "）", r);
                }));
        g.add(new Gesture("rail_persist", s -> {},
                a -> a.pause(100),
                r -> {
                    var now = appearance(r.client());
                    return expect(now.equals(railAfter), "重开 E 背包入口栏没留在拖到的地方（应为 " + railAfter
                            + "，现在 " + now + "）", r);
                }));
        g.add(new Gesture("rail_scale", s -> {},
                a -> a.run(client -> {
                            savedGuiScale = client.options.guiScale().get();
                            client.options.guiScale().set(BIG_GUI_SCALE);
                            client.resizeGui();
                        })
                        .pause(300)
                        .run(client -> {
                            var bounds = appearance(client);
                            int width = client.getWindow().getGuiScaledWidth();
                            int height = client.getWindow().getGuiScaledHeight();
                            boolean inside = bounds.x() >= 0 && bounds.y() >= 0
                                    && bounds.x() + bounds.width() <= width && bounds.y() + bounds.height() <= height;
                            railScaled = inside ? null
                                    : "GUI 缩放 " + BIG_GUI_SCALE + "（" + width + "×" + height + "）后入口栏出了屏幕：" + bounds;
                            client.options.guiScale().set(savedGuiScale);
                            client.resizeGui();
                        })
                        .pause(300),
                r -> railScaled));
        g.add(new Gesture("rail_reset", s -> {},
                a -> a.point(InventoryProbeRail::gripPoint).click(XInput.LEFT).click(XInput.LEFT).pause(100),
                r -> {
                    var now = appearance(r.client());
                    return expect(now.equals(railBefore), "双击把手没把入口栏放回缺省位置（应为 " + railBefore
                            + "，现在 " + now + "）", r);
                }));
        return g;
    }

    private static dev.kizuna.inventoryui.window.UiWindowManager.Rect appearance(Minecraft client) {
        return dev.kizuna.inventoryui.client.BackpackWindows.entryBounds(client.gui.screen(), APPEARANCE)
                .orElseThrow(() -> new IllegalStateException("E 背包上没有入口栏（不是新版？）"));
    }

    private static double[] center(dev.kizuna.inventoryui.window.UiWindowManager.Rect bounds, int dx, int dy) {
        return new double[] {bounds.x() + bounds.width() / 2.0 + dx, bounds.y() + bounds.height() / 2.0 + dy};
    }

    /** 入口栏顶上的把手：从「外观」格往上，一直到不再挡指针的那一行，取最上面两像素处。 */
    private static final class InventoryProbeRail {
        static double[] gripPoint(Minecraft client) {
            var bounds = appearance(client);
            double x = bounds.x() + bounds.width() / 2.0;
            int y = bounds.y();
            var screen = client.gui.screen();
            while (y > 0 && dev.kizuna.inventoryui.client.BackpackWindows.blocksPointer(screen, x, y - 1)) {
                y--;
            }
            return new double[] {x, y + 2};
        }
    }

    /** 3D 人物那一块里不在原版槽位、不在人物模型、不在容器模型上的一点。 */
    private static double[] emptyScenePoint(Minecraft client) {
        var screen = (AbstractContainerScreen<?>) client.gui.screen();
        var host = (StationHost) screen;
        var area = host.stationLayout().player();
        dev.kizuna.backpack3d.client.WornPreview preview = field(host.stationPanel(), "player");
        for (int y = area.y() + 2; y < area.bottom() - 2; y += 2) {
            for (int x = area.x() + 2; x < area.right() - 2; x += 2) {
                if (host.stationSlotAt(x, y) == null && preview.slotAt(x, y) < 0 && preview.pick(x, y).isEmpty()
                        && !onInfo(host.stationPanel().infoButtonArea(), x, y)) {
                    return new double[] {x, y};
                }
            }
        }
        throw new IllegalStateException("3D 人物那一块没有空处");
    }

    /** 3D 人物主手（当前选中的快捷栏格）上能点到的一点。 */
    private static double[] mainHandPoint(Minecraft client) {
        var screen = client.gui.screen();
        StationHost host = screen instanceof StationHost station ? station : null;
        dev.kizuna.backpack3d.client.WornPreview preview =
                host != null ? field(host.stationPanel(), "player") : field(screen, "player");
        int hand = client.player.getInventory().getSelectedSlot();
        var box = preview.slotBounds(hand);
        if (box == null) {
            throw new IllegalStateException("人物主手没有投影");
        }
        // 取能点到的像素里离它们重心最近的一个：头一个像素在手的边上，人物待机摆动一下就点空了。
        var hits = new ArrayList<int[]>();
        for (int y = (int) box[1]; y <= box[3]; y++) {
            for (int x = (int) box[0]; x <= box[2]; x++) {
                if (preview.slotAt(x, y) == hand && preview.pick(x, y).isEmpty()
                        && (host == null || host.stationSlotAt(x, y) == null)) {
                    hits.add(new int[] {x, y});
                }
            }
        }
        if (hits.isEmpty()) {
            throw new IllegalStateException("人物主手没有能点到的像素");
        }
        double cx = hits.stream().mapToInt(h -> h[0]).average().orElseThrow();
        double cy = hits.stream().mapToInt(h -> h[1]).average().orElseThrow();
        var best = hits.stream()
                .min(java.util.Comparator.comparingDouble(h -> (h[0] - cx) * (h[0] - cx) + (h[1] - cy) * (h[1] - cy)))
                .orElseThrow();
        return new double[] {best[0], best[1]};
    }

    private static boolean onInfo(dev.kizuna.inventoryui.client.status.StatusLayout.Area area, int x, int y) {
        return x >= area.left() && x < area.right() && y >= area.top() && y < area.bottom();
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object object, String name) {
        try {
            var field = object.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return (T) field.get(object);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** 快速移动以后东西该在的那一边：E 页和工作台是主背包，箱子是箱子。快捷栏里不能再有。 */
    private static String quickMoved(Result r, Item item, int count) {
        var screen = r.client().gui.screen();
        // 26.2 的工作台 Shift+左键先往 3×3 合成格里放，和箱子一样算「容器那一边」。
        boolean box = screen instanceof ContainerScreen || screen instanceof CraftingScreen
                || screen instanceof net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen;
        int there = box ? r.after().inBox(item) : r.after().inMain(item);
        int hotbar = 0;
        for (int slot = 0; slot < MAIN; slot++) {
            hotbar += r.after().count(item, slot);
        }
        return expect(there == count && hotbar == 0,
                "快速移动没把 " + count + " 个挪到" + (box ? "箱子" : "主背包") + "（那边 " + there + "，快捷栏剩 " + hotbar + "）", r);
    }

    private static String first(String a, String b) {
        return a != null ? a : b;
    }

    private static String expect(boolean condition, String problem, Result r) {
        return condition ? null : problem + "；前 " + r.before() + "；后 " + r.after();
    }

    private static void fillOpenedContainers() {
        // 箱子打开的那一刻按 Setup 摆：服务器打开菜单后由下一刻的摆放补上。
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (pendingContainer.isEmpty()) {
                return;
            }
            for (var player : server.getPlayerList().getPlayers()) {
                Container target = null;
                for (Slot slot : player.containerMenu.slots) {
                    if (slot.container != player.getInventory() && !(slot instanceof ResultSlot)) {
                        target = slot.container;
                        break;
                    }
                }
                if (target != null && player.containerMenu != player.inventoryMenu) {
                    for (int i = 0; i < target.getContainerSize(); i++) {
                        target.setItem(i, pendingContainer.getOrDefault(i, ItemStack.EMPTY).copy());
                    }
                    player.containerMenu.broadcastChanges();
                    pendingContainer = Map.of();
                }
            }
        });
    }
}
