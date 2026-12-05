package dev.kizuna.bs3d.vanilla.smoke;

import com.google.protobuf.ByteString;
import com.google.protobuf.UnknownFieldSet;

import dev.kizuna.backpack3d.client.InteriorRenderer;
import dev.kizuna.backpack3d.client.VolumeModule;
import dev.kizuna.backpack3d.client.WornPreview;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import dev.kizuna.bs3d.vanilla.client.StationHost;
import dev.kizuna.bs3d.vanilla.client.StationLayout;
import dev.kizuna.bs3d.vanilla.client.StationPanel;
import dev.kizuna.bs3d.vanilla.client.VanillaClient;
import dev.kizuna.bs3d.vanilla.protocol.VanillaMessages;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.ActionRequest;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.BagDestination;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.PlayerSlot;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.Status;
import dev.kizuna.inventoryui.client.InventoryUiClient;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 实际网络、原版 AbstractContainerMenu、输入与渲染验收；测试反射只用于获取场景命中点。 */
public final class VanillaSmokeClient implements ClientModInitializer {
    private static final String WORLD = "vanilla-smoke";
    private static final long TIMEOUT_MILLIS = 240_000;
    private static final int SETTLE_TICKS = 25;

    private enum Stage {
        CONNECT,
        INITIAL,
        OPENED,
        HAND_PLACED,
        CRAFTED,
        OFFHAND,
        BAG_SETTLE,
        CANCELLING,
        REOPEN,
        REOPEN_SETTLE,
        LOGS_PLACED,
        PLANKS_CURSOR,
        STORED,
        REPLAYED,
        FORGED_MENU,
        FORGED_CURSOR,
        FORGED_SLOT,
        FORGED_FIELDS,
        FURNACE_OPEN,
        FURNACE,
        FURNACE_CURSOR,
        FURNACE_HAND,
        CHEST_OPEN,
        CHEST,
        CHEST_CURSOR,
        CHEST_STORED,
        INSTANT_INPUTS,
        SAVING,
        RESTART,
        RESTORED,
        FINISHED
    }

    private Stage stage = Stage.CONNECT;
    private long started;
    private Stage logged;
    private int settle;
    private boolean integrated;
    private String bag;
    private ActionRequest storedRequest;
    private CompletableFuture<Boolean> replay;
    private final InstantMenuProbe instantProbe = new InstantMenuProbe();

    @Override
    public void onInitializeClient() {
        if (System.getProperty(InputProbe.PROPERTY) != null) {
            // 手势探针单独跑，常规冒烟不插手。
            return;
        }
        integrated = System.getProperty("vanilla.smoke.mode", "dedicated").equals("integrated");
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft client) {
        // 每阶段等真实状态后再推进，失败日志保留具体阶段和服务端业务说明。
        if (started == 0) {
            started = System.currentTimeMillis();
        }
        var addon = VanillaClient.instance();
        if (logged != stage) {
            logged = stage;
            System.out.println("VANILLA_SMOKE_STAGE " + stage);
        }
        if (System.currentTimeMillis() - started > TIMEOUT_MILLIS) {
            throw new IllegalStateException(
                    "验收超时："
                            + stage
                            + " / "
                            + addon.state()
                            + " / "
                            + addon.detail()
                            + " protocol="
                            + InventoryUiClient.runtime().protocolError());
        }
        if (client.gui.screen() instanceof AccessibilityOnboardingScreen) {
            client.gui.setScreen(new TitleScreen());
        }
        if (stage == Stage.CONNECT
                && client.gui.screen() instanceof TitleScreen
                && client.gui.overlay() == null) {
            stage = Stage.INITIAL;
            if (integrated) {
                var info =
                        new LevelSettings(
                                WORLD,
                                GameType.SURVIVAL,
                                new LevelSettings.DifficultySettings(
                                        Difficulty.PEACEFUL, false /* hardcore */, false /* locked */),
                                true /* allowCommands */,
                                WorldDataConfiguration.DEFAULT);
                client.createWorldOpenFlows()
                        .createFreshLevel(
                                WORLD,
                                info,
                                new WorldOptions(1L, false, false),
                                registry ->
                                        registry.lookupOrThrow(Registries.WORLD_PRESET)
                                                .getOrThrow(WorldPresets.FLAT)
                                                .value()
                                                .createWorldDimensions(),
                                new TitleScreen());
            } else {
                String address = System.getProperty("vanilla.smoke.address", "127.0.0.1:25584");
                ConnectScreen.startConnecting(
                        new TitleScreen(),
                        client,
                        ServerAddress.parseString(address),
                        new ServerData("Vanilla smoke", address, ServerData.Type.OTHER),
                        false,
                        null);
            }
        }
        if (stage == Stage.RESTART && client.player == null && client.gui.overlay() == null) {
            stage = Stage.RESTORED;
            client.createWorldOpenFlows().openWorld(WORLD, () -> client.gui.setScreen(new TitleScreen()));
            return;
        }
        if (client.player == null || addon == null || !addon.volume().ready()) {
            return;
        }
        client.gui.toastManager().clear();
        var volume = addon.volume();
        var screen = client.gui.screen() instanceof AbstractContainerScreen<?> handled ? handled : null;
        boolean ready =
                screen != null
                        && addon.ready(screen)
                        && ((StationHost) screen).stationPanel() != null;
        switch (stage) {
            case INITIAL -> {
                if (volume.state().getRevision() != 1) {
                    return;
                }
                require(integrated == client.isLocalServer(), "运行模式错误");
                // 这套冒烟对着手动内景做拖放；简化视图另有 SimpleProbe。
                volume.bagView(dev.kizuna.backpack3d.client.BagView.VOLUME);
                bag =
                        volume.state().getContainersList().stream()
                                .filter(Container::getWorn)
                                .findFirst()
                                .orElseThrow()
                                .getId();
                command(client, "craft");
                stage = Stage.OPENED;
            }
            case OPENED -> {
                if (!ready || ++settle < SETTLE_TICKS) {
                    return;
                }
                require(panel(screen).enabled(), "原版页面没有启用附属场景");
                panel(screen).open(bag);
                dragHand(screen, 0, 1);
                stage = Stage.HAND_PLACED;
            }
            case HAND_PLACED -> {
                if (addon.busy()
                        || screen.getMenu().getSlot(1).getItem().getCount() != 2) {
                    return;
                }
                // 槽位点击有客户端预测，配方结果必须等服务端同步，不能把预测当完成。
                if (screen.getMenu().getSlot(0).getItem().isEmpty()) {
                    return;
                }
                require(client.player.getMainHandItem().isEmpty(), "拖动后主手没有清空");
                require(
                        screen.getMenu().getSlot(0).getItem().is(Items.IRON_NUGGET),
                        "原版配方没有计算结果");
                nativeClick(client, screen, 0, ContainerInput.PICKUP);
                stage = Stage.CRAFTED;
            }
            case CRAFTED -> {
                var cursor = screen.getMenu().getCarried();
                if (!cursor.is(Items.IRON_NUGGET)) {
                    return;
                }
                require(cursor.getCount() == 9, "原版合成结果数量错误");
                require(
                        screen.getMenu().getSlot(1).getItem().getCount() == 1,
                        "原版合成没有正确扣料");
                clickBody(addon, screen, 40);
                stage = Stage.OFFHAND;
            }
            case OFFHAND -> {
                if (addon.busy() || !client.player.getOffhandItem().is(Items.IRON_NUGGET)) {
                    return;
                }
                require(client.player.getOffhandItem().getCount() == 9, "合成物没有放入副手");
                nativeClick(client, screen, 1, ContainerInput.QUICK_MOVE);
                settle = 0;
                stage = Stage.BAG_SETTLE;
            }
            case BAG_SETTLE -> {
                if (++settle < SETTLE_TICKS) {
                    return;
                }
                screenshot(client, "crafting.png");
                dragBag(screen, 0, bag);
                stage = Stage.CANCELLING;
            }
            case CANCELLING -> {
                if (addon.state().getStatus() != Status.REJECTED) {
                    return;
                }
                require(volume.state().getRevision() == 1, "拒绝结果槽位改变了背包");
                require(screen.getMenu().getCarried().isEmpty(), "拒绝结果槽位改变了光标");
                screen.keyPressed(new KeyEvent(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0));
                stage = Stage.REOPEN;
            }
            case REOPEN -> {
                if (client.gui.screen() != null || addon.state().getSyncId() != 0) {
                    return;
                }
                require(volume.state().getRevision() == 1, "ESC 关闭改变了被拒绝的库存");
                command(client, "craft");
                settle = 0;
                stage = Stage.REOPEN_SETTLE;
            }
            case REOPEN_SETTLE -> {
                if (!ready) {
                    return;
                }
                if (settle++ == 0) {
                    panel(screen).open(bag);
                }
                if (settle < SETTLE_TICKS) {
                    return;
                }
                dragBag(screen, 1, bag);
                stage = Stage.LOGS_PLACED;
            }
            case LOGS_PLACED -> {
                if (addon.busy() || volume.state().getRevision() != 2) {
                    return;
                }
                var logs = screen.getMenu().getSlot(1).getItem();
                if (!logs.is(Items.OAK_LOG)) {
                    return;
                }
                if (!screen.getMenu().getSlot(0).getItem().is(Items.OAK_PLANKS)) {
                    return;
                }
                require(logs.getCount() == 4, "背包拖放丢失物品");
                nativeClick(client, screen, 0, ContainerInput.PICKUP);
                stage = Stage.PLANKS_CURSOR;
            }
            case PLANKS_CURSOR -> {
                if (!screen.getMenu().getCarried().is(Items.OAK_PLANKS)) {
                    return;
                }
                require(screen.getMenu().getCarried().getCount() == 4, "原版木板配方结果错误");
                addon.action(
                        screen,
                        request -> {
                            request.setStoreCursor(destination(bag, 0));
                            storedRequest = request.build();
                        });
                stage = Stage.STORED;
            }
            case STORED -> {
                if (addon.busy() || volume.state().getRevision() != 3) {
                    return;
                }
                require(screen.getMenu().getCarried().isEmpty(), "存入没有清空光标");
                replay =
                        InventoryUiClient.runtime()
                                .protocol()
                                .request(
                                        VanillaMessages.ACTION,
                                        storedRequest,
                                        System.currentTimeMillis())
                                .thenApply(result -> result.accepted());
                stage = Stage.REPLAYED;
            }
            case REPLAYED -> {
                if (!replay.isDone()) {
                    return;
                }
                require(replay.join() && volume.state().getRevision() == 3, "重放重复提交了库存");
                addon.action(
                        screen,
                        request -> request.setMenu(UUID.randomUUID().toString()).setTakeItem(bag));
                stage = Stage.FORGED_MENU;
            }
            case FORGED_MENU -> {
                if (addon.busy()) {
                    return;
                }
                require(addon.state().getStatus() == Status.REJECTED, "接受了伪造页面身份");
                addon.action(
                        screen,
                        request ->
                                request.setCursorFingerprint(ByteString.copyFrom(new byte[32]))
                                        .setTakeItem(bag));
                stage = Stage.FORGED_CURSOR;
            }
            case FORGED_CURSOR -> {
                if (addon.busy()) {
                    return;
                }
                require(addon.state().getStatus() == Status.REJECTED, "接受了伪造光标指纹");
                clickBody(addon, screen, 15);
                stage = Stage.FORGED_SLOT;
            }
            case FORGED_SLOT -> {
                if (addon.busy()) {
                    return;
                }
                require(addon.state().getStatus() == Status.REJECTED, "接受了非身体槽位");
                addon.action(
                        screen,
                        request ->
                                request.setTakeItem(bag)
                                        .setUnknownFields(
                                                UnknownFieldSet.newBuilder()
                                                        .addField(
                                                                100,
                                                                UnknownFieldSet.Field.newBuilder()
                                                                        .addVarint(999)
                                                                        .build())
                                                        .build()));
                stage = Stage.FORGED_FIELDS;
            }
            case FORGED_FIELDS -> {
                if (addon.busy()) {
                    return;
                }
                require(addon.state().getStatus() == Status.REJECTED, "接受了未知业务字段");
                require(volume.state().getRevision() == 3, "非法请求改变了背包");
                screen.onClose();
                stage = Stage.FURNACE_OPEN;
            }
            case FURNACE_OPEN -> {
                // 26.2 的关闭包在服务端包队列里按 tick 处理，命令却直接进主线程任务队列，二者先后没有保证；
                // 等服务端确认旧页面已关再开熔炉，否则新菜单会被随后处理的旧关闭包静默关掉。
                if (client.gui.screen() != null || addon.state().getSyncId() != 0) {
                    return;
                }
                command(client, "furnace");
                stage = Stage.FURNACE;
            }
            case FURNACE -> {
                if (!ready
                        || !screen.getMenu()
                                .getSlot(2)
                                .getItem()
                                .is(Items.IRON_INGOT)) {
                    return;
                }
                screenshot(client, "furnace.png");
                nativeClick(client, screen, 2, ContainerInput.PICKUP);
                stage = Stage.FURNACE_CURSOR;
            }
            case FURNACE_CURSOR -> {
                if (!screen.getMenu().getCarried().is(Items.IRON_INGOT)) {
                    return;
                }
                clickBody(addon, screen, client.player.getInventory().getSelectedSlot());
                stage = Stage.FURNACE_HAND;
            }
            case FURNACE_HAND -> {
                if (addon.busy()) {
                    return;
                }
                require(client.player.getMainHandItem().is(Items.IRON_INGOT), "熔炉产出未进入主手");
                // 原版左键会交换已占用的主手；把换出的木头放回真实空槽，再继续开箱。
                if (!screen.getMenu().getCarried().isEmpty()) {
                    var empty =
                            screen.getMenu().slots.stream()
                                    .filter(
                                            slot ->
                                                    slot.container == client.player.getInventory()
                                                            && !slot.hasItem())
                                    .findFirst()
                                    .orElseThrow();
                    nativeClick(client, screen, empty.index, ContainerInput.PICKUP);
                    return;
                }
                screen.onClose();
                stage = Stage.CHEST_OPEN;
            }
            case CHEST_OPEN -> {
                // 同熔炉：等服务端确认关闭后再开箱。
                if (client.gui.screen() != null || addon.state().getSyncId() != 0) {
                    return;
                }
                command(client, "chest");
                stage = Stage.CHEST;
            }
            case CHEST -> {
                if (!ready || !screen.getMenu().getSlot(0).getItem().is(Items.STONE)) {
                    return;
                }
                panel(screen).open(bag);
                nativeClick(client, screen, 0, ContainerInput.PICKUP);
                stage = Stage.CHEST_CURSOR;
            }
            case CHEST_CURSOR -> {
                if (!screen.getMenu().getCarried().is(Items.STONE)) {
                    return;
                }
                addon.action(screen, request -> request.setStoreCursor(destination(bag, 1)));
                stage = Stage.CHEST_STORED;
            }
            case CHEST_STORED -> {
                if (addon.busy() || volume.state().getRevision() != 4) {
                    return;
                }
                require(screen.getMenu().getSlot(0).getItem().isEmpty(), "箱子来源未清空");
                require(screen.getMenu().getCarried().isEmpty(), "箱子物品未存回背包");
                requireStored(volume);
                screenshot(client, "chest.png");
                stage = Stage.INSTANT_INPUTS;
            }
            case INSTANT_INPUTS -> {
                if (!instantProbe.tick(client, screen, bag)) {
                    return;
                }
                requireStored(volume);
                screenshot(client, "instant-ground-model.png");
                screen.onClose();
                settle = 0;
                stage = Stage.SAVING;
            }
            case SAVING -> {
                if (++settle < SETTLE_TICKS) {
                    return;
                }
                if (integrated) {
                    stage = Stage.RESTART;
                    disconnect(client);
                } else {
                    finish(
                            client,
                            "dedicated: model drag, vanilla craft consumption, offhand, instant"
                                    + " reject/instant-commit, replay, forged menu/cursor/slot/fields"
                                    + " rejection, furnace, chest, closed-model, open-key-quick-move-both-directions, vanilla-shift-click,"
                                    + " E page, ground passed");
                }
            }
            case RESTORED -> {
                if (volume.state().getRevision() != 11) {
                    return;
                }
                requireStored(volume);
                finish(
                        client,
                        "integrated: all dedicated checks plus same-world restart and saved"
                                + " backpack contents passed");
            }
            default -> {}
        }
    }

    private static BagDestination destination(String bag, int y) {
        return BagDestination.newBuilder().setContainer(bag).setY(y).build();
    }

    private static void requireStored(VolumeModule volume) {
        // 确认真实背包里恰好有四块木板和五块石头，不靠界面文字判断成功。
        int planks = 0;
        int stone = 0;
        for (var item : volume.state().getItemsList()) {
            var stack = volume.stack(item.getId());
            if (stack.is(Items.OAK_PLANKS)) {
                planks += stack.getCount();
            }
            if (stack.is(Items.STONE)) {
                stone += stack.getCount();
            }
        }
        require(planks == 4 && stone == 5, "背包最终内容错误");
    }

    private static void clickBody(VanillaClient addon, AbstractContainerScreen<?> screen, int slot) {
        var stack = Minecraft.getInstance().player.getInventory().getItem(slot);
        addon.action(
                screen,
                request ->
                        request.setPlayerSlot(
                                PlayerSlot.newBuilder()
                                        .setSlot(slot)
                                        .setFingerprint(StackCodec.fingerprint(
                                                stack, Minecraft.getInstance().player.registryAccess()))));
    }

    private static void dragHand(AbstractContainerScreen<?> screen, int playerSlot, int target) {
        WornPreview preview = readField(panel(screen), "player");
        var box = preview.slotBounds(playerSlot);
        require(box != null, "玩家部位没有投影");
        for (int y = (int) box[1]; y <= box[3]; y++) {
            for (int x = (int) box[0]; x <= box[2]; x++) {
                if (preview.slotAt(x, y) == playerSlot && preview.pick(x, y).isEmpty()) {
                    drag(screen, x, y, target);
                    return;
                }
            }
        }
        throw new IllegalStateException("没有可命中的手部像素");
    }

    private static void dragBag(AbstractContainerScreen<?> screen, int target, String bag) {
        Map<String, InteriorRenderer> interiors = readField(panel(screen), "interiors");
        var interior = interiors.get(bag);
        require(interior != null, "内景尚未渲染");
        var host = (StationHost) screen;
        var area =
                StationLayout.beside(
                                screen.width,
                                screen.height,
                                host.stationLeft(),
                                host.stationWidth())
                        .interior();
        for (int y = area.y(); y < area.bottom(); y++) {
            for (int x = area.x(); x < area.right(); x++) {
                if (!interior.itemAt(x, y).isEmpty()) {
                    drag(screen, x, y, target);
                    return;
                }
            }
        }
        throw new IllegalStateException("内景物品没有可命中像素");
    }

    private static void drag(AbstractContainerScreen<?> screen, double x, double y, int target) {
        // 经过真实 Screen 输入入口，验证 Mixin 捕获和异步完成后的落点投递。
        var host = (StationHost) screen;
        var slot = screen.getMenu().getSlot(target);
        double endX = host.stationLeft() + slot.x + 8;
        double endY = host.stationTop() + slot.y + 8;
        var left = new MouseButtonInfo(0 /* 左键 */, 0 /* 无修饰键 */);
        screen.mouseClicked(new MouseButtonEvent(x, y, left), false /* doubleClick */);
        screen.mouseDragged(new MouseButtonEvent(endX, endY, left), endX - x, endY - y);
        screen.mouseReleased(new MouseButtonEvent(endX, endY, left));
    }

    @SuppressWarnings("unchecked")
    private static <T> T readField(Object object, String name) {
        // 只在夹具中读取投影，不向生产公开专用测试方法。
        try {
            var field = object.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return (T) field.get(object);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static StationPanel panel(AbstractContainerScreen<?> screen) {
        return ((StationHost) screen).stationPanel();
    }

    private static void nativeClick(
            Minecraft client, AbstractContainerScreen<?> screen, int slot, ContainerInput type) {
        client.gameMode.handleContainerInput(
                screen.getMenu().containerId, slot, 0, type, client.player);
    }

    private static void command(Minecraft client, String name) {
        client.getConnection().sendCommand("vanilla-fixture " + name);
    }

    private static void screenshot(Minecraft client, String name) {
        Screenshot.grab(
                client.gameDirectory, name, client.gameRenderer.mainRenderTarget(), 1, message -> {});
    }

    private void finish(Minecraft client, String result) {
        try {
            Files.writeString(client.gameDirectory.toPath().resolve("vanilla-ok.txt"), result);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        stage = Stage.FINISHED;
        disconnect(client);
        client.stop();
    }

    private static void disconnect(Minecraft client) {
        client.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) {
            throw new IllegalStateException(reason);
        }
    }
}
