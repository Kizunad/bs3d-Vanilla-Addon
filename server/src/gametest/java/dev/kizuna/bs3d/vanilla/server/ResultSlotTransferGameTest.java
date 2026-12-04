package dev.kizuna.bs3d.vanilla.server;

import dev.kizuna.backpack3d.protocol.Messages;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.backpack3d.server.VolumeServer;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.ActionRequest;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.DragTransfer;
import dev.kizuna.bs3d.vanilla.protocol.pb.VanillaProtocol.MenuSlot;
import dev.kizuna.inventoryui.protocol.pb.WireProtocol.Envelope;
import dev.kizuna.inventoryui.protocol.pb.WireProtocol.Kind;
import dev.kizuna.inventoryui.server.ServerModuleRegistry;
import dev.kizuna.inventoryui.server.ServerProtocol;
import dev.kizuna.inventoryui.server.ServerRouter;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 原版产物槽一取出就触发 onTake（砂轮给经验、铁砧扣等级、合成退回剩余物），这些副作用回滚不了。
 * 拖放落点不成立时，不能先取出再「恢复」输入槽，否则换个操作号重发就能无限刷经验或复制剩余物。
 */
public final class ResultSlotTransferGameTest {
    private static final BlockPos GRINDSTONE = new BlockPos(1, 1, 1);
    private static final BlockPos STANDING = new BlockPos(2, 1, 1);
    private static final int SHARPNESS_LEVEL = 5;
    private static final int INPUT_SLOT = 0;
    private static final int RESULT_SLOT = GrindstoneMenu.RESULT_SLOT;
    // 客户端伪造的落点槽号，任何菜单都没有这么多槽。
    private static final int FORGED_SLOT = 999;
    private static final int ATTEMPTS = 3;
    private static final double SEARCH_BLOCKS = 4;
    private static final String ORB_COUNT_KEY = "Count";
    private static final Logger LOGGER = LoggerFactory.getLogger(ResultSlotTransferGameTest.class);

    @GameTest
    public void rejectedDestinationDoesNotAwardGrindstoneExperience(GameTestHelper context) {
        // 落点是伪造槽号：取出之前就拒绝，输入槽原样，一颗经验球都不生成；重发几次结果一样。
        ServerPlayer player = player(context);
        try (var router = connect(context, player)) {
            var menu = grindstone(context, player);
            ItemStack sword = enchantedSword(context);
            menu.getSlot(INPUT_SLOT).set(sword.copy());
            for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                var transfer = DragTransfer.newBuilder()
                        .setSlot(slot(player, menu, RESULT_SLOT))
                        .setDestination(MenuSlot.newBuilder().setSlot(FORGED_SLOT))
                        .build();
                expectRejected(context, player, transfer);
            }
            context.assertTrue(ItemStack.matches(menu.getSlot(INPUT_SLOT).getItem(), sword), "砂轮输入槽变了");
            context.assertTrue(orbs(context).isEmpty(), "落点被拒却生成了经验球：" + orbs(context).size());
        } finally {
            context.getLevel().getServer().getPlayerList().remove(player);
        }
        context.succeed();
    }

    @GameTest
    public void fullInventoryKeepsTakenResultExactlyOnce(GameTestHelper context) {
        // 背包满时把产物拖去「自动放进背包」：原版取出已经结算（输入被消耗、给一次经验），
        // 放不下的产物交还玩家、掉在脚边；输入槽不能被恢复，否则产物和经验都多一份。
        ServerPlayer player = player(context);
        try (var router = connect(context, player)) {
            var menu = grindstone(context, player);
            fillInventory(player);
            menu.getSlot(INPUT_SLOT).set(enchantedSword(context));
            var transfer = DragTransfer.newBuilder()
                    .setSlot(slot(player, menu, RESULT_SLOT))
                    .setPlayerInventory(true)
                    .build();
            expectRejected(context, player, transfer);
            int swords = swordsOnGround(context) + swordsIn(player) + swordsIn(menu);
            context.assertTrue(menu.getSlot(INPUT_SLOT).getItem().isEmpty(), "产物已取出，输入槽却被恢复");
            context.assertTrue(swords == 1, "剑的总数不是 1：" + swords);
            context.assertTrue(player.containerMenu.getCarried().isEmpty(), "光标里还留着产物");
            // 一次砂轮结算的经验是 [半数, 两倍半数) 之间的随机值，会拆成好几颗球；结算两次至少是两倍半数。
            int half = halfGrindstoneExperience(context);
            int experience = experience(context);
            context.assertTrue(experience >= half && experience < 2 * half,
                    "经验不是恰好一次砂轮结算：" + experience + "，一次在 [" + half + ", " + 2 * half + ") 内");
        } finally {
            context.getLevel().getServer().getPlayerList().remove(player);
        }
        context.succeed();
    }

    private static ServerPlayer player(GameTestHelper context) {
        context.setBlock(GRINDSTONE, Blocks.GRINDSTONE);
        // 模拟玩家默认出生在世界出生点；挪到砂轮旁边，掉在脚边的产物才在搜索范围里。
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        player.snapTo(Vec3.atBottomCenterOf(context.absolutePos(STANDING)));
        return player;
    }

    private static ServerRouter<ServerPlayer> connect(GameTestHelper context, ServerPlayer player) {
        // 拖放事务要求玩家已有 BS3D 业务连接；照真客户端走一次握手，路由关闭时连接一起结束。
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

    private static GrindstoneMenu grindstone(GameTestHelper context, ServerPlayer player) {
        var access = ContainerLevelAccess.create(context.getLevel(), context.absolutePos(GRINDSTONE));
        var menu = new GrindstoneMenu(1, player.getInventory(), access);
        player.containerMenu = menu;
        return menu;
    }

    private static ItemStack enchantedSword(GameTestHelper context) {
        var enchantments = context.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        var sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.enchant(enchantments.getOrThrow(Enchantments.SHARPNESS), SHARPNESS_LEVEL);
        return sword;
    }

    private static MenuSlot slot(ServerPlayer player, GrindstoneMenu menu, int index) {
        var stack = menu.getSlot(index).getItem();
        return MenuSlot.newBuilder()
                .setSlot(index)
                .setFingerprint(StackCodec.fingerprint(stack, player.registryAccess()))
                .build();
    }

    private static void expectRejected(GameTestHelper context, ServerPlayer player, DragTransfer transfer) {
        long revision = ((PlayerStorage) player).bs3d$getInventory().getRevision();
        var action = ActionRequest.newBuilder().setInventoryRevision(revision).setTransfer(transfer).build();
        try {
            MenuTransfers.apply(player, action);
        } catch (IllegalArgumentException rejected) {
            return;
        }
        throw context.assertionException("落点不成立的拖放竟然成功了");
    }

    private static void fillInventory(ServerPlayer player) {
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            player.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, Items.COBBLESTONE.getDefaultMaxStackSize()));
        }
    }

    private static AABB area(GameTestHelper context) {
        return new AABB(context.absolutePos(GRINDSTONE)).inflate(SEARCH_BLOCKS);
    }

    private static int halfGrindstoneExperience(GameTestHelper context) {
        // 与原版砂轮相同：附魔的最低花费合计取一半向上取整，再加上不到这个数的随机值。
        var enchantments = context.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        int cost = enchantments.getOrThrow(Enchantments.SHARPNESS).value().getMinCost(SHARPNESS_LEVEL);
        return (int) Math.ceil(cost / 2.0);
    }

    private static int experience(GameTestHelper context) {
        // 同值的经验球会合并，合并数只写在存档字段里；按存档读出每颗球的值乘合并数。
        int total = 0;
        for (var orb : orbs(context)) {
            try (var reporter = new ProblemReporter.ScopedCollector(orb.problemPath(), LOGGER)) {
                var output = TagValueOutput.createWithoutContext(reporter);
                orb.saveWithoutId(output);
                total += orb.getValue() * output.buildResult().getIntOr(ORB_COUNT_KEY, 1);
            }
        }
        return total;
    }

    private static java.util.List<ExperienceOrb> orbs(GameTestHelper context) {
        return context.getLevel().getEntitiesOfClass(ExperienceOrb.class, area(context));
    }

    private static int swordsOnGround(GameTestHelper context) {
        int total = 0;
        for (var item : context.getLevel().getEntitiesOfClass(ItemEntity.class, area(context))) {
            total += item.getItem().is(Items.DIAMOND_SWORD) ? item.getItem().getCount() : 0;
        }
        return total;
    }

    private static int swordsIn(ServerPlayer player) {
        int total = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            var stack = player.getInventory().getItem(slot);
            total += stack.is(Items.DIAMOND_SWORD) ? stack.getCount() : 0;
        }
        return total;
    }

    private static int swordsIn(GrindstoneMenu menu) {
        // 只数两个输入槽；产物槽是按输入算出来的预览，不是另一份实物。
        int total = 0;
        for (int index = 0; index < RESULT_SLOT; index++) {
            var stack = menu.getSlot(index).getItem();
            total += stack.is(Items.DIAMOND_SWORD) ? stack.getCount() : 0;
        }
        return total;
    }
}
