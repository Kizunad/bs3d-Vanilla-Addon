package dev.kizuna.bs3d.vanilla.server;

import dev.kizuna.backpack3d.api.WornAccessories;
import dev.kizuna.backpack3d.item.AccessoryItems;
import dev.kizuna.backpack3d.protocol.Messages;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.Volumes;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.MoveRequest;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Placement;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.QuickSlotRef;
import dev.kizuna.backpack3d.server.PlayerAccount;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.backpack3d.server.VolumeServer;
import dev.kizuna.backpack3d.service.TransferService;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.ActionRequest;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.DragTransfer;
import dev.kizuna.inventoryui.protocol.pb.WireProtocol.Envelope;
import dev.kizuna.inventoryui.protocol.pb.WireProtocol.Kind;
import dev.kizuna.inventoryui.server.ServerModuleRegistry;
import dev.kizuna.inventoryui.server.ServerProtocol;
import dev.kizuna.inventoryui.server.ServerRouter;
import java.io.IOException;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 玩家背包页上把光标里的东西放进身上挂件的一格：收的放进去，不收、已占用的原样留在光标上，都不多不少。 */
public final class AccessoryCellGameTest {
    private static final Identifier SHEATH = Identifier.fromNamespaceAndPath("bs3d_vanilla_gametest", "sheath");
    private static final int SOURCE_SLOT = 9;
    private static final int DAMAGE = 17;

    @GameTest
    public void swordGoesFromCursorIntoTheCell(GameTestHelper context) throws IOException {
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        try (var router = connect(context, player)) {
            wear(player);
            var sword = new ItemStack(Items.IRON_SWORD);
            sword.setDamageValue(DAMAGE);
            player.containerMenu.setCarried(sword.copy());
            drop(player, 0);
            context.assertTrue(ItemStack.matches(cell(player), sword), "鞘里不是那把剑：" + cell(player));
            context.assertTrue(player.containerMenu.getCarried().isEmpty(), "剑进了鞘，光标上还有一把");
            context.assertTrue(player.getInventory().countItem(Items.IRON_SWORD) == 0, "物品栏里多出一把剑");
        } finally {
            context.getLevel().getServer().getPlayerList().remove(player);
        }
        context.succeed();
    }

    @GameTest
    public void refusedItemsStayOnTheCursor(GameTestHelper context) throws IOException {
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        try (var router = connect(context, player)) {
            wear(player);
            // 面包不收。
            refuse(context, player, new ItemStack(Items.BREAD, 3), 0, "这一格不收这种物品");
            context.assertTrue(cell(player).isEmpty(), "被拒后鞘里有东西");
            // 没有的格。
            refuse(context, player, new ItemStack(Items.IRON_SWORD), 5, "挂件没有这一格");
            // 已经有一把：不交换。
            player.containerMenu.setCarried(new ItemStack(Items.IRON_SWORD));
            drop(player, 0);
            refuse(context, player, new ItemStack(Items.DIAMOND_SWORD), 0, "这一格已经有东西了");
            context.assertTrue(cell(player).is(Items.IRON_SWORD), "鞘里原来那把剑变了");
        } finally {
            context.getLevel().getServer().getPlayerList().remove(player);
        }
        context.succeed();
    }

    private static void refuse(GameTestHelper context, ServerPlayer player, ItemStack stack, int slot, String reason) {
        player.containerMenu.setCarried(stack.copy());
        try {
            drop(player, slot);
        } catch (IllegalArgumentException rejected) {
            context.assertTrue(reason.equals(rejected.getMessage()), "拒绝原因不对：" + rejected.getMessage());
            context.assertTrue(ItemStack.matches(player.containerMenu.getCarried(), stack), "被拒后光标上的东西变了");
            player.containerMenu.setCarried(ItemStack.EMPTY);
            return;
        }
        throw context.assertionException("该拒绝的放进去了：" + stack);
    }

    private static void drop(ServerPlayer player, int slot) {
        MenuTransfers.apply(player, ActionRequest.newBuilder()
                .setInventoryRevision(((PlayerStorage) player).bs3d$getInventory().getRevision())
                .setTransfer(DragTransfer.newBuilder().setCursor(true /* cursor */)
                        .setQuick(QuickSlotRef.newBuilder().setAccessory(sheath(player).accessoryId()).setSlot(slot)))
                .build());
    }

    private static ItemStack cell(ServerPlayer player) {
        return sheath(player).stack();
    }

    private static WornAccessories.Slot sheath(ServerPlayer player) {
        return WornAccessories.slots(player).stream().filter(slot -> slot.type().equals(SHEATH)).findFirst()
                .orElseThrow(() -> new IllegalStateException("身上没有测试剑鞘"));
    }

    private static void wear(ServerPlayer player) throws IOException {
        var stack = AccessoryItems.create(SHEATH);
        player.getInventory().setItem(SOURCE_SLOT, stack);
        new TransferService(value -> VolumeServer.RULES.material(value).size()).commit(new PlayerAccount(player),
                MoveRequest.newBuilder().setOperation(UUID.randomUUID().toString())
                        .setRevision(((PlayerStorage) player).bs3d$getInventory().getRevision())
                        .setPlayerSlot(SOURCE_SLOT)
                        .setStackFingerprint(StackCodec.fingerprint(stack, player.registryAccess()))
                        .setTarget(Volumes.WORN)
                        .setWornTarget(Placement.newBuilder().setWearableLayer("acc_back_right")).build());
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
