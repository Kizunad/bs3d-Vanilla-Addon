package dev.kizuna.bs3d.vanilla.smoke;

import dev.kizuna.backpack3d.client.BagView;
import dev.kizuna.backpack3d.client.ContainerDetails;
import dev.kizuna.backpack3d.client.VolumeModule;
import dev.kizuna.backpack3d.client.VolumeScreen;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Mount;
import dev.kizuna.bs3d.vanilla.client.SimpleAccess;
import dev.kizuna.bs3d.vanilla.client.VanillaClient;
import dev.kizuna.inventoryui.client.InventoryUiClient;
import dev.kizuna.inventoryui.theme.ThemeTokens;
import dev.kizuna.inventoryui.workspace.UiVersion;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;
import javax.imageio.ImageIO;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractFurnaceScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.glfw.GLFW;

/**
 * 简化视图验收：单机世界里用 XTest 注入的真键盘鼠标按 B 开页、展开内层容器、B+左键存取、设优先存入、
 * 触发拒绝、点按钮和按 B+C 换视图，每一步核对页面、库存和落盘的视图偏好，并出截图。
 * 只在 -Dvanilla.smoke.probe=simple 时启用。截图文件名沿用任务书验收清单里的 flat-*.png，方便对照。
 * 第一处不对就抛异常停下；全部通过写 simple-ok.txt 并在日志里打 SIMPLE_PROBE_OK。
 *
 * <p>验收机经常很慢（软件渲染、别的构建抢 CPU，一帧能拖到一两秒，客户端一帧里连补十个 tick）。所以这里不靠固定的刻数判断结果：
 * 每条核对在 {@link #GRACE_MILLIS} 之内反复看，到点还不对才算失败；输入之后除了等刻数还要等画出新的帧，截图才是这一步的画面；
 * 超时按「多久没有一步做完」算，不按总时长算。
 *
 * <p>加 -Dvanilla.smoke.styles=true 时多跑一遍界面风格：在几个固定的场面上不关页，把界面版本和主题挨个换成
 * {@link #STYLES} 里的六套，每换一套出一张 styled-*.png，并从截图里取栏底的一个像素，核对它是这套主题的面板色。
 */
public final class SimpleProbe implements ClientModInitializer {
    private static final String MODE = "simple";
    private static final String FULL_WORLD = VanillaFixture.SIMPLE_WORLD_PREFIX + "full";
    /** 这么久没有一步做完就算卡住。建世界在慢机器上要两分多钟。 */
    private static final long STALL_MILLIS = 300_000;
    /** 一条核对最多等这么久：服务器回执、异步写盘的截图在慢机器上都会晚到。 */
    private static final long GRACE_MILLIS = 30_000;
    /** 输入之后要等画完的帧数：输入在这一帧末尾才收到，下一帧才画出它的结果。 */
    private static final int SETTLE_FRAMES = 2;
    /** 一次输入之后等这么多 tick 再看结果，也让新的一帧画出来。 */
    private static final int SETTLE_TICKS = 12;
    /** 截图是异步写盘的，等这么多 tick 再继续。 */
    private static final int SHOT_TICKS = 10;
    private static final int KEY_B = 0x62;
    private static final int KEY_C = 0x63;
    /** 快速存取那几步之间等的刻数：够服务器回执到达，又赶在拒绝的反馈淡出之前截图。 */
    private static final int QUICK_TICKS = 5;
    /** 1280×720 的窗口：缩放 2 是 640×360（栏排两列），缩放 3 是 426×240（栏排一列）。 */
    private static final int WIDE_GUI_SCALE = 2;
    private static final int NARROW_GUI_SCALE = 3;
    private static final int NARROW_COLUMNS = 1;
    private static final int WIDE_COLUMNS = 2;
    /** 夹具放在快捷栏头两格的东西。 */
    private static final int INGOT_SLOT = 0;
    private static final int BREAD_SLOT = 1;
    private static final String INVENTORY_FULL = "物品栏没有空位";
    private static final String NOTHING_FITS = "随身容器里放不下";
    /** 核对栏底颜色时取的点：离栏的左上角这么多 GUI 像素，在边线以内、文字以外。 */
    private static final int STYLE_SAMPLE_INSET = 4;
    /** 截图里的颜色和主题令牌允许差这么多（每个通道）：栏底是上下渐变，取样点不在最顶上。 */
    private static final int STYLE_TOLERANCE = 8;
    private static final int CHANNEL_MAX = 0xFF;

    /** 一套界面风格：哪一版界面、哪个主题。slug 进截图文件名。 */
    private record Style(String slug, UiVersion version, String theme) {}

    /** 玩家能选到的六套：新版界面只有琉璃，旧版界面五个主题。第一套是缺省，扫完换回它。 */
    private static final List<Style> STYLES = List.of(
            new Style("modern-glass", UiVersion.MODERN, "kiui:glass"),
            new Style("classic-ink-jade", UiVersion.CLASSIC, "kiui:ink_jade"),
            new Style("classic-xuan-paper", UiVersion.CLASSIC, "kiui:xuan_paper"),
            new Style("classic-xuan-huang", UiVersion.CLASSIC, "kiui:xuan_huang"),
            new Style("classic-dark", UiVersion.CLASSIC, "kiui:dark"),
            new Style("classic-light", UiVersion.CLASSIC, "kiui:light"));

    @FunctionalInterface
    private interface Step {
        /** 返回 true 表示这一步做完了；false 表示下一个 tick 再来。 */
        boolean run(Minecraft client);
    }

    private final Deque<Step> steps = new ArrayDeque<>();
    private final List<String> passed = new ArrayList<>();
    private final FixtureWeights weights = new FixtureWeights();
    /**
     * 单机内置服务端还是连专用服务端（-Dvanilla.smoke.mode，和常规冒烟同一个开关）。专用服务端只有一个世界，
     * 夹具照世界名给玩家穿好容器；身上没有容器的那一段要另开一个世界，只在单机里跑。
     */
    private final boolean integrated = System.getProperty("vanilla.smoke.mode", "dedicated").equals("integrated");
    /** 要不要多跑一遍六套界面风格。 */
    private final boolean styled = Boolean.getBoolean("vanilla.smoke.styles");
    private XInput input;
    /** 世界画面画完的帧数。绘制和 tick 都在客户端主线程，不用同步。 */
    private long frames;
    private long progressAt;
    /** 当前这一步第一次没过核对的时刻；0 表示还没失败过。 */
    private long failingSince;
    /** 等到画完的帧数到这个值再走下一步；-1 表示不等帧。 */
    private long frameGate = -1;
    private boolean planned;
    private int wait;
    private String label = "start";
    /** chooseVisibleItem 选中的物品实例号和它当时的栈。 */
    private String chosen = "";
    private ItemStack chosenStack = ItemStack.EMPTY;

    @Override
    public void onInitializeClient() {
        if (!MODE.equals(System.getProperty(InputProbe.PROPERTY))) {
            return;
        }
        ContainerDetails.register(Identifier.fromNamespaceAndPath("bs3d_vanilla_smoke", "weights"), weights);
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        LevelRenderEvents.END_MAIN.register(context -> frames++);
    }

    private void tick(Minecraft client) {
        long now = System.currentTimeMillis();
        if (progressAt == 0) {
            progressAt = now;
        }
        if (now - progressAt > STALL_MILLIS) {
            throw new IllegalStateException("简化视图验收超时，停在：" + label);
        }
        if (client.gui.screen() instanceof AccessibilityOnboardingScreen) {
            client.gui.setScreen(new TitleScreen());
        }
        if (!planned) {
            if (client.gui.screen() instanceof TitleScreen && client.gui.overlay() == null) {
                planned = true;
                input = new XInput();
                plan();
            }
            return;
        }
        client.gui.toastManager().clear();
        if (wait > 0) {
            wait--;
            return;
        }
        if (frameGate >= 0) {
            // 标题界面不画世界，没有帧可等。
            if (client.level != null && frames < frameGate) {
                return;
            }
            frameGate = -1;
        }
        while (!steps.isEmpty()) {
            if (!steps.peekFirst().run(client)) {
                return;
            }
            steps.removeFirst();
            progressAt = System.currentTimeMillis();
            if (wait > 0 || frameGate >= 0) {
                return;
            }
        }
    }

    /** 做完一次输入或改了要画的东西之后调：等够刻数，再等画出新的帧。 */
    private void settle() {
        wait = SETTLE_TICKS;
        frameGate = frames + SETTLE_FRAMES;
    }

    // ---------------------------------------------------------------- 计划

    private void plan() {
        world(FULL_WORLD);
        step("first run prefers simple view", client -> {
            require(!Files.exists(viewFile()), "全新的运行目录里不该已经有视图偏好文件");
            require(volume().bagView() == BagView.SIMPLE, "第一次用应当是简化视图");
            client.options.guiScale().set(WIDE_GUI_SCALE);
            client.resizeGui();
            return true;
        });
        openByKey();
        step("three root blocks in carry order, two columns", client -> {
            var screen = page(client);
            require(SimpleAccess.columns(screen) == WIDE_COLUMNS, "宽栏应当排两列，实际 " + SimpleAccess.columns(screen));
            var blocks = SimpleAccess.blocks(screen);
            require(blocks.equals(List.of(worn(Mount.WAIST_RIGHT_FRONT), worn(Mount.TORSO_FRONT),
                    worn(Mount.TORSO_BACK))), "应当是腰挂、胸前、背后三块：" + titles(blocks));
            return true;
        });
        point("pointer on inner container", client -> SimpleAccess.itemPoint(page(client), child()));
        act("right click expands inner container", () -> input.click(XInput.RIGHT));
        step("inner block follows its parent", client -> {
            var blocks = SimpleAccess.blocks(page(client));
            require(blocks.equals(List.of(worn(Mount.WAIST_RIGHT_FRONT), worn(Mount.TORSO_FRONT),
                    worn(Mount.TORSO_BACK), child())), "内层容器的块应当紧跟在背篓后面：" + titles(blocks));
            return true;
        });
        awayFromPanel();
        shot("flat-e-page.png");
        sweep("worn");

        // 负重显示。这套环境没有装重量附属，数由 FixtureWeights 喂：先只有两个数（没有档位，负重条不亮），再三档各一张。
        step("weights without tiers", client -> {
            weights.container(worn(Mount.WAIST_RIGHT_FRONT), 900);
            weights.container(worn(Mount.TORSO_FRONT), 1_100);
            weights.container(worn(Mount.TORSO_BACK), 5_200);
            weights.container(child(), 600);
            weights.show(7_450, 12_300, List.of());
            settle();
            return true;
        });
        shot("flat-weight-numbers.png");
        step("weights in the normal tier", client -> {
            weights.show(7_450, 12_300, FixtureWeights.TIERS);
            settle();
            return true;
        });
        shot("flat-weight-normal.png");
        step("weights in the heavy tier", client -> {
            weights.show(52_000, 96_500, FixtureWeights.TIERS);
            settle();
            return true;
        });
        shot("flat-weight-heavy.png");
        sweep("heavy");
        step("weights in the overloaded tier", client -> {
            weights.show(131_000, 236_000, FixtureWeights.TIERS);
            settle();
            return true;
        });
        shot("flat-weight-overloaded.png");
        sweep("overloaded");
        step("weights off again", client -> {
            weights.clear();
            return true;
        });

        // B+左键物品栏里的铁锭：收进自动寻位顺序里的第一件，腰上的灵草囊（还剩一格）。按着的 B 是修饰键，松开不关页。
        quickClick("B+click ingots in hotbar", client -> SimpleAccess.slotPoint(page(client), INGOT_SLOT));
        step("ingots stored in waist pouch and page stays", client -> {
            require(client.gui.screen() instanceof InventoryScreen, "按着 B 点物品，松开 B 不该关页");
            require(client.player.getInventory().getItem(INGOT_SLOT).isEmpty(), "铁锭应当离开物品栏");
            require(worn(Mount.WAIST_RIGHT_FRONT).equals(containerOf(Items.IRON_INGOT)),
                    "铁锭应当进腰上的灵草囊，实际在 " + titles(List.of(containerOf(Items.IRON_INGOT))));
            return true;
        });
        // 点背篓的标题设成「优先存入」：面包进背篓，不进顺序里排在它前面的胸挂。
        point("pointer on basket title", client -> SimpleAccess.titlePoint(page(client), worn(Mount.TORSO_BACK)));
        act("click basket title", () -> input.click(XInput.LEFT));
        step("basket is preferred", client -> {
            require(volume().preferredContainer().equals(worn(Mount.TORSO_BACK)), "点了背篓标题，它应当是优先存入");
            return true;
        });
        quickClick("B+click bread in hotbar", client -> SimpleAccess.slotPoint(page(client), BREAD_SLOT));
        step("bread stored in preferred basket", client -> {
            require(client.player.getInventory().getItem(BREAD_SLOT).isEmpty(), "面包应当离开物品栏");
            require(worn(Mount.TORSO_BACK).equals(containerOf(Items.BREAD)),
                    "面包应当进优先存入的背篓，实际在 " + titles(List.of(containerOf(Items.BREAD))));
            return true;
        });
        awayFromPanel();
        shot("flat-quick-store.png");
        sweep("quick-store");
        // B+左键内景里的物品：整组取回物品栏。
        step("choose a visible stored item", this::chooseVisibleItem);
        quickClick("B+click stored item", client -> SimpleAccess.itemPoint(page(client), chosen));
        step("stored item returned to inventory", client -> {
            require(!stored(chosen), "取出的物品不该还在容器里：" + chosenStack);
            require(carries(client, chosenStack), "取出的物品应当整组回到物品栏：" + chosenStack);
            return true;
        });
        // 物品栏塞满后再取：拒绝，库存不变，状态行写原因，那一块描红边。
        step("fill inventory", client -> {
            client.getConnection().sendCommand("vanilla-fixture fill");
            return true;
        });
        step("inventory is full", client -> client.player.getInventory().getFreeSlot() < 0);
        step("choose another visible stored item", this::chooseVisibleItem);
        quickClick("B+click stored item with full inventory", client -> SimpleAccess.itemPoint(page(client), chosen));
        step("take rejected, item stays, reason shown", client -> {
            require(stored(chosen), "物品栏满时取出应当被拒绝，物品留在容器里：" + chosenStack);
            require(!carries(client, chosenStack), "被拒绝的物品不该出现在物品栏里：" + chosenStack);
            require(INVENTORY_FULL.equals(VanillaClient.instance().rejection().detail()),
                    "拒绝原因应当是「" + INVENTORY_FULL + "」，实际：" + VanillaClient.instance().rejection().detail());
            require(INVENTORY_FULL.equals(SimpleAccess.status(page(client))),
                    "状态行应当写着原因，实际：" + SimpleAccess.status(page(client)));
            return true;
        });
        shot("flat-reject.png");
        if (styled) {
            // 拒绝的反馈只留三秒，等不到六套换完：每换一套再点一次，让它重新被拒绝。
            for (Style style : STYLES) {
                apply(style);
                quickClick("B+click stored item again in " + style.slug(),
                        client -> SimpleAccess.itemPoint(page(client), chosen));
                step("rejected again in " + style.slug(), client -> {
                    require(stored(chosen), "物品栏满时取出应当被拒绝，物品留在容器里：" + chosenStack);
                    require(INVENTORY_FULL.equals(SimpleAccess.status(page(client))),
                            "状态行应当写着原因，实际：" + SimpleAccess.status(page(client)));
                    return true;
                });
                styledShot("reject", style);
            }
            apply(STYLES.getFirst());
        }
        step("reason fades out", client -> SimpleAccess.status(page(client)).isEmpty());

        // 点栏上的按钮换到完整视图：偏好立刻落盘，背包页换成独立的三维页。
        point("pointer on full-view button", client -> SimpleAccess.fullViewPoint(page(client)));
        act("click full-view button", () -> input.click(XInput.LEFT));
        step("button opened full page and saved", client -> {
            require(client.gui.screen() instanceof VolumeScreen, "点了按钮应当打开完整的三维页，现在是 "
                    + client.gui.screen());
            require(volume().bagView() == BagView.VOLUME, "偏好应当是完整视图");
            requireSaved(BagView.VOLUME);
            return true;
        });
        awayFromPanel();
        shot("flat-volume-page.png");
        // 完整页里 B+C 切回来：偏好落盘；这一下 B 是修饰键，松开后页面还在。
        chord("B+C on full page");
        step("full page switched to simple page and saved", client -> {
            require(client.gui.screen() instanceof InventoryScreen, "完整页按 B+C 应当换成背包页，现在是 "
                    + client.gui.screen());
            require(SimpleAccess.shown(page(client)), "换过来的背包页右侧应当是随身容器栏");
            require(volume().bagView() == BagView.SIMPLE, "偏好应当回到简化视图");
            requireSaved(BagView.SIMPLE);
            return true;
        });
        // 背包页里 B+C：和按钮一样，换到完整页。
        chord("B+C on simple page");
        step("simple page switched to full page and saved", client -> {
            require(client.gui.screen() instanceof VolumeScreen, "背包页按 B+C 应当打开完整的三维页，现在是 "
                    + client.gui.screen());
            requireSaved(BagView.VOLUME);
            return true;
        });
        // 页内单按 B 再松开：关页。偏好是完整视图时，世界里按 B 开的是完整页。
        act("tap open key in full page", () -> input.tap(KEY_B));
        step("open key tap closes full page", client -> client.gui.screen() == null);
        act("tap open key in world", () -> input.tap(KEY_B));
        step("open key opens full page", client -> {
            require(client.gui.screen() instanceof VolumeScreen, "偏好是完整视图时 B 应当开三维页，现在是 "
                    + client.gui.screen());
            return true;
        });
        chord("B+C back to simple");
        step("simple page again", client -> {
            require(client.gui.screen() instanceof InventoryScreen && SimpleAccess.shown(page(client)),
                    "B+C 之后应当回到带栏的背包页");
            requireSaved(BagView.SIMPLE);
            return true;
        });
        act("tap open key in simple page", () -> input.tap(KEY_B));
        step("open key tap closes simple page", client -> {
            require(client.gui.screen() == null, "页内按一下 B 松开应当关页，现在是 " + client.gui.screen());
            return true;
        });
        // 熔炉页也出栏；这一页离不开，B+C 是右侧原地换成手动内景，再按换回来。
        step("open furnace", client -> {
            client.getConnection().sendCommand("vanilla-fixture furnace");
            return true;
        });
        step("furnace page shows the column", client -> {
            if (!(client.gui.screen() instanceof AbstractFurnaceScreen<?> screen) || !ready(screen)) {
                return false;
            }
            require(SimpleAccess.shown(screen), "熔炉页右侧应当是随身容器栏");
            return true;
        });
        awayFromPanel();
        shot("flat-furnace.png");
        sweep("furnace");
        chord("B+C on furnace page");
        step("furnace page switched in place to manual interior", client -> {
            require(client.gui.screen() instanceof AbstractFurnaceScreen<?>, "熔炉页换视图不该离开熔炉");
            require(!SimpleAccess.shown(page(client)), "熔炉页 B+C 之后右侧应当是手动内景");
            requireSaved(BagView.VOLUME);
            return true;
        });
        awayFromPanel();
        shot("flat-furnace-manual.png");
        chord("B+C on furnace page again");
        step("furnace page switched back to the column", client -> {
            require(client.gui.screen() instanceof AbstractFurnaceScreen<?>, "熔炉页换视图不该离开熔炉");
            require(SimpleAccess.shown(page(client)), "再按 B+C 右侧应当回到随身容器栏");
            requireSaved(BagView.SIMPLE);
            return true;
        });
        close();
        // 窄：一列。
        step("narrow gui", client -> {
            client.options.guiScale().set(NARROW_GUI_SCALE);
            client.resizeGui();
            return true;
        });
        openByKey();
        step("narrow column has one column", client -> {
            var screen = page(client);
            require(SimpleAccess.shown(screen), "窄窗口里右侧仍应当是随身容器栏");
            require(SimpleAccess.columns(screen) == NARROW_COLUMNS, "窄栏应当一列，实际 " + SimpleAccess.columns(screen));
            return true;
        });
        awayFromPanel();
        shot("flat-narrow.png");
        close();
        step("wide gui again", client -> {
            client.options.guiScale().set(WIDE_GUI_SCALE);
            client.resizeGui();
            return true;
        });
        if (integrated) {
            bareWorld();
        }
        step("finish", client -> {
            try {
                Files.writeString(client.gameDirectory.toPath().resolve("simple-ok.txt"),
                        "success=true\n" + String.join("\n", passed) + "\n");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            // 末尾带上运行模式：专用服务端那一项的清单只认 dedicated，跑成单机不能算过。
            System.out.println("SIMPLE_PROBE_OK " + passed.size() + " steps "
                    + (integrated ? "integrated" : "dedicated"));
            client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            client.stop();
            return true;
        });
    }

    /** 身上没有容器的世界：空状态，和没处可放时的拒绝。 */
    private void bareWorld() {
        step("leave world", client -> {
            client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            return true;
        });
        step("back at title", client -> client.player == null && client.gui.overlay() == null);
        world(VanillaFixture.SIMPLE_BARE_WORLD);
        openByKey();
        step("bare player has no blocks", client -> {
            var screen = page(client);
            require(SimpleAccess.shown(screen), "身上没有容器时栏照样显示");
            require(SimpleAccess.blocks(screen).isEmpty(), "身上没有容器时不该有块");
            return true;
        });
        awayFromPanel();
        shot("flat-empty.png");
        sweep("empty");
        // 没有容器时 B+左键物品栏：拒绝，物品留在原格，那一格描红边，状态行写原因。
        quickClick("B+click ingots with nothing to store into",
                client -> SimpleAccess.slotPoint(page(client), INGOT_SLOT));
        step("store rejected, stack stays, reason shown", client -> {
            require(client.player.getInventory().getItem(INGOT_SLOT).is(Items.IRON_INGOT), "放不下时铁锭应当留在原格");
            require(NOTHING_FITS.equals(SimpleAccess.status(page(client))),
                    "状态行应当写着「" + NOTHING_FITS + "」，实际：" + SimpleAccess.status(page(client)));
            return true;
        });
        shot("flat-reject-slot.png");
        if (styled) {
            for (Style style : STYLES) {
                apply(style);
                quickClick("B+click ingots again in " + style.slug(),
                        client -> SimpleAccess.slotPoint(page(client), INGOT_SLOT));
                step("store rejected again in " + style.slug(), client -> {
                    require(client.player.getInventory().getItem(INGOT_SLOT).is(Items.IRON_INGOT),
                            "放不下时铁锭应当留在原格");
                    require(NOTHING_FITS.equals(SimpleAccess.status(page(client))),
                            "状态行应当写着「" + NOTHING_FITS + "」，实际：" + SimpleAccess.status(page(client)));
                    return true;
                });
                styledShot("reject-slot", style);
            }
            apply(STYLES.getFirst());
        }
        close();
    }

    // ---------------------------------------------------------------- 界面风格

    /** 页面开着不动，六套风格挨个换，每套一张图；换完回到缺省那一套。没开风格这一项时什么都不做。 */
    private void sweep(String scene) {
        if (!styled) {
            return;
        }
        for (Style style : STYLES) {
            apply(style);
            styledShot(scene, style);
        }
        apply(STYLES.getFirst());
    }

    /** 换界面版本和主题，走的是外观菜单和 /kiui version 调的那两个入口；页面不关。 */
    private void apply(Style style) {
        step("style " + style.slug(), client -> {
            var screen = client.gui.screen();
            var runtime = InventoryUiClient.runtime();
            runtime.uiVersion(style.version());
            runtime.theme(style.theme());
            require(client.gui.screen() == screen, "换界面风格不该把开着的页面换掉或关掉");
            settle();
            return true;
        });
    }

    private void styledShot(String scene, Style style) {
        String name = "styled-" + scene + "-" + style.slug() + ".png";
        shot(name);
        step("panel drawn in " + style.slug() + " on " + name, client -> {
            requireStyled(client, name, style);
            return true;
        });
    }

    /**
     * 从刚出的截图里取栏底的一个像素，核对它是现在这套主题的面板色。面板半透明时后面的画面透上来，
     * 每个通道只可能落在「面板色乘不透明度」到「再加上透过来的最大值」之间。原版灰底落不进任何一套的范围。
     */
    private static void requireStyled(Minecraft client, String name, Style style) {
        var runtime = InventoryUiClient.runtime();
        require(runtime.uiVersion() == style.version() && runtime.theme().equals(style.theme()),
                "界面风格应当是 " + style.slug() + "，实际是 " + runtime.uiVersion() + " " + runtime.theme());
        require(SimpleAccess.shown(page(client)), "换了界面风格以后右侧应当还是随身容器栏");
        BufferedImage image;
        try {
            image = ImageIO.read(client.gameDirectory.toPath().resolve("screenshots").resolve(name).toFile());
        } catch (IOException failure) {
            // 截图是异步写盘的，可能还没写完；外层会过一会儿再来。
            throw new IllegalStateException("截图还读不出来：" + name, failure);
        }
        require(image != null, "截图还读不出来：" + name);
        int[] frame = SimpleAccess.frame(page(client));
        int scale = client.getWindow().getGuiScale();
        int x = (frame[0] + STYLE_SAMPLE_INSET) * scale + scale / 2;
        int y = (frame[1] + STYLE_SAMPLE_INSET) * scale + scale / 2;
        require(x < image.getWidth() && y < image.getHeight(), "取样点不在截图里：" + x + "," + y);
        int seen = image.getRGB(x, y);
        int panel = runtime.color(
                style.version() == UiVersion.MODERN ? ThemeTokens.EXPANDED_PANEL_TOP : ThemeTokens.PANEL);
        int alpha = panel >>> 24;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int channel = seen >> shift & CHANNEL_MAX;
            int low = (panel >> shift & CHANNEL_MAX) * alpha / CHANNEL_MAX;
            int high = low + CHANNEL_MAX - alpha;
            require(channel >= low - STYLE_TOLERANCE && channel <= high + STYLE_TOLERANCE,
                    name + " 的栏底不是 " + style.slug() + " 的面板色：截图里是 #"
                            + Integer.toHexString(seen & 0xFFFFFF) + "，面板色是 #" + Integer.toHexString(panel));
        }
    }

    /** 在栏里找一件看得见、点得到的普通物品（不是内层容器），记下来给下一步点。 */
    private boolean chooseVisibleItem(Minecraft client) {
        var screen = page(client);
        for (var item : volume().state().getItemsList()) {
            boolean container = volume().state().getContainersList().stream()
                    .anyMatch(value -> value.getId().equals(item.getId()));
            if (!container && SimpleAccess.itemPoint(screen, item.getId()) != null) {
                chosen = item.getId();
                chosenStack = volume().stack(chosen).copy();
                return true;
            }
        }
        throw new IllegalStateException("栏里没有一件点得到的物品");
    }

    /** 按着 B 左键点一下，再松开 B；指针先挪到 finder 给的位置。等的刻数比别的输入短，拒绝的反馈还没淡出就能截到。 */
    private void quickClick(String name, Function<Minecraft, double[]> finder) {
        point(name + ": pointer", finder);
        step(name + ": hold open key", client -> {
            input.key(KEY_B, true);
            wait = QUICK_TICKS;
            return true;
        });
        step(name + ": click", client -> {
            input.click(XInput.LEFT);
            wait = QUICK_TICKS;
            return true;
        });
        step(name + ": release open key", client -> {
            input.key(KEY_B, false);
            wait = QUICK_TICKS;
            return true;
        });
        step(name + ": pointer away", client -> {
            away(client);
            wait = QUICK_TICKS;
            return true;
        });
        step(name + ": reply arrived", client -> !VanillaClient.instance().busy());
    }

    private void world(String name) {
        if (!integrated) {
            // 专用服务端：世界由服务端按 server.properties 的 level-name 建好（构建脚本写成 simple-full），这里只管连。
            step("connect to dedicated server", client -> {
                if (!(client.gui.screen() instanceof TitleScreen) || client.gui.overlay() != null) {
                    return false;
                }
                String address = System.getProperty("vanilla.smoke.address", "127.0.0.1:25584");
                ConnectScreen.startConnecting(new TitleScreen(), client, ServerAddress.parseString(address),
                        new ServerData("Vanilla smoke", address, ServerData.Type.OTHER), false /* quickPlay */,
                        null /* transferState */);
                return true;
            });
            step("joined dedicated server", client -> {
                if (client.player == null || client.gui.screen() != null || VanillaClient.instance() == null
                        || !volume().ready() || volume().state().getRevision() < 1) {
                    return false;
                }
                require(!client.isLocalServer(), "这一项要连专用服务端，现在却是单机内置服务端");
                return true;
            });
            return;
        }
        step("create world " + name, client -> {
            if (!(client.gui.screen() instanceof TitleScreen) || client.gui.overlay() != null) {
                return false;
            }
            var info = new LevelSettings(name, GameType.SURVIVAL,
                    new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false /* hardcore */, false /* locked */),
                    true /* allowCommands */, WorldDataConfiguration.DEFAULT);
            client.createWorldOpenFlows().createFreshLevel(name, info, new WorldOptions(1L, false, false),
                    registry -> registry.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                            .value().createWorldDimensions(),
                    new TitleScreen());
            return true;
        });
        step("world ready " + name, client -> {
            if (client.player == null || client.gui.screen() != null || VanillaClient.instance() == null
                    || !volume().ready() || volume().state().getRevision() < 1) {
                return false;
            }
            require(client.isLocalServer(), "这一项要跑单机内置服务端，现在却连着别的服务端");
            return true;
        });
    }

    private void openByKey() {
        step("pointer to window centre", client -> {
            var window = client.getWindow();
            int[] x = new int[1];
            int[] y = new int[1];
            GLFW.glfwGetWindowPos(window.handle(), x, y);
            input.move(x[0] + window.getScreenWidth() / 2, y[0] + window.getScreenHeight() / 2);
            return true;
        });
        act("tap open key in world", () -> input.tap(KEY_B));
        step("open key opens inventory page with the column", client -> {
            if (!(client.gui.screen() instanceof InventoryScreen screen) || !ready(screen)) {
                return false;
            }
            require(SimpleAccess.shown(screen), "按 B 开出来的背包页右侧应当是随身容器栏");
            return true;
        });
        // 开页那一下 B 松开后页面还在：带进来的那次按下不算页内的一次。
        step("page stays after opening key is released", client -> {
            require(client.gui.screen() instanceof InventoryScreen, "开页的那次 B 松开不该把页面关掉");
            return true;
        });
    }

    private void chord(String name) {
        act(name + ": hold open key", () -> input.key(KEY_B, true));
        act(name + ": tap C", () -> input.tap(KEY_C));
        act(name + ": release open key", () -> input.key(KEY_B, false));
    }

    private void close() {
        step("close page", client -> {
            if (client.gui.screen() != null) {
                client.gui.screen().onClose();
            }
            return true;
        });
        step("page closed", client -> client.gui.screen() == null);
    }

    /** 指针挪到屏幕左下角：截图里不留悬停高亮和提示。 */
    private void awayFromPanel() {
        step("pointer away", client -> {
            away(client);
            settle();
            return true;
        });
    }

    private void away(Minecraft client) {
        var window = client.getWindow();
        int[] x = new int[1];
        int[] y = new int[1];
        GLFW.glfwGetWindowPos(window.handle(), x, y);
        input.move(x[0] + 2, y[0] + window.getScreenHeight() - 2);
    }

    private void shot(String name) {
        // 截图抓的是帧缓冲里上一次画完的画面：先等新的帧，刚到的状态才在图里。
        step("frame before " + name, client -> {
            frameGate = frames + SETTLE_FRAMES;
            return true;
        });
        step("screenshot " + name, client -> {
            Screenshot.grab(client.gameDirectory, name, client.gameRenderer.mainRenderTarget(), 1, message -> {});
            wait = SHOT_TICKS;
            return true;
        });
        step("screenshot written " + name, client -> {
            require(Files.exists(client.gameDirectory.toPath().resolve("screenshots").resolve(name)),
                    "截图没有写出来：" + name);
            return true;
        });
    }

    private void point(String name, Function<Minecraft, double[]> finder) {
        step(name, client -> {
            double[] gui = finder.apply(client);
            require(gui != null, name + "：要点的东西没有画出来");
            var window = client.getWindow();
            int[] x = new int[1];
            int[] y = new int[1];
            GLFW.glfwGetWindowPos(window.handle(), x, y);
            int scale = window.getGuiScale();
            input.move(x[0] + (int) Math.round(gui[0] * scale), y[0] + (int) Math.round(gui[1] * scale));
            settle();
            return true;
        });
    }

    /** 做一次输入，然后等画面和状态跟上。 */
    private void act(String name, Runnable action) {
        step(name, client -> {
            action.run();
            settle();
            return true;
        });
    }

    private void step(String name, Step body) {
        steps.addLast(client -> {
            label = name;
            boolean done;
            try {
                done = body.run(client);
            } catch (IllegalStateException failure) {
                // 核对没过：回执、画面可能只是还没到，过一个 tick 再看；到点还不对才算失败。
                long now = System.currentTimeMillis();
                if (failingSince == 0) {
                    failingSince = now;
                }
                if (now - failingSince < GRACE_MILLIS) {
                    return false;
                }
                // 失败时不把按着的键留在 Xvfb 里。
                input.key(KEY_B, false);
                throw failure;
            } catch (RuntimeException failure) {
                input.key(KEY_B, false);
                throw failure;
            }
            failingSince = 0;
            if (done) {
                passed.add(name);
                System.out.println("SIMPLE_PROBE step " + name);
            }
            return done;
        });
    }

    // ---------------------------------------------------------------- 读状态

    private static VolumeModule volume() {
        return VanillaClient.instance().volume();
    }

    private static boolean ready(AbstractContainerScreen<?> screen) {
        return VanillaClient.instance().ready(screen);
    }

    private static AbstractContainerScreen<?> page(Minecraft client) {
        if (client.gui.screen() instanceof AbstractContainerScreen<?> screen) {
            return screen;
        }
        throw new IllegalStateException("现在不在容器页上：" + client.gui.screen());
    }

    private static String worn(Mount mount) {
        return volume().state().getContainersList().stream()
                .filter(container -> container.getWorn() && container.getMount() == mount)
                .map(Container::getId)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("身上没有挂在 " + mount + " 的容器"));
    }

    /** 背篓里那只内层容器。 */
    private static String child() {
        String basket = worn(Mount.TORSO_BACK);
        return volume().state().getContainersList().stream()
                .filter(container -> container.getParent().equals(basket))
                .map(Container::getId)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("背篓里没有内层容器"));
    }

    /** 这种物品现在存在哪件容器里；不在任何容器里返回空串。 */
    private static String containerOf(net.minecraft.world.item.Item kind) {
        for (var item : volume().state().getItemsList()) {
            if (volume().stack(item.getId()).is(kind)) {
                return item.getContainer();
            }
        }
        return "";
    }

    private static boolean stored(String item) {
        return volume().state().getItemsList().stream().anyMatch(value -> value.getId().equals(item));
    }

    /** 物品栏里有没有和它同种、同组件、数量不少于它的一组。 */
    private static boolean carries(Minecraft client, ItemStack stack) {
        return client.player.getInventory().contains(
                held -> ItemStack.isSameItemSameComponents(held, stack) && held.getCount() >= stack.getCount());
    }

    private static String titles(List<String> ids) {
        var names = new ArrayList<String>();
        for (String id : ids) {
            names.add(volume().state().getContainersList().stream()
                    .filter(container -> container.getId().equals(id))
                    .map(Container::getTitle)
                    .findFirst()
                    .orElse(id));
        }
        return names.toString();
    }

    private static Path viewFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("bs3d").resolve("view.toml");
    }

    private static void requireSaved(BagView view) {
        String text;
        try {
            text = Files.readString(viewFile());
        } catch (IOException failure) {
            throw new IllegalStateException("视图偏好没有落盘：" + viewFile(), failure);
        }
        require(text.contains("bag = \"" + view.key() + "\""), "落盘的视图偏好应当是 " + view.key() + "，文件里是：" + text);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) {
            throw new IllegalStateException(reason);
        }
    }
}
