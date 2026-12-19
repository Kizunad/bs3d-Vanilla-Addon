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
import java.util.function.Supplier;
import javax.imageio.ImageIO;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.navigation.ScreenPosition;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractFurnaceScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Difficulty;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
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
    /** 语言验收：同一套夹具，中文、英文各画一遍随身容器栏，英文下画出来的字不许有汉字（容器标题除外，见 planLanguages）。 */
    private static final String LANG_MODE = "simple-lang";
    /** 配方书验收：料全在背包里，点配方填格、成组填、换配方退料、取成品，录一段片子。 */
    private static final String RECIPES_MODE = "simple-recipes";
    /** 同一个场景跑在没接配方书的旧代码上，只拍现状：有料的配方不该显示成能做。 */
    private static final String RECIPES_BEFORE_MODE = "simple-recipes-before";
    private static final String RECIPES_WORLD = VanillaFixture.SIMPLE_WORLD_PREFIX + "recipes";
    /** 夹具放在背篓里的圆石、灵草囊里的原木，和一只熔炉要的圆石。 */
    private static final int BAG_COBBLE = 32;
    private static final int BAG_LOGS = 4;
    private static final int FURNACE_COBBLE = 8;
    private static final int PLANKS = 4;
    private static final int BOOK_BUTTON_WIDTH = 20;
    private static final int BOOK_BUTTON_HEIGHT = 18;
    private static final double SLOT_CENTRE = 8;
    /** 录像里每一步停这么多 tick，人眼才跟得上。 */
    private static final int FILM_TICKS = 30;
    private static final java.util.regex.Pattern HAN =
            java.util.regex.Pattern.compile("[\\p{IsHan}\\u3000-\\u303f\\uff00-\\uffef]+");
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
    private static final int KEY_RETURN = 0xff0d;
    private static final int KEY_BACKSPACE = 0xff08;
    private static final int KEY_DIGIT_0 = 0x30;
    /** 滚轮和数量条那一段用的是夹具放在背篓里的那组圆石；至少要这么多个，滑块和打字才试得出区别。 */
    private static final int WHEEL_MIN_COUNT = 16;
    /** 滚轮高亮最多滚这么多格还没到要的那件就算坏了：一块里的物品远没有这么多。 */
    private static final int WHEEL_TURNS_MAX = 24;
    /** 数量条那一段先后取出的三笔：打字取、点按钮取、被拒绝以后改小了再取。 */
    private static final int TYPED_COUNT = 10;
    private static final int BUTTON_COUNT = 1;
    private static final String ROOM_LEFT = "物品栏最多还能放 " + VanillaFixture.TIGHT_ROOM + " 个";
    /** 核对栏底颜色时取的点：离栏的左上角这么多 GUI 像素，在边线以内、文字以外。 */
    private static final int STYLE_SAMPLE_INSET = 4;
    /** 截图里的颜色和主题令牌允许差这么多（每个通道）：栏底是上下渐变，取样点不在最顶上。 */
    private static final int STYLE_TOLERANCE = 8;
    private static final int CHANNEL_MAX = 0xFF;
    private static final int KEY_E = 0x65;
    private static final int ACCESSORY_COUNT = 3;
    /** 人物预览那块挂上挂件后至少要多出这么多「新颜色」像素（见 changedPixels）。12-14 实测：没修 1633/2095、2480（生存），修了 4863/5788、6483/3796；取两边中间。 */
    private static final int MIN_ACCESSORY_PIXELS = 3000;
    private static final int SEEN_PIXELS = 3;
    private static final String ACCESSORY_CREATIVE_BEFORE = "accessory-creative-before.png";
    private static final String ACCESSORY_SURVIVAL_BEFORE = "accessory-survival-before.png";
    private static final String ACCESSORY_CREATIVE = "accessory-epage-creative.png";
    private static final String ACCESSORY_SURVIVAL = "accessory-epage-survival.png";
    private static final String ACCESSORY_ROWS = "accessory-simple-rows.png";
    private static final String ACCESSORY_TAKEN = "accessory-simple-taken.png";
    private static final String ACCESSORY_DRAGGED = "accessory-simple-dragged.png";
    private static final String ACCESSORY_REFUSED = "accessory-simple-refused.png";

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
    /** 滚轮和数量条那一段用的那组圆石：实例号、所在容器、一开始的数量。 */
    private String wheelItem = "";
    private String wheelContainer = "";
    private int wheelFull;
    /** 指针上一次被挪到窗口里的哪个像素；操作过程图旁边记下来，接片子时把指针画上去。 */
    private int pointerX;
    private int pointerY;
    private int ops;
    /** 内层容器在背篓的内景里有没有露出来、点得到。 */
    private boolean innerVisible;
    /** 这一趟跑语言验收（-Dvanilla.smoke.probe=simple-lang），不跑常规那一长串。 */
    private boolean languages;
    /** 这一趟跑配方书验收；recipesBefore 表示跑在旧代码上，只拍现状。 */
    private boolean recipes;
    private boolean recipesBefore;

    @Override
    public void onInitializeClient() {
        String probe = System.getProperty(InputProbe.PROPERTY);
        if (!List.of(MODE, LANG_MODE, RECIPES_MODE, RECIPES_BEFORE_MODE).contains(String.valueOf(probe))) {
            return;
        }
        languages = LANG_MODE.equals(probe);
        recipes = RECIPES_MODE.equals(probe) || RECIPES_BEFORE_MODE.equals(probe);
        recipesBefore = RECIPES_BEFORE_MODE.equals(probe);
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
                if (languages) {
                    planLanguages();
                } else if (recipes) {
                    planRecipes();
                } else {
                    plan();
                }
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
        wheelAndQuantity();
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
        countRejected();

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
            accessoryPages();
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

    /**
     * 挂件：创造和生存的 E 页各截一张挂之前的，挂上三件夹具挂件后再各截一张。人物预览那块要多出挂件的像素
     * （E 页左侧人物是 BS3D 的预览画中画，挂件曾经只在世界里画）。
     */
    private void accessoryPages() {
        // 手里的泥土块随手臂摆动换明暗，会被算成新颜色：截图前把主手清空（后面换新世界，不用还原）。
        step("empty main hand for preview shots", client -> {
            client.getConnection().sendCommand("item replace entity @s weapon.mainhand with air");
            return true;
        });
        step("main hand is empty", client -> client.player.getMainHandItem().isEmpty());
        creativePage();
        awayFromPanel();
        shot(ACCESSORY_CREATIVE_BEFORE);
        close();
        gameMode("survival", false);
        openByKey();
        awayFromPanel();
        shot(ACCESSORY_SURVIVAL_BEFORE);
        step("wear fixture accessories", client -> {
            client.getConnection().sendCommand("vanilla-fixture accessories");
            return true;
        });
        step("snapshot lists three accessories", client -> {
            require(volume().state().getAccessoriesCount() == ACCESSORY_COUNT,
                    "快照里应当有三件挂件，实际 " + volume().state().getAccessoriesCount());
            wait = SETTLE_TICKS;
            return true;
        });
        awayFromPanel();
        shot(ACCESSORY_SURVIVAL);
        previewChanged(ACCESSORY_SURVIVAL_BEFORE, ACCESSORY_SURVIVAL);
        simpleAccessories();
        close();
        creativePage();
        awayFromPanel();
        shot(ACCESSORY_CREATIVE);
        previewChanged(ACCESSORY_CREATIVE_BEFORE, ACCESSORY_CREATIVE);
        close();
        gameMode("survival", false);
    }

    /**
     * 随身容器栏里的挂件：容器块下面一件一行，列出每一格里的东西。按住 B 点工具套第一格的镐，镐回物品栏、那一格空；
     * 再按住 B 点物品栏里的镐，镐回到工具套第一格（挂件有格收它就先放挂件）。
     */
    private void simpleAccessories() {
        step("column lists the three accessories", client -> {
            var listed = SimpleAccess.accessories(page(client));
            var worn = volume().state().getAccessoriesList().stream()
                    .map(dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Accessory::getId).toList();
            require(listed.equals(worn), "栏里应当按挂件栏顺序列出三件挂件：" + listed + " / " + worn);
            SimpleAccess.revealAccessory(page(client), toolRoll());
            return true;
        });
        awayFromPanel();
        shot(ACCESSORY_ROWS);
        quickClick("B+click pickaxe in the tool roll",
                client -> SimpleAccess.quickPoint(page(client), toolRoll(), 0));
        step("pickaxe back in the inventory, tool roll slot empty", client -> {
            require(toolRollSlot(client).isEmpty(), "工具套第一格应当空了");
            require(client.player.getInventory().findSlotMatchingItem(new ItemStack(Items.IRON_PICKAXE)) >= 0,
                    "物品栏里应当有镐");
            return true;
        });
        shot(ACCESSORY_TAKEN);
        quickClick("B+click pickaxe in the inventory", client -> SimpleAccess.slotPoint(page(client),
                client.player.getInventory().findSlotMatchingItem(new ItemStack(Items.IRON_PICKAXE))));
        step("pickaxe back in the tool roll", client -> {
            require(toolRollSlot(client).is(Items.IRON_PICKAXE), "镐应当回到工具套第一格");
            return true;
        });
        // 不按键直接拖：从物品栏按下拿起，拖到工具套第一格松开。
        quickClick("B+click pickaxe out again", client -> SimpleAccess.quickPoint(page(client), toolRoll(), 0));
        point("pointer on the pickaxe", client -> SimpleAccess.slotPoint(page(client),
                client.player.getInventory().findSlotMatchingItem(new ItemStack(Items.IRON_PICKAXE))));
        act("press on the pickaxe", () -> input.button(XInput.LEFT, true));
        point("drag to the tool roll slot", client -> SimpleAccess.quickPoint(page(client), toolRoll(), 0));
        act("release on the tool roll slot", () -> input.button(XInput.LEFT, false));
        step("dragged pickaxe is in the tool roll", client -> {
            if (VanillaClient.instance().busy()) {
                return false;
            }
            require(toolRollSlot(client).is(Items.IRON_PICKAXE), "拖过去的镐应当在工具套第一格");
            require(client.player.containerMenu.getCarried().isEmpty(), "光标上不该还有东西");
            return true;
        });
        shot(ACCESSORY_DRAGGED);
        // 拿着面包点同一格：不收，面包留在光标上，状态行写原因。
        step("give bread", client -> {
            client.getConnection().sendCommand("item replace entity @s hotbar." + BREAD_SLOT + " with bread 3");
            return true;
        });
        step("bread arrived", client -> client.player.getInventory().getItem(BREAD_SLOT).is(Items.BREAD));
        point("pointer on the bread", client -> SimpleAccess.slotPoint(page(client), BREAD_SLOT));
        act("pick up the bread", () -> input.click(XInput.LEFT));
        point("pointer on the tool roll slot", client -> SimpleAccess.quickPoint(page(client), toolRoll(), 0));
        act("click the slot with bread", () -> input.click(XInput.LEFT));
        step("bread refused and kept on the cursor", client -> {
            if (VanillaClient.instance().busy()) {
                return false;
            }
            require(client.player.containerMenu.getCarried().is(Items.BREAD), "被拒的面包应当还在光标上");
            require(toolRollSlot(client).is(Items.IRON_PICKAXE), "工具套第一格的镐不该变");
            return true;
        });
        shot(ACCESSORY_REFUSED);
        point("pointer back on the bread slot", client -> SimpleAccess.slotPoint(page(client), BREAD_SLOT));
        act("put the bread back", () -> input.click(XInput.LEFT));
        awayFromPanel();
    }

    private static String toolRoll() {
        return volume().state().getAccessoriesList().stream()
                .filter(accessory -> accessory.getItemType().equals("bs3d_vanilla_smoke:tool_roll"))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("快照里没有工具套"))
                .getId();
    }

    private static ItemStack toolRollSlot(Minecraft client) {
        var accessory = volume().state().getAccessoriesList().stream()
                .filter(value -> value.getId().equals(toolRoll()))
                .findFirst()
                .orElseThrow();
        var bytes = accessory.getSlots(0).getStackNbt();
        return bytes.isEmpty() ? ItemStack.EMPTY
                : dev.kizuna.backpack3d.protocol.StackCodec.decode(bytes, client.player.registryAccess());
    }

    private void gameMode(String mode, boolean creative) {
        step("game mode " + mode, client -> {
            client.getConnection().sendCommand("gamemode " + mode);
            return true;
        });
        step("game mode is " + mode, client -> client.player.isCreative() == creative);
    }

    /** 创造模式按 E：开在「物品栏」页签上，左侧是人物。创造页没有简化视图，右侧是完整面板。 */
    private void creativePage() {
        gameMode("creative", true);
        step("pointer to window centre for E", client -> {
            away(client);
            return true;
        });
        act("tap inventory key in world", () -> input.tap(KEY_E));
        step("creative inventory tab with the panel", client -> {
            if (!(client.gui.screen() instanceof CreativeModeInventoryScreen screen)) {
                return false;
            }
            if (!screen.isInventoryOpen()) {
                selectInventoryTab(screen);
                return false;
            }
            return ready(screen) && SimpleAccess.enabled(screen);
        });
    }

    private static void selectInventoryTab(CreativeModeInventoryScreen screen) {
        // 创造页打开在上次的页签上：换到「物品栏」页签（原版私有方法，夹具里反射调用）。
        try {
            var tab = BuiltInRegistries.CREATIVE_MODE_TAB.getValueOrThrow(CreativeModeTabs.INVENTORY);
            var method = CreativeModeInventoryScreen.class.getDeclaredMethod("selectTab", CreativeModeTab.class);
            method.setAccessible(true);
            method.invoke(screen, tab);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** 两张截图里人物预览那块变了多少像素：挂件画出来了就远多于门槛。 */
    private void previewChanged(String before, String after) {
        step("preview shows accessories " + after, client -> {
            int[] area = SimpleAccess.playerArea(page(client));
            int scale = client.getWindow().getGuiScale();
            var shots = client.gameDirectory.toPath().resolve("screenshots");
            int changed = changedPixels(read(shots.resolve(before)), read(shots.resolve(after)),
                    area[0] * scale, area[1] * scale, area[2] * scale, area[3] * scale);
            System.out.println("SIMPLE_PROBE preview pixels " + after + " " + changed);
            if (changed < MIN_ACCESSORY_PIXELS) {
                // 不重试：截图已经定了，再看也一样。
                throw new IllegalArgumentException(after + "：人物预览挂上挂件前后只变了 " + changed + " 个像素，预览没有画挂件");
            }
            return true;
        });
    }

    private static BufferedImage read(Path file) {
        try {
            return ImageIO.read(file.toFile());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * 「新颜色」像素：after 里那块中，颜色（每通道 16 级一档）在 before 同一块里不到三个像素的那些。
     * 人物待机时手臂会轻轻摆，逐像素比会把摆动算进去；数新颜色只认画面里多出来的东西（挂件）。
     */
    private static int changedPixels(BufferedImage a, BufferedImage b, int x0, int y0, int width, int height) {
        int right = Math.min(Math.min(a.getWidth(), b.getWidth()), x0 + width);
        int bottom = Math.min(Math.min(a.getHeight(), b.getHeight()), y0 + height);
        var seen = new java.util.HashMap<Integer, Integer>();
        for (int y = Math.max(0, y0); y < bottom; y++) {
            for (int x = Math.max(0, x0); x < right; x++) {
                seen.merge(colourBin(a.getRGB(x, y)), 1, Integer::sum);
            }
        }
        int changed = 0;
        for (int y = Math.max(0, y0); y < bottom; y++) {
            for (int x = Math.max(0, x0); x < right; x++) {
                if (seen.getOrDefault(colourBin(b.getRGB(x, y)), 0) < SEEN_PIXELS) {
                    changed++;
                }
            }
        }
        return changed;
    }

    private static int colourBin(int rgb) {
        return ((rgb >> 20) & 0xF) << 8 | ((rgb >> 12) & 0xF) << 4 | ((rgb >> 4) & 0xF);
    }

    // ---------------------------------------------------------------- 语言

    /**
     * 先中文后英文，各画一遍：栏的两列、展开的内层容器、实重/负重、说明卡、块标题的悬停提示，各截一张图。
     * 英文那一遍把这几帧画出来的字全记下（DrawnText），不许有汉字；只放过容器标题里的字——标题是服务端从物品清单抄来的中文，
     * 改它要动协议，记在 0.1.2（HARDCODED-ZH-1214.md）。中文那一遍的图拿去和改之前的主线逐像素比，证明中文画面没变。
     */
    private void planLanguages() {
        world(FULL_WORLD);
        step("wide gui", client -> {
            client.options.guiScale().set(WIDE_GUI_SCALE);
            client.resizeGui();
            return true;
        });
        for (String code : List.of("zh_cn", "en_us")) {
            language(code);
            openByKey();
            if (code.equals("zh_cn")) {
                point("pointer on inner container", client -> SimpleAccess.itemPoint(page(client), child()));
                act("right click expands inner container", () -> input.click(XInput.RIGHT));
            }
            step(code + ": weights", client -> {
                weights.container(worn(Mount.WAIST_RIGHT_FRONT), 900);
                weights.container(worn(Mount.TORSO_FRONT), 1_100);
                weights.container(worn(Mount.TORSO_BACK), 5_200);
                weights.container(child(), 600);
                weights.show(7_450, 12_300, FixtureWeights.TIERS);
                settle();
                return true;
            });
            awayFromPanel();
            recorded(code, "lang-" + code + "-column.png");
            step(code + ": help card", client -> {
                SimpleAccess.toggleHelp(page(client));
                settle();
                return true;
            });
            recorded(code, "lang-" + code + "-help.png");
            step(code + ": help card off", client -> {
                SimpleAccess.toggleHelp(page(client));
                settle();
                return true;
            });
            point(code + ": pointer on back block title",
                    client -> SimpleAccess.titlePoint(page(client), worn(Mount.TORSO_BACK)));
            recorded(code, "lang-" + code + "-title-hover.png");
            close();
        }
        step("finish", client -> {
            try {
                Files.writeString(client.gameDirectory.toPath().resolve("simple-ok.txt"),
                        "success=true\n" + String.join("\n", passed) + "\n");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            System.out.println("SIMPLE_PROBE_OK " + passed.size() + " steps languages");
            client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            client.stop();
            return true;
        });
    }

    // ---------------------------------------------------------------- 配方书

    private void planRecipes() {
        world(RECIPES_WORLD);
        language("zh_cn");
        step("know every recipe", client -> {
            client.options.guiScale().set(WIDE_GUI_SCALE);
            client.resizeGui();
            client.getConnection().sendCommand("recipe give @s *");
            settle();
            return true;
        });
        step("open crafting table", client -> {
            client.getConnection().sendCommand("vanilla-fixture craft");
            return true;
        });
        step("crafting page ready", client -> {
            if (!(client.gui.screen() instanceof CraftingScreen screen) || !ready(screen)) {
                return false;
            }
            requireMaterials(client, BAG_COBBLE, 0, 0);
            return true;
        });
        step("start film", client -> {
            away(client);
            var window = client.getWindow();
            int[] x = new int[1];
            int[] y = new int[1];
            GLFW.glfwGetWindowPos(window.handle(), x, y);
            SmokeRecorder.start(client.gameDirectory, recipesBefore ? "recipes-before" : "recipes", x[0], y[0],
                    window.getScreenWidth(), window.getScreenHeight());
            wait = FILM_TICKS;
            return true;
        });
        shot(recipesBefore ? "recipes-before-closed.png" : "recipes-00-closed.png");
        toggleBook("crafting table", true);
        craftableOnly("crafting table");
        if (recipesBefore) {
            step("furnace is not offered", client -> {
                require(recipe(client, Items.FURNACE) == null, "旧代码不算背包里的圆石，却列出了熔炉");
                return true;
            });
            awayFromPanel();
            shot("recipes-before-table.png");
            close();
            openInventoryWithBook();
            awayFromPanel();
            shot("recipes-before-inventory.png");
            finishRecipes();
            return;
        }
        step("furnace is offered from the bag", client -> {
            require(recipe(client, Items.FURNACE) != null, "背篓里有 32 个圆石，配方书应当列出熔炉");
            return true;
        });
        awayFromPanel();
        shot("recipes-01-offered.png");
        point("pointer on furnace", client -> recipe(client, Items.FURNACE));
        film("click furnace", () -> input.click(XInput.LEFT));
        step("one furnace laid out from the bag", client -> {
            requireMaterials(client, BAG_COBBLE - FURNACE_COBBLE, 0, FURNACE_COBBLE);
            require(client.player.containerMenu.getSlot(0).getItem().is(Items.FURNACE), "成品格里应当是熔炉");
            requireNotice(client, FURNACE_COBBLE);
            return true;
        });
        shot("recipes-02-one.png");
        // 配方书开着时右侧 3D 栏整栏收起（原有规则）；合上一次，让片子里看得到背篓少了 8 个。
        toggleBook("after one furnace", false);
        step("column is back beside the filled grid", client -> {
            require(SimpleAccess.shown(page(client)), "合上配方书以后右侧应当是随身容器栏");
            requireMaterials(client, BAG_COBBLE - FURNACE_COBBLE, 0, FURNACE_COBBLE);
            return true;
        });
        awayFromPanel();
        shot("recipes-02b-bag.png");
        step("notice is gone", client -> SimpleAccess.bagTakeNotice(page(client)).isEmpty());
        toggleBook("after showing the bag", true);
        point("pointer on furnace again", client -> recipe(client, Items.FURNACE));
        film("hold shift", () -> input.key(XInput.SHIFT, true));
        film("shift-click furnace", () -> input.click(XInput.LEFT));
        // 提示只留 60 刻：先核对、截图，再松开潜行键。
        step("all cobblestone laid out", client -> {
            requireMaterials(client, 0, 0, BAG_COBBLE);
            requireNotice(client, BAG_COBBLE - FURNACE_COBBLE);
            return true;
        });
        shot("recipes-03-all.png");
        film("release shift", () -> input.key(XInput.SHIFT, false));
        point("pointer on planks", client -> recipe(client, Items.OAK_PLANKS));
        film("click planks", () -> input.click(XInput.LEFT));
        step("cobblestone went back, one log came out", client -> {
            requireMaterials(client, 0, BAG_COBBLE, 0);
            require(inBags(Items.OAK_LOG) == BAG_LOGS - 1, "灵草囊里应当剩 3 根原木，实际 " + inBags(Items.OAK_LOG));
            require(client.player.containerMenu.getSlot(0).getItem().is(Items.OAK_PLANKS), "成品格里应当是木板");
            return true;
        });
        shot("recipes-04-switched.png");
        point("pointer on the result", client -> resultPoint(client));
        film("hold shift for the result", () -> input.key(XInput.SHIFT, true));
        film("shift-click the result", () -> input.click(XInput.LEFT));
        film("release shift after the result", () -> input.key(XInput.SHIFT, false));
        step("planks taken once", client -> {
            int planks = client.player.getInventory().countItem(Items.OAK_PLANKS);
            require(planks == PLANKS, "应当拿到 4 块木板，实际 " + planks);
            require(inBags(Items.OAK_LOG) == BAG_LOGS - 1, "只该用掉一根原木，囊里剩 " + inBags(Items.OAK_LOG));
            requireMaterials(client, 0, BAG_COBBLE, 0);
            return true;
        });
        awayFromPanel();
        shot("recipes-05-taken.png");
        close();
        // 随身合成格（E 页）走同一套：再点一次木板。
        openInventoryWithBook();
        point("pointer on planks on the inventory page", client -> recipe(client, Items.OAK_PLANKS));
        film("click planks on the inventory page", () -> input.click(XInput.LEFT));
        step("inventory grid filled from the bag", client -> {
            require(inBags(Items.OAK_LOG) == BAG_LOGS - 2, "囊里应当剩 2 根原木，实际 " + inBags(Items.OAK_LOG));
            require(client.player.containerMenu.getSlot(0).getItem().is(Items.OAK_PLANKS), "成品格里应当是木板");
            return true;
        });
        shot("recipes-06-inventory.png");
        finishRecipes();
    }

    private void finishRecipes() {
        step("finish", client -> {
            SmokeRecorder.stop();
            System.out.println("SIMPLE_PROBE_OK " + passed.size() + " steps " + (recipesBefore ? "recipes-before" : "recipes"));
            client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            client.stop();
            return true;
        });
    }

    /** 用真鼠标点配方书按钮，核对开合。 */
    private void toggleBook(String where, boolean open) {
        point(where + ": pointer on the book button", client -> {
            var at = (ScreenPosition) call(page(client), "getRecipeBookButtonPosition");
            return new double[] {at.x() + BOOK_BUTTON_WIDTH / 2.0, at.y() + BOOK_BUTTON_HEIGHT / 2.0};
        });
        film(where + ": click the book button", () -> input.click(XInput.LEFT));
        step(where + (open ? ": book open" : ": book closed"), client -> {
            require(book(client).isVisible() == open, open ? "配方书没打开" : "配方书没合上");
            return true;
        });
    }

    /** 按 B 开 E 页；工作台里开着的配方书会沿用过来，这时右侧不出 3D 栏，所以不走 openByKey 的核对。 */
    private void openInventoryWithBook() {
        act("tap open key with the book remembered", () -> input.tap(KEY_B));
        step("inventory page ready with the book", client -> {
            if (!(client.gui.screen() instanceof InventoryScreen screen) || !ready(screen)) {
                return false;
            }
            require(book(client).isVisible(), "E 页应当沿用开着的配方书");
            return true;
        });
    }

    private void craftableOnly(String where) {
        point(where + ": pointer on the craftable filter",
                client -> centre((AbstractWidget) field(book(client), "filterButton")));
        film(where + ": click the craftable filter", () -> input.click(XInput.LEFT));
        step(where + ": only craftable recipes", client -> {
            require((Boolean) ((CycleButton<?>) field(book(client), "filterButton")).getValue(), "没切到只看能做的");
            return true;
        });
    }

    /** 做一次输入，停够录像要的时间。 */
    private void film(String name, Runnable action) {
        act(name, action);
        step(name + ": hold for the film", client -> {
            SmokeRecorder.mark(name);
            wait = FILM_TICKS;
            return true;
        });
    }

    /** 圆石在背包、物品栏、合成格里各有多少；三处加起来一直是 BAG_COBBLE。 */
    private static void requireMaterials(Minecraft client, int bags, int carried, int grid) {
        int laid = 0;
        for (var slot : client.player.containerMenu.slots) {
            if (slot.container instanceof CraftingContainer && slot.getItem().is(Items.COBBLESTONE)) {
                laid += slot.getItem().getCount();
            }
        }
        require(inBags(Items.COBBLESTONE) == bags && carried(client) == carried && laid == grid,
                "圆石应当是背包 " + bags + "、物品栏 " + carried + "、合成格 " + grid + "，实际 "
                        + inBags(Items.COBBLESTONE) + "、" + carried(client) + "、" + laid);
    }

    /** 配方书取料以后窗口下方那一行：件数要和真从背包里拿走的一样。 */
    private static void requireNotice(Minecraft client, int count) {
        String notice = SimpleAccess.bagTakeNotice(page(client));
        require(notice.equals("已从背包取用 " + count + " 件材料"), "取料提示不对：「" + notice + "」");
    }

    private static int inBags(Item kind) {
        return volume().state().getItemsList().stream().map(item -> volume().stack(item.getId()))
                .filter(stack -> stack.is(kind)).mapToInt(ItemStack::getCount).sum();
    }

    private static RecipeBookComponent<?> book(Minecraft client) {
        return (RecipeBookComponent<?>) field(page(client), "recipeBookComponent");
    }

    /** 这一页上成品是 kind 的配方按钮中心；没列出来返回 null。 */
    private static double[] recipe(Minecraft client, Item kind) {
        var buttons = (List<?>) field(field(book(client), "recipeBookPage"), "buttons");
        for (Object button : buttons) {
            var widget = (RecipeButton) button;
            if (widget.visible && widget.getDisplayStack().is(kind)) {
                return centre(widget);
            }
        }
        return null;
    }

    private static double[] resultPoint(Minecraft client) {
        var host = (dev.kizuna.bs3d.vanilla.client.StationHost) page(client);
        var slot = page(client).getMenu().getSlot(0);
        return new double[] {host.stationLeft() + slot.x + SLOT_CENTRE, host.stationTop() + slot.y + SLOT_CENTRE};
    }

    private static double[] centre(AbstractWidget widget) {
        return new double[] {widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0};
    }

    /** 原版配方书没有公开控件位置，验收从字段里读；字段改名会直接抛异常。 */
    private static Object field(Object owner, String name) {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException missing) {
                // 往父类找。
            } catch (IllegalAccessException failure) {
                throw new IllegalArgumentException(failure);
            }
        }
        throw new IllegalArgumentException(owner.getClass() + " 没有字段 " + name);
    }

    private static Object call(Object owner, String name) {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method.invoke(owner);
            } catch (NoSuchMethodException missing) {
                // 往父类找。
            } catch (ReflectiveOperationException failure) {
                throw new IllegalArgumentException(failure);
            }
        }
        throw new IllegalArgumentException(owner.getClass() + " 没有方法 " + name);
    }

    /** 换界面语言并等资源重载完；和玩家在语言设置里点选走同一条路。 */
    private void language(String code) {
        java.util.concurrent.CompletableFuture<?>[] reload = new java.util.concurrent.CompletableFuture<?>[1];
        step("language " + code, client -> {
            client.options.languageCode = code;
            client.getLanguageManager().setSelected(code);
            reload[0] = client.reloadResourcePacks();
            return true;
        });
        step("language " + code + " loaded", client -> {
            if (!reload[0].isDone() || client.gui.overlay() != null) {
                return false;
            }
            require(client.getLanguageManager().getSelected().equals(code), "语言没换成 " + code);
            settle();
            return true;
        });
    }

    /** 截一张图，同时把这几帧画出来的字记下；英文下核对没有汉字，中文下核对确实画了汉字（证明记录有效）。 */
    private void recorded(String code, String name) {
        step("record text " + name, client -> {
            DrawnText.start();
            frameGate = frames + SETTLE_FRAMES;
            return true;
        });
        shot(name);
        step("check text " + name, client -> {
            List<String> texts = DrawnText.stop();
            require(!texts.isEmpty(), name + "：一段字都没记到");
            try {
                Files.writeString(client.gameDirectory.toPath().resolve("screenshots").resolve(name + ".txt"),
                        String.join("\n", texts) + "\n");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            if (code.equals("zh_cn")) {
                require(texts.stream().anyMatch(text -> HAN.matcher(text).find()), name + "：中文下却没画出汉字，记录没接上");
                return true;
            }
            var titles = volume().state().getContainersList().stream()
                    .map(dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container::getTitle).toList();
            List<String> bad = new ArrayList<>();
            for (String text : texts) {
                var runs = HAN.matcher(text);
                while (runs.find()) {
                    String run = runs.group();
                    if (titles.stream().noneMatch(title -> title.contains(run))) {
                        bad.add(text);
                        break;
                    }
                }
            }
            require(bad.isEmpty(), name + "：英文下画出了汉字：" + bad);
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

    // ---------------------------------------------------------------- 滚轮高亮和按数量取出

    /**
     * 物品栏还有空位时：鼠标停在背篓的内景上滚滚轮，在这一块的物品之间换高亮；高亮到圆石后右键出数量条，
     * 拖滑块、打数字、滚轮加减、Esc 和「取消」都不动库存，回车和「取出」按所选数量取。全程是真的滚轮、鼠标键和键盘。
     */
    private void wheelAndQuantity() {
        step("choose the stack for wheel and quantity", client -> {
            for (var item : volume().state().getItemsList()) {
                if (volume().stack(item.getId()).is(Items.COBBLESTONE)) {
                    wheelItem = item.getId();
                    wheelContainer = item.getContainer();
                    wheelFull = volume().stack(wheelItem).getCount();
                    require(wheelFull >= WHEEL_MIN_COUNT, "夹具里的圆石应当不少于 " + WHEEL_MIN_COUNT + " 个，实际 "
                            + wheelFull);
                    require(wheelContainer.equals(worn(Mount.TORSO_BACK)), "夹具里的圆石应当在背篓里");
                    return true;
                }
            }
            throw new IllegalStateException("夹具里应当有一组圆石");
        });
        point("pointer in the basket well", client -> SimpleAccess.wellPoint(page(client), wheelContainer));
        step("nothing picked before the wheel turns", client -> {
            require(SimpleAccess.picked(page(client)).isEmpty(), "还没滚滚轮时不该有高亮");
            return true;
        });
        op("hover");
        act("wheel down once", () -> input.click(XInput.WHEEL_DOWN));
        step("wheel down picks the first item", client -> {
            var order = SimpleAccess.pickOrder(page(client), wheelContainer);
            require(order.size() > 2, "背篓里应当有三件以上的东西，实际 " + order.size());
            require(order.getFirst().equals(SimpleAccess.picked(page(client))),
                    "第一次往下滚应当高亮这一块的第一件，实际高亮的是 " + SimpleAccess.picked(page(client)));
            return true;
        });
        op("pick-first");
        act("wheel up once", () -> input.click(XInput.WHEEL_UP));
        step("wheel up wraps to the last item", client -> {
            var order = SimpleAccess.pickOrder(page(client), wheelContainer);
            require(order.getLast().equals(SimpleAccess.picked(page(client))),
                    "在第一件上往上滚应当绕到最后一件，实际高亮的是 " + SimpleAccess.picked(page(client)));
            return true;
        });
        op("pick-last");
        wheelTo("wheel down to the cobblestone", () -> wheelItem);
        step("picking moves nothing", client -> {
            requireCounts(client, wheelFull, 0);
            require(!SimpleAccess.takeOpen(page(client)), "只滚滚轮不该出数量条");
            return true;
        });
        shot("flat-wheel-pick.png");
        sweep("wheel-pick");
        step("pick survives the style changes", client -> {
            require(wheelItem.equals(SimpleAccess.picked(page(client))), "换界面风格不该丢掉滚轮高亮");
            return true;
        });
        op("pick-stack");

        // 右键高亮的那一件：出数量条，默认整组。
        act("right-click the picked stack", () -> input.click(XInput.RIGHT));
        step("quantity bar opens on the whole stack", client -> {
            requireBar(client, wheelFull, wheelFull);
            require(!SimpleAccess.takeFixed(page(client)), "一组圆石的数量应当可以改");
            String name = volume().stack(wheelItem).getHoverName().getString();
            require(name.equals(SimpleAccess.takeName(page(client))),
                    "数量条上应当写着「" + name + "」，实际：" + SimpleAccess.takeName(page(client)));
            requireCounts(client, wheelFull, 0);
            return true;
        });
        shot("flat-take-bar.png");
        sweep("take-bar");
        op("bar-open");

        // 按住滑块拖：最左是 1 个，最右是整组，中间是一半上下；松开以后再挪鼠标不改数量。
        point("pointer on the slider middle", client -> SimpleAccess.takeSliderPoint(page(client), 0.5));
        act("press on the slider", () -> input.button(XInput.LEFT, true));
        step("pressing sets about half", client -> {
            requireHalf(client);
            return true;
        });
        point("drag to the left end", client -> SimpleAccess.takeSliderPoint(page(client), 0));
        step("left end is one", client -> {
            requireBar(client, 1, wheelFull);
            return true;
        });
        op("slide-one");
        point("drag to the right end", client -> SimpleAccess.takeSliderPoint(page(client), 1));
        step("right end is the whole stack", client -> {
            requireBar(client, wheelFull, wheelFull);
            return true;
        });
        op("slide-all");
        point("drag back to the middle", client -> SimpleAccess.takeSliderPoint(page(client), 0.5));
        act("release the slider", () -> input.button(XInput.LEFT, false));
        point("move with the button up", client -> SimpleAccess.takeSliderPoint(page(client), 0));
        step("moving with the button up changes nothing", client -> {
            requireHalf(client);
            return true;
        });
        op("slide-half");

        // 打数字：拖过滑块以后第一个数字是替换，后面的接在后头；退格删一位。滚轮往上加一个、往下减一个。
        key("type 1", KEY_DIGIT_0 + 1);
        key("type 2", KEY_DIGIT_0 + 2);
        step("typed twelve", client -> {
            requireBar(client, 12, wheelFull);
            return true;
        });
        op("typed-12");
        key("backspace", KEY_BACKSPACE);
        key("type 0", KEY_DIGIT_0);
        step("backspace then zero makes ten", client -> {
            requireBar(client, TYPED_COUNT, wheelFull);
            return true;
        });
        act("wheel down on the bar", () -> input.click(XInput.WHEEL_DOWN));
        act("wheel down on the bar again", () -> input.click(XInput.WHEEL_DOWN));
        act("wheel up on the bar", () -> input.click(XInput.WHEEL_UP));
        step("wheel took two off and put one back", client -> {
            requireBar(client, TYPED_COUNT - 1, wheelFull);
            return true;
        });
        op("wheel-9");

        // Esc 只收数量条：页面还开着，库存没动，高亮还在。
        point("pointer back in the well", client -> SimpleAccess.wellPoint(page(client), wheelContainer));
        key("escape closes the bar", XInput.ESCAPE);
        step("escape closed only the bar", client -> {
            require(client.gui.screen() instanceof InventoryScreen, "数量条开着时按 Esc 不该把背包页关掉");
            require(!SimpleAccess.takeOpen(page(client)), "按 Esc 应当收起数量条");
            require(wheelItem.equals(SimpleAccess.picked(page(client))), "收起数量条以后高亮应当还在");
            requireCounts(client, wheelFull, 0);
            return true;
        });
        op("escaped");

        // 再开一次，打 10 回车：取走 10 个，剩下的留在原处，页面不关。
        act("right-click again", () -> input.click(XInput.RIGHT));
        step("bar opens on the whole stack again", client -> {
            requireBar(client, wheelFull, wheelFull);
            return true;
        });
        key("type 1 again", KEY_DIGIT_0 + 1);
        key("type 0 again", KEY_DIGIT_0);
        op("typed-10");
        confirmByEnter("enter takes ten");
        step("ten taken, the rest stays", client -> {
            requireCounts(client, wheelFull - TYPED_COUNT, TYPED_COUNT);
            require(!SimpleAccess.takeOpen(page(client)), "取出以后数量条应当收起");
            require(client.gui.screen() instanceof InventoryScreen && SimpleAccess.shown(page(client)),
                    "按数量取出以后背包页应当还开着");
            return true;
        });
        op("took-10");

        // 「取消」按钮：收起，不动库存。
        wheelTo("pick the cobblestone for cancel", () -> wheelItem);
        act("right-click for cancel", () -> input.click(XInput.RIGHT));
        step("bar opens on what is left", client -> {
            requireBar(client, wheelFull - TYPED_COUNT, wheelFull - TYPED_COUNT);
            return true;
        });
        point("pointer on cancel", client -> SimpleAccess.takeButtonPoint(page(client), false /* confirm */));
        op("on-cancel");
        act("click cancel", () -> input.click(XInput.LEFT));
        step("cancel closed the bar and moved nothing", client -> {
            require(!SimpleAccess.takeOpen(page(client)), "点「取消」应当收起数量条");
            requireCounts(client, wheelFull - TYPED_COUNT, TYPED_COUNT);
            return true;
        });

        // 「取出」按钮：滑块点到最左，取 1 个。
        point("pointer back in the well for the button", client -> SimpleAccess.wellPoint(page(client), wheelContainer));
        wheelTo("pick the cobblestone for the button", () -> wheelItem);
        act("right-click for the button", () -> input.click(XInput.RIGHT));
        point("pointer on the slider left end", client -> SimpleAccess.takeSliderPoint(page(client), 0));
        act("click the slider left end", () -> input.click(XInput.LEFT));
        step("a click on the slider sets one", client -> {
            requireBar(client, BUTTON_COUNT, wheelFull - TYPED_COUNT);
            return true;
        });
        point("pointer on take", client -> SimpleAccess.takeButtonPoint(page(client), true /* confirm */));
        op("on-take");
        step("click take", client -> {
            input.click(XInput.LEFT);
            wait = QUICK_TICKS;
            return true;
        });
        step("click take: reply arrived", client -> !VanillaClient.instance().busy());
        step("one more taken by the button", client -> {
            requireCounts(client, wheelFull - TYPED_COUNT - BUTTON_COUNT, TYPED_COUNT + BUTTON_COUNT);
            require(!SimpleAccess.takeOpen(page(client)), "取出以后数量条应当收起");
            return true;
        });
        op("took-1");

        // 高亮到内层容器本身：数量条只有整件，滑块和数字框不可改。
        point("pointer back in the well for the inner pouch", client -> SimpleAccess.wellPoint(page(client), wheelContainer));
        wheelTo("wheel to the inner pouch", SimpleProbe::child);
        act("right-click the picked inner pouch", () -> input.click(XInput.RIGHT));
        step("a container is taken whole", client -> {
            require(SimpleAccess.takeOpen(page(client)) && child().equals(SimpleAccess.takeItem(page(client))),
                    "右键高亮的内层容器应当出它的数量条");
            require(SimpleAccess.takeFixed(page(client)), "容器本身只能整件取，数量应当不可改");
            return true;
        });
        key("type on the fixed bar", KEY_DIGIT_0 + 5);
        step("typing does not change a fixed bar", client -> {
            requireBar(client, 1, 1);
            return true;
        });
        shot("flat-take-whole.png");
        op("whole");
        key("escape closes the fixed bar", XInput.ESCAPE);
        step("fixed bar closed", client -> !SimpleAccess.takeOpen(page(client)));

        // 鼠标离开这一块，高亮就没了。
        awayFromPanel();
        step("pick cleared after the pointer leaves", client -> {
            require(SimpleAccess.picked(page(client)).isEmpty(), "鼠标离开这一块以后不该还留着高亮");
            return true;
        });

        // 没有高亮时右键内层容器：还是展开、收起它的块。内层容器压在背篓底层，被上面的东西挡得一点不露时点不到，
        // 这一小段就不做，并在日志里写明；小三角那一段不受影响。
        step("find the inner pouch in the well", client -> {
            double[] gui = SimpleAccess.visiblePoint(page(client), child());
            innerVisible = gui != null;
            if (!innerVisible) {
                System.out.println("SIMPLE_PROBE skipped right-click on the inner pouch: it is fully covered");
                return true;
            }
            moveTo(client, gui);
            settle();
            return true;
        });
        step("right-click the inner pouch without a pick", client -> {
            if (innerVisible) {
                input.click(XInput.RIGHT);
                settle();
            }
            return true;
        });
        step("inner block folded", client -> {
            if (!innerVisible) {
                return true;
            }
            require(!SimpleAccess.takeOpen(page(client)), "没有高亮时右键不该出数量条");
            require(!SimpleAccess.blocks(page(client)).contains(child()), "没有高亮时右键内层容器应当收起它的块");
            return true;
        });
        step("right-click the inner pouch again", client -> {
            if (innerVisible) {
                input.click(XInput.RIGHT);
                settle();
            }
            return true;
        });
        step("inner block unfolded", client -> {
            require(SimpleAccess.blocks(page(client)).contains(child()), "再右键一次应当展开它的块");
            return true;
        });

        // 标题旁的小三角：左键收起、展开这一块里的内层容器。
        point("pointer on the expand glyph", client -> SimpleAccess.expandPoint(page(client), wheelContainer));
        act("click the expand glyph", () -> input.click(XInput.LEFT));
        step("glyph folded the inner block", client -> {
            require(!SimpleAccess.blocks(page(client)).contains(child()), "点小三角应当收起内层容器的块");
            return true;
        });
        op("glyph-folded");
        act("click the expand glyph again", () -> input.click(XInput.LEFT));
        step("glyph unfolded the inner block", client -> {
            require(SimpleAccess.blocks(page(client)).contains(child()), "再点小三角应当展开内层容器的块");
            return true;
        });
        awayFromPanel();
    }

    /**
     * 物品栏塞满、圆石那堆只差几个就满时：整组取放不下，整笔拒绝，原因里写最多还能放几个，库存不动；
     * 把数量改成正好那么多就取得出来。
     */
    private void countRejected() {
        step("leave room for a few", client -> {
            client.getConnection().sendCommand("vanilla-fixture tight");
            return true;
        });
        step("inventory is full except a few in one stack", client -> {
            require(client.player.getInventory().getFreeSlot() < 0, "物品栏应当没有空格");
            return carried(client) == Items.COBBLESTONE.getDefaultMaxStackSize() - VanillaFixture.TIGHT_ROOM;
        });
        int stored = TYPED_COUNT + BUTTON_COUNT;
        point("pointer in the well with a tight inventory", client -> SimpleAccess.wellPoint(page(client), wheelContainer));
        wheelTo("pick the cobblestone with a tight inventory", () -> wheelItem);
        act("right-click with a tight inventory", () -> input.click(XInput.RIGHT));
        step("bar opens on what is left in the basket", client -> {
            requireBar(client, wheelFull - stored, wheelFull - stored);
            return true;
        });
        confirmByEnter("enter asks for more than fits");
        step("whole take rejected with the room in the reason", client -> {
            require(volume().stack(wheelItem).getCount() == wheelFull - stored,
                    "放不下所选的数量应当整笔拒绝，容器里应当还是 " + (wheelFull - stored) + " 个");
            require(carried(client) == Items.COBBLESTONE.getDefaultMaxStackSize() - VanillaFixture.TIGHT_ROOM,
                    "被拒绝以后物品栏里的圆石不该变，实际 " + carried(client));
            require(ROOM_LEFT.equals(VanillaClient.instance().rejection().detail()),
                    "拒绝原因应当是「" + ROOM_LEFT + "」，实际：" + VanillaClient.instance().rejection().detail());
            require(ROOM_LEFT.equals(SimpleAccess.status(page(client))),
                    "状态行应当写着原因，实际：" + SimpleAccess.status(page(client)));
            return true;
        });
        step("the list stays above the reason", client -> {
            int bottom = SimpleAccess.listBottom(page(client));
            int top = SimpleAccess.statusTop(page(client));
            require(bottom > 0, "高亮还在，悬停清单应当画着");
            require(bottom <= top, "悬停清单盖住了状态行：清单下沿 " + bottom + "，状态行上沿 " + top);
            return true;
        });
        shot("flat-take-reject.png");
        op("rejected");
        wheelTo("pick the cobblestone after the rejection", () -> wheelItem);
        act("right-click after the rejection", () -> input.click(XInput.RIGHT));
        key("type the room", KEY_DIGIT_0 + VanillaFixture.TIGHT_ROOM);
        step("typed the room", client -> {
            requireBar(client, VanillaFixture.TIGHT_ROOM, wheelFull - stored);
            return true;
        });
        op("typed-room");
        confirmByEnter("enter takes what fits");
        step("exactly the room was taken", client -> {
            require(volume().stack(wheelItem).getCount() == wheelFull - stored - VanillaFixture.TIGHT_ROOM,
                    "容器里应当剩 " + (wheelFull - stored - VanillaFixture.TIGHT_ROOM) + " 个，实际 "
                            + volume().stack(wheelItem).getCount());
            require(carried(client) == Items.COBBLESTONE.getDefaultMaxStackSize(),
                    "物品栏里那堆圆石应当正好满，实际 " + carried(client));
            return true;
        });
        op("took-room");
        awayFromPanel();
        step("count reason fades out", client -> SimpleAccess.status(page(client)).isEmpty());
    }

    /** 滚轮一格一格往下滚，直到高亮的是 target 给的那件；指针要已经在那一块的内景上。 */
    private void wheelTo(String name, Supplier<String> target) {
        int[] turns = new int[1];
        step(name, client -> {
            if (target.get().equals(SimpleAccess.picked(page(client)))) {
                settle();
                return true;
            }
            if (turns[0]++ > WHEEL_TURNS_MAX) {
                // 不用 IllegalStateException：那一种会被当成「还没到」再等半分钟。
                throw new IllegalArgumentException(name + "：滚了 " + WHEEL_TURNS_MAX + " 格也没有高亮到 " + target.get()
                        + "，现在高亮的是 " + SimpleAccess.picked(page(client)));
            }
            input.click(XInput.WHEEL_DOWN);
            wait = SETTLE_TICKS;
            return false;
        });
    }

    private void key(String name, int keysym) {
        act(name, () -> input.tap(keysym));
    }

    /** 数量条开着时按回车，等服务端的回执。等的刻数短，被拒绝时原因还没淡出就能截到。 */
    private void confirmByEnter(String name) {
        step(name + ": press enter", client -> {
            input.tap(KEY_RETURN);
            wait = QUICK_TICKS;
            return true;
        });
        step(name + ": reply arrived", client -> !VanillaClient.instance().busy());
    }

    /** 存一张操作过程图，并把这时指针在窗口里的位置打进日志；接操作片子时按这个位置把指针画上去（截图里没有指针）。 */
    private void op(String label) {
        String name = String.format("op-%02d-%s.png", ++ops, label);
        shot(name);
        step("pointer logged for " + name, client -> {
            System.out.println("SIMPLE_PROBE op " + name + " " + pointerX + " " + pointerY);
            return true;
        });
    }

    private void requireBar(Minecraft client, int value, int max) {
        var screen = page(client);
        require(SimpleAccess.takeOpen(screen), "数量条应当开着");
        require(SimpleAccess.takeMax(screen) == max, "数量条最多应当是 " + max + "，实际 " + SimpleAccess.takeMax(screen));
        require(SimpleAccess.takeValue(screen) == value,
                "数量条上应当是 " + value + "，实际 " + SimpleAccess.takeValue(screen));
    }

    /** 滑块在正中间时数量是一半上下：指针落在整像素上，允许差一个。 */
    private void requireHalf(Minecraft client) {
        var screen = page(client);
        require(SimpleAccess.takeOpen(screen), "数量条应当开着");
        int half = 1 + Math.round((wheelFull - 1) / 2f);
        require(Math.abs(SimpleAccess.takeValue(screen) - half) <= 1,
                "滑块在中间时数量应当在 " + half + " 上下，实际 " + SimpleAccess.takeValue(screen));
    }

    /** 那组圆石在容器里和物品栏里各有多少。 */
    private void requireCounts(Minecraft client, int stored, int carried) {
        require(volume().stack(wheelItem).getCount() == stored,
                "容器里的圆石应当是 " + stored + " 个，实际 " + volume().stack(wheelItem).getCount());
        require(carried(client) == carried, "物品栏里的圆石应当是 " + carried + " 个，实际 " + carried(client));
    }

    private static int carried(Minecraft client) {
        return client.player.getInventory().countItem(Items.COBBLESTONE);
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
            // 圆石留给滚轮和数量条那一段，这里不动它。
            if (!container && !volume().stack(item.getId()).is(Items.COBBLESTONE)
                    && SimpleAccess.itemPoint(screen, item.getId()) != null) {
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
        pointerX = 2;
        pointerY = window.getScreenHeight() - 2;
        input.move(x[0] + pointerX, y[0] + pointerY);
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
            moveTo(client, gui);
            settle();
            return true;
        });
    }

    /** 指针挪到 GUI 坐标 gui 这一点上。 */
    private void moveTo(Minecraft client, double[] gui) {
        var window = client.getWindow();
        int[] x = new int[1];
        int[] y = new int[1];
        GLFW.glfwGetWindowPos(window.handle(), x, y);
        int scale = window.getGuiScale();
        pointerX = (int) Math.round(gui[0] * scale);
        pointerY = (int) Math.round(gui[1] * scale);
        input.move(x[0] + pointerX, y[0] + pointerY);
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
                releaseHeld();
                throw failure;
            } catch (RuntimeException failure) {
                releaseHeld();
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

    private void releaseHeld() {
        input.key(KEY_B, false);
        input.key(XInput.SHIFT, false);
        input.button(XInput.LEFT, false);
        SmokeRecorder.stop();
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
