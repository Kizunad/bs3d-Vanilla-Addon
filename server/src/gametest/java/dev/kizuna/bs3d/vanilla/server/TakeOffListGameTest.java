package dev.kizuna.bs3d.vanilla.server;

import dev.kizuna.backpack3d.item.WearableItems;
import dev.kizuna.backpack3d.protocol.Messages;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.backpack3d.server.VolumeServer;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.ActionRequest;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.DragTransfer;
import dev.kizuna.inventoryui.protocol.pb.WireProtocol.Envelope;
import dev.kizuna.inventoryui.protocol.pb.WireProtocol.Kind;
import dev.kizuna.inventoryui.server.ServerModuleRegistry;
import dev.kizuna.inventoryui.server.ServerProtocol;
import dev.kizuna.inventoryui.server.ServerRouter;
import java.io.IOException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 玩家背包页和箱子页上的「脱掉」列表：附属接管取下的穿戴物（夹板、绷带）要取得下来，放回的是附属给的东西。 */
public final class TakeOffListGameTest {
    private static final int CHEST_SLOTS = 27;

    @GameTest
    public void managedWearablesComeOffOnTheInventoryPage(GameTestHelper context) throws IOException {
        takeBothOff(context, false /* chest */);
    }

    @GameTest
    public void managedWearablesComeOffOnAChestPage(GameTestHelper context) throws IOException {
        takeBothOff(context, true /* chest */);
    }

    @GameTest
    public void fullInventoryKeepsTheSplintOn(GameTestHelper context) throws IOException {
        // 换回的木棍放不下：整笔退回，夹板还在身上，光标是空的。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        try (var router = connect(context, player)) {
            for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
                player.getInventory().setItem(slot,
                        new ItemStack(Items.COBBLESTONE, Items.COBBLESTONE.getDefaultMaxStackSize()));
            }
            String splint = wear(player, TakeOffFixtures.SPLINT);
            try {
                takeOff(player, splint);
                throw context.assertionException("物品栏满了夹板竟然取下来了");
            } catch (IllegalArgumentException rejected) {
                context.assertTrue(worn(player) == 1, "被拒后夹板不在身上了");
                context.assertTrue(player.containerMenu.getCarried().isEmpty(), "被拒后光标上有东西");
            }
        } finally {
            context.getLevel().getServer().getPlayerList().remove(player);
        }
        context.succeed();
    }

    private static void takeBothOff(GameTestHelper context, boolean chest) throws IOException {
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        try (var router = connect(context, player)) {
            String splint = wear(player, TakeOffFixtures.SPLINT);
            String wrap = wear(player, TakeOffFixtures.WRAP);
            if (chest) {
                player.containerMenu = ChestMenu.threeRows(1, player.getInventory(), new SimpleContainer(CHEST_SLOTS));
            }
            takeOff(player, splint);
            context.assertTrue(worn(player) == 1, "取下夹板后身上该剩 1 件：" + worn(player));
            context.assertTrue(count(player, Items.STICK) == 1, "夹板没有换回一根木棍");
            takeOff(player, wrap);
            context.assertTrue(worn(player) == 0, "缠布没有取下来");
            int stacks = 0;
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                stacks += player.getInventory().getItem(slot).isEmpty() ? 0 : 1;
            }
            context.assertTrue(stacks == 1, "物品栏里该只有那根木棍：" + stacks);
            context.assertTrue(player.containerMenu.getCarried().isEmpty(), "光标上还留着东西");
        } finally {
            context.getLevel().getServer().getPlayerList().remove(player);
        }
        context.succeed();
    }

    private static String wear(ServerPlayer player, Identifier type) throws IOException {
        // 层名和类型同名，见 vanilla_gametest_items.txtpb。
        return InventoryAccess.wear(player, WearableItems.create(type), type.toString());
    }

    private static void takeOff(ServerPlayer player, String item) {
        long revision = ((PlayerStorage) player).bs3d$getInventory().getRevision();
        MenuTransfers.apply(player, ActionRequest.newBuilder()
                .setInventoryRevision(revision)
                .setTransfer(DragTransfer.newBuilder().setItem(item).setPlayerInventory(true /* playerInventory */))
                .build());
    }

    private static int worn(ServerPlayer player) {
        return ((PlayerStorage) player).bs3d$getInventory().getWornWearablesCount();
    }

    private static int count(ServerPlayer player, net.minecraft.world.item.Item item) {
        int total = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            var stack = player.getInventory().getItem(slot);
            total += stack.is(item) ? stack.getCount() : 0;
        }
        return total;
    }

    private static ServerRouter<ServerPlayer> connect(GameTestHelper context, ServerPlayer player) {
        // 取下走拖放事务，要求玩家已有 BS3D 业务连接。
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
