package dev.kizuna.bs3d.vanilla.server;

import dev.kizuna.backpack3d.item.ContainerItems;
import dev.kizuna.backpack3d.protocol.Messages;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.Volumes;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Item;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Mount;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.WornContainer;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.backpack3d.server.VolumeServer;
import dev.kizuna.backpack3d.service.ContainerTree;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.ActionRequest;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.BagDestination;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.DragTransfer;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.MenuSlot;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.PlayerSlot;
import dev.kizuna.inventoryui.protocol.pb.WireProtocol.Envelope;
import dev.kizuna.inventoryui.protocol.pb.WireProtocol.Kind;
import dev.kizuna.inventoryui.server.ServerModuleRegistry;
import dev.kizuna.inventoryui.server.ServerProtocol;
import dev.kizuna.inventoryui.server.ServerRouter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 原版背包页往随身容器里存：同种物品并进没满的那组，剩下的回到来源（格子、内景原位、手上或光标）。 */
public final class StackMergeMenuGameTest {
    /** 灵草囊内部正好四格。 */
    private static final Identifier POUCH = Identifier.fromNamespaceAndPath("bs3d", "herb_pouch");
    private static final int MENU_SLOT = InventoryMenu.USE_ROW_SLOT_START + 3;
    private static final int STACK = 64;

    @GameTest
    public void leftoverReturnsToEverySource(GameTestHelper context) throws IOException {
        // 囊里四格全占着，苹果差 4 个满；从四种来源各存一次 10 个，每次都是并进 4 个、剩 6 个回原处。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        try (var router = connect(context, player)) {
            var carried = automatic(Volumes.CARRIED);

            fill(player, 60);
            player.inventoryMenu.getSlot(MENU_SLOT).set(new ItemStack(Items.APPLE, 10));
            apply(player, DragTransfer.newBuilder().setSlot(MenuSlot.newBuilder().setSlot(MENU_SLOT)
                    .setFingerprint(fingerprint(player, player.inventoryMenu.getSlot(MENU_SLOT).getItem()))).setBag(carried));
            left(context, player, "原版格子", player.inventoryMenu.getSlot(MENU_SLOT).getItem());

            fill(player, 60);
            int hand = player.getInventory().getSelectedSlot();
            player.getInventory().setItem(hand, new ItemStack(Items.APPLE, 10));
            apply(player, DragTransfer.newBuilder().setBody(PlayerSlot.newBuilder().setSlot(hand)
                    .setFingerprint(fingerprint(player, player.getInventory().getItem(hand)))).setBag(carried));
            left(context, player, "主手", player.getInventory().getItem(hand));

            fill(player, 60);
            player.containerMenu.setCarried(new ItemStack(Items.APPLE, 10));
            apply(player, DragTransfer.newBuilder().setCursor(true /* cursor */).setBag(carried));
            left(context, player, "光标", player.containerMenu.getCarried());
        } finally {
            player.containerMenu.setCarried(ItemStack.EMPTY);
            context.getLevel().getServer().getPlayerList().remove(player);
        }
        context.succeed();
    }

    @GameTest
    public void leftoverFromInsideTheBagKeepsItsCell(GameTestHelper context) throws IOException {
        // 内景里 10 个的一组拖到 60 个的一组上：剩 6 个回到自己原来那一格。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        try (var router = connect(context, player)) {
            fill(player, 60);
            String pouch = apples(player).getFirst().getContainer();
            // 腾出面包那格，把第二组苹果手动放进去：苹果那组还没满，自动存会并掉。
            Item bread = stored(player).stream().filter(item -> stack(player, item).is(Items.BREAD)).findFirst().orElseThrow();
            apply(player, DragTransfer.newBuilder().setItem(bread.getId()).setPlayerInventory(true /* playerInventory */));
            player.containerMenu.setCarried(new ItemStack(Items.APPLE, 10));
            apply(player, DragTransfer.newBuilder().setCursor(true /* cursor */).setBag(cell(pouch, bread)));
            Item small = apples(player).stream().filter(item -> stack(player, item).getCount() == 10).findFirst().orElseThrow();
            Item large = apples(player).stream().filter(item -> stack(player, item).getCount() == 60).findFirst().orElseThrow();
            apply(player, DragTransfer.newBuilder().setItem(small.getId()).setBag(cell(pouch, large)));
            List<Item> apples = apples(player);
            context.assertTrue(apples.size() == 2, "苹果不是两组：" + apples.size());
            for (Item item : apples) {
                int expected = item.getCell().equals(bread.getCell()) ? 6 : STACK;
                context.assertTrue(stack(player, item).getCount() == expected,
                        "格子 " + item.getCell() + " 里是 " + stack(player, item).getCount());
            }
            context.assertTrue(player.containerMenu.getCarried().isEmpty(), "光标上留了东西");
        } finally {
            player.containerMenu.setCarried(ItemStack.EMPTY);
            context.getLevel().getServer().getPlayerList().remove(player);
        }
        context.succeed();
    }

    private static void left(GameTestHelper context, ServerPlayer player, String source, ItemStack rest) {
        context.assertTrue(rest.is(Items.APPLE) && rest.getCount() == 6, source + "上剩的不对：" + rest);
        List<Item> apples = apples(player);
        context.assertTrue(apples.size() == 1 && stack(player, apples.getFirst()).getCount() == STACK,
                "从" + source + "存进去没有并满一组");
    }

    /** 身上只挂一只灵草囊，四格是 apples 个苹果、面包、胡萝卜、马铃薯；物品栏和光标清空。 */
    private static void fill(ServerPlayer player, int apples) throws IOException {
        player.getInventory().clearContent();
        player.containerMenu.setCarried(ItemStack.EMPTY);
        var storage = (PlayerStorage) player;
        storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().clearWorn()
                .addWorn(WornContainer.newBuilder()
                        .setStackNbt(StackCodec.encode(ContainerItems.create(POUCH), player.registryAccess()))
                        .setMount(Mount.WAIST_RIGHT_FRONT)
                        .setWaistAngleDegrees(ContainerTree.defaultAngle(Mount.WAIST_RIGHT_FRONT)))
                .build());
        for (ItemStack stack : List.of(new ItemStack(Items.APPLE, apples), new ItemStack(Items.BREAD),
                new ItemStack(Items.CARROT), new ItemStack(Items.POTATO))) {
            if (!InventoryAccess.tryStoreCarried(player, stack)) {
                throw new IllegalStateException("夹具装不满灵草囊");
            }
        }
    }

    private static void apply(ServerPlayer player, DragTransfer.Builder transfer) {
        MenuTransfers.apply(player, ActionRequest.newBuilder()
                .setInventoryRevision(((PlayerStorage) player).bs3d$getInventory().getRevision())
                .setTransfer(transfer)
                .build());
    }

    private static BagDestination automatic(String container) {
        return BagDestination.newBuilder().setContainer(container)
                .setAutoPlace(true /* autoPlace */).setAnyOrientation(true /* anyOrientation */).build();
    }

    private static BagDestination cell(String container, Item held) {
        var cell = held.getCell();
        return BagDestination.newBuilder().setContainer(container)
                .setX(cell.getX()).setY(cell.getY()).setZ(cell.getZ()).build();
    }

    private static com.google.protobuf.ByteString fingerprint(ServerPlayer player, ItemStack stack) {
        return StackCodec.fingerprint(stack, player.registryAccess());
    }

    private static List<Item> stored(ServerPlayer player) {
        return new ContainerTree(player.registryAccess(), ((PlayerStorage) player).bs3d$getInventory(), new ArrayList<>())
                .items().stream().filter(item -> !item.getContainer().equals(Volumes.WORN)).toList();
    }

    private static List<Item> apples(ServerPlayer player) {
        return stored(player).stream().filter(item -> stack(player, item).is(Items.APPLE)).toList();
    }

    private static ItemStack stack(ServerPlayer player, Item item) {
        return StackCodec.decode(item.getStackNbt(), player.registryAccess());
    }

    private static ServerRouter<ServerPlayer> connect(GameTestHelper context, ServerPlayer player) {
        // 拖放事务要求玩家已有 BS3D 业务连接。
        var registry = new ServerModuleRegistry<ServerPlayer>();
        new VolumeServer().register(context.getLevel().getServer(), registry);
        registry.freeze();
        var router = new ServerRouter<>(registry, () -> player, envelope -> { }, (message, failure) -> { });
        router.receive(Envelope.newBuilder()
                .setProtocol(ServerProtocol.VERSION)
                .setKind(Kind.HELLO)
                .putAllCapabilities(Messages.capabilities())
                .build()
                .toByteArray());
        return router;
    }
}
