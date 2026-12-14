package dev.kizuna.bs3d.vanilla.smoke;

import dev.kizuna.backpack3d.item.AccessoryItems;
import dev.kizuna.backpack3d.item.AccessoryLayers;
import dev.kizuna.backpack3d.item.ContainerItems;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.Volumes;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Item;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Mount;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Size;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.WornAccessory;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.WornContainer;
import dev.kizuna.backpack3d.server.PlayerAccount;
import dev.kizuna.backpack3d.server.GroundInventory;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.backpack3d.service.TransferService;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 隔离世界的真实原版方块和物品夹具，不打入生产 JAR。 */
public final class VanillaFixture implements ModInitializer {
    // 夹具容器用 BS3D 自带的 Bong 灵草囊，腰挂。
    private static final Identifier POUCH = Identifier.fromNamespaceAndPath("bs3d", "herb_pouch");
    private static final Identifier CHEST_BAG = Identifier.fromNamespaceAndPath("bs3d", "pi_nang_xiong_gua");
    private static final Identifier BASKET = Identifier.fromNamespaceAndPath("bs3d", "gu_jia_bei_lou");
    /** E 页挂件验收的夹具挂件，清单在冒烟资源 bs3d/smoke_items.txtpb。 */
    private static final Identifier SWORD_CASE = Identifier.fromNamespaceAndPath("bs3d_vanilla_smoke", "sword_case");
    private static final Identifier TOOL_ROLL = Identifier.fromNamespaceAndPath("bs3d_vanilla_smoke", "tool_roll");
    private static final Identifier FOOD_POUCH = Identifier.fromNamespaceAndPath("bs3d_vanilla_smoke", "food_pouch");
    /** 世界名以它开头时用简化面板的夹具；SimpleProbe 建的世界都叫这个前缀。 */
    public static final String SIMPLE_WORLD_PREFIX = "simple-";
    /** 身上没有容器的那个世界。 */
    public static final String SIMPLE_BARE_WORLD = "simple-bare";
    /** 钓竿在背篓里顺着深度方向占三格，验「占几格都只画一格」。 */
    private static final int ROD_CELLS = 3;
    private static final int FIXTURE_SLOT = 8;
    private static final int DISTANCE_BLOCKS = 2;
    private static final double BLOCK_CENTER = 0.5;
    private static final int PLATFORM_RADIUS = 3;
    private static final int PLATFORM_Y = 64;
    /** tight 命令之后，物品栏里的圆石还并得进这么多个。 */
    public static final int TIGHT_ROOM = 3;
    private static final int LOG_COUNT = 4;
    private static final int INGOT_COUNT = 2;
    private static final int STONE_COUNT = 5;

    @Override
    public void onInitialize() {
        if (FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER) {
            // 专用服务端把自己的 PID 写进运行目录：和客户端在同一次构建里跑时，构建脚本在客户端结束后按它收进程。
            try {
                Files.writeString(Path.of("server.pid"), Long.toString(ProcessHandle.current().pid()));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        // 仅在隔离测试世界登记夹具命令，不改变生产模组的初始化。
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> seed(handler.player));
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registries, environment) -> {
                    var command =
                            Commands.literal("vanilla-fixture")
                                    .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS));
                    command.then(
                            Commands.literal("craft")
                                    .executes(
                                            context ->
                                                    open(
                                                            context.getSource().getPlayerOrException(),
                                                            Blocks.CRAFTING_TABLE)));
                    command.then(
                            Commands.literal("furnace")
                                    .executes(
                                            context ->
                                                    open(
                                                            context.getSource().getPlayerOrException(),
                                                            Blocks.FURNACE)));
                    command.then(
                            Commands.literal("chest")
                                    .executes(
                                            context ->
                                                    open(
                                                            context.getSource().getPlayerOrException(),
                                                            Blocks.CHEST)));
                    command.then(
                            Commands.literal("fill")
                                    .executes(context -> fill(context.getSource().getPlayerOrException())));
                    command.then(
                            Commands.literal("tight")
                                    .executes(context -> tight(context.getSource().getPlayerOrException())));
                    command.then(
                            Commands.literal("accessories")
                                    .executes(context -> accessories(context.getSource().getPlayerOrException())));
                    dispatcher.register(command);
                    dispatcher.register(Commands.literal("vanilla-fixture-ground")
                            .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                            .executes(context -> ground(context.getSource().getPlayerOrException())));
                });
        ServerPlayConnectionEvents.DISCONNECT.register(
                (handler, server) -> {
                    if (server.isDedicatedServer()) {
                        server.execute(() -> server.halt(false /* waitForShutdown */));
                    }
                });
    }

    private static void seed(ServerPlayer player) {
        // 固定平台保证地面交互距离稳定，只为首次进入的玩家放入测试物品。
        var world = player.level();
        world.getServer().getPlayerList().op(player.nameAndId());
        for (int x = -PLATFORM_RADIUS; x <= PLATFORM_RADIUS; x++) {
            for (int z = -PLATFORM_RADIUS; z <= PLATFORM_RADIUS; z++) {
                world.setBlockAndUpdate(
                        new BlockPos(x, PLATFORM_Y, z),
                        Blocks.STONE.defaultBlockState());
            }
        }
        player.teleportTo(world, BLOCK_CENTER, PLATFORM_Y + 1, BLOCK_CENTER,
                Set.of() /* 绝对坐标 */, 0, 0, true /* 镜头回到自身 */);
        player.setGameMode(GameType.SURVIVAL);
        var account = new PlayerAccount(player);
        if (account.data().getRevision() > 0) {
            return;
        }
        String save = world.getServer().getWorldData().getLevelName();
        if (save.startsWith(SIMPLE_WORLD_PREFIX)) {
            seedSimple(player, account, save.equals(SIMPLE_BARE_WORLD));
            return;
        }
        var pouch = ContainerItems.create(POUCH);
        String bag = ContainerItems.identity(pouch);
        var logs =
                Item.newBuilder()
                        .setId(UUID.randomUUID().toString())
                        .setContainer(bag)
                        .setSize(Volumes.UNIT)
                        .setBaseSize(Volumes.UNIT)
                        .setStackNbt(StackCodec.encode(new ItemStack(Items.OAK_LOG, LOG_COUNT), player.registryAccess()))
                        .build();
        ContainerItems.setContents(pouch, List.of(logs));
        var slots = account.inventory();
        for (int i = 0; i < slots.size(); i++) {
            slots.set(i, ItemStack.EMPTY);
        }
        slots.set(0, new ItemStack(Items.IRON_INGOT, INGOT_COUNT));
        var worn = WornContainer.newBuilder()
                .setMount(Mount.WAIST_RIGHT_FRONT)
                .setStackNbt(StackCodec.encode(pouch, player.registryAccess()))
                .build();
        var data =
                account.data().toBuilder()
                        .setRevision(1)
                        .clearWorn()
                        .addWorn(worn)
                        .build();
        try {
            account.commit(data, slots);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * 简化面板验收的随身物：腰间灵草囊、胸前皮囊、背后骨架背篓，背篓里另装一只灵草囊（子容器）。
     * bare 为 true 时身上一件容器都没有，只留物品栏里的东西。
     */
    private static void seedSimple(ServerPlayer player, PlayerAccount account, boolean bare) {
        var registries = player.registryAccess();
        var slots = account.inventory();
        for (int i = 0; i < slots.size(); i++) {
            slots.set(i, ItemStack.EMPTY);
        }
        slots.set(0, new ItemStack(Items.IRON_INGOT, INGOT_COUNT));
        slots.set(1, new ItemStack(Items.BREAD, STONE_COUNT));
        var data = account.data().toBuilder().setRevision(1).clearWorn();
        if (!bare) {
            var pouch = ContainerItems.create(POUCH);
            ContainerItems.setContents(pouch, List.of(
                    stored(pouch, 0, 0, 0, Volumes.UNIT, new ItemStack(Items.OAK_LOG, LOG_COUNT), registries),
                    stored(pouch, 0, 0, 1, Volumes.UNIT, new ItemStack(Items.WHEAT_SEEDS, STONE_COUNT), registries),
                    stored(pouch, 0, 1, 0, Volumes.UNIT, new ItemStack(Items.STRING, INGOT_COUNT), registries)));
            var chest = ContainerItems.create(CHEST_BAG);
            ContainerItems.setContents(chest, List.of(
                    stored(chest, 0, 0, 0, Volumes.UNIT, new ItemStack(Items.FLINT_AND_STEEL), registries),
                    stored(chest, 1, 0, 0, Volumes.UNIT, new ItemStack(Items.COMPASS), registries)));
            var inner = ContainerItems.create(POUCH);
            ContainerItems.setContents(inner, List.of(
                    stored(inner, 0, 0, 0, Volumes.UNIT, new ItemStack(Items.GOLD_NUGGET, STONE_COUNT), registries)));
            var basket = ContainerItems.create(BASKET);
            var innerSize = ContainerItems.definition(inner).outside();
            var rod = Volumes.size(1, 1, ROD_CELLS);
            ContainerItems.setContents(basket, List.of(
                    // 子容器占背篓底层一角；实例号必须是它自己的容器身份。
                    Item.newBuilder()
                            .setId(ContainerItems.identity(inner))
                            .setContainer(ContainerItems.identity(basket))
                            .setSize(innerSize)
                            .setBaseSize(innerSize)
                            .setStackNbt(StackCodec.encode(inner, registries))
                            .build(),
                    stored(basket, 2, 0, 0, rod, new ItemStack(Items.FISHING_ROD), registries),
                    stored(basket, 0, 2, 0, Volumes.UNIT, new ItemStack(Items.COBBLESTONE, 32), registries),
                    stored(basket, 1, 2, 0, Volumes.UNIT, new ItemStack(Items.TORCH, 16), registries),
                    stored(basket, 2, 1, 0, Volumes.UNIT, new ItemStack(Items.COOKED_BEEF, STONE_COUNT), registries),
                    stored(basket, 0, 2, 1, Volumes.UNIT, new ItemStack(Items.IRON_PICKAXE), registries),
                    stored(basket, 1, 2, 1, Volumes.UNIT, new ItemStack(Items.WATER_BUCKET), registries)));
            data.addWorn(worn(Mount.WAIST_RIGHT_FRONT, pouch, registries))
                    .addWorn(worn(Mount.TORSO_FRONT, chest, registries))
                    .addWorn(worn(Mount.TORSO_BACK, basket, registries));
        }
        try {
            account.commit(data.build(), slots);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static Item stored(ItemStack container, int x, int y, int z, Size size, ItemStack stack,
                               net.minecraft.core.RegistryAccess registries) {
        return Item.newBuilder()
                .setId(UUID.randomUUID().toString())
                .setContainer(ContainerItems.identity(container))
                .setCell(Volumes.cell(x, y, z))
                .setSize(size)
                .setBaseSize(size)
                .setStackNbt(StackCodec.encode(stack, registries))
                .build();
    }

    private static WornContainer worn(Mount mount, ItemStack stack, net.minecraft.core.RegistryAccess registries) {
        return WornContainer.newBuilder()
                .setMount(mount)
                .setStackNbt(StackCodec.encode(stack, registries))
                .build();
    }

    private static int fill(ServerPlayer player) {
        // 把物品栏和快捷栏的空格全塞满泥土：之后从容器取任何别的物品都没有空位，也并不进已有的堆。
        var inventory = player.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            if (inventory.getItem(slot).isEmpty()) {
                inventory.setItem(slot, new ItemStack(Items.DIRT, Items.DIRT.getDefaultMaxStackSize()));
            }
        }
        player.inventoryMenu.broadcastChanges();
        return 1;
    }

    /**
     * 挂上三件夹具挂件：背上剑匣（两把剑）、右腿工具套（镐、斧）、左胯食物囊（面包、苹果）。直接写存档，
     * 服务端下一刻把新外观和快照推给客户端。E 页验收用：人物预览里要画出挂件，随身容器栏里要列出挂件的格子。
     */
    private static int accessories(ServerPlayer player) {
        var registries = player.registryAccess();
        var swords = AccessoryItems.create(SWORD_CASE);
        AccessoryItems.setContents(swords,
                List.of(new ItemStack(Items.IRON_SWORD), new ItemStack(Items.DIAMOND_SWORD)), registries);
        var tools = AccessoryItems.create(TOOL_ROLL);
        AccessoryItems.setContents(tools, List.of(new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.STONE_AXE),
                ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY), registries);
        var food = AccessoryItems.create(FOOD_POUCH);
        AccessoryItems.setContents(food, List.of(new ItemStack(Items.BREAD, LOG_COUNT),
                new ItemStack(Items.APPLE, INGOT_COUNT), ItemStack.EMPTY), registries);
        var storage = (PlayerStorage) player;
        var saved = storage.bs3d$getInventory();
        storage.bs3d$setInventory(saved.toBuilder()
                .setFormatVersion(TransferService.SAVE_VERSION)
                .setRevision(saved.getRevision() + 1)
                .clearWornAccessories()
                .addWornAccessories(wornAccessory(swords, AccessoryLayers.BACK_RIGHT, registries))
                .addWornAccessories(wornAccessory(tools, AccessoryLayers.RIGHT_THIGH, registries))
                .addWornAccessories(wornAccessory(food, AccessoryLayers.LEFT_HIP, registries))
                .build());
        return 1;
    }

    private static WornAccessory wornAccessory(ItemStack stack, String layer, HolderLookup.Provider registries) {
        return WornAccessory.newBuilder()
                .setId(AccessoryItems.identity(stack))
                .setStackNbt(StackCodec.encode(stack, registries))
                .setLayer(layer)
                .setBaseSize(Volumes.UNIT)
                .build();
    }

    private static int tight(ServerPlayer player) {
        // 把物品栏里那堆圆石补到只差 TIGHT_ROOM 个就满：物品栏塞满以后，圆石还并得进这么多个，再多就放不下。
        var inventory = player.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.is(Items.COBBLESTONE)) {
                stack.setCount(stack.getMaxStackSize() - TIGHT_ROOM);
                inventory.setChanged();
                player.inventoryMenu.broadcastChanges();
                return 1;
            }
        }
        throw new IllegalStateException("物品栏里没有圆石，没法留出只差几个的空");
    }

    private static int open(ServerPlayer player, Block block) {
        // 使用真实方块的 MenuProvider，距离与燃烧均按原版实现验证。
        var pos = player.blockPosition().east(DISTANCE_BLOCKS);
        var world = player.level();
        world.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        var state = block.defaultBlockState();
        world.setBlockAndUpdate(pos, state);
        if (world.getBlockEntity(pos) instanceof Container inventory) {
            if (block == Blocks.FURNACE) {
                inventory.setItem(0, new ItemStack(Items.RAW_IRON));
                inventory.setItem(1, new ItemStack(Items.COAL));
            } else {
                inventory.setItem(0, new ItemStack(Items.STONE, STONE_COUNT));
            }
            inventory.setChanged();
        }
        player.openMenu(state.getMenuProvider(world, pos));
        return 1;
    }

    private static int ground(ServerPlayer player) {
        // 先用真实放置事务把空背包落地，再打开箱子验证地面模型与原版槽位互通。
        player.closeContainer();
        int selected = player.getInventory().getSelectedSlot();
        player.getInventory().setSelectedSlot(FIXTURE_SLOT);
        player.getInventory().setItem(FIXTURE_SLOT, ContainerItems.create(POUCH));
        var support = player.blockPosition().south(DISTANCE_BLOCKS).below();
        var hit = new BlockHitResult(Vec3.atCenterOf(support).add(0, BLOCK_CENTER, 0),
                Direction.UP, support, false /* insideBlock */);
        boolean sneaking = player.isShiftKeyDown();
        player.setShiftKeyDown(true /* sneaking */);
        try {
            var result = GroundInventory.get(player.level().getServer()).place(
                    new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
            if (!result.consumesAction()) {
                throw new IllegalStateException("地面背包夹具放置失败");
            }
        } finally {
            player.setShiftKeyDown(sneaking);
            player.getInventory().setSelectedSlot(selected);
        }
        open(player, Blocks.CHEST);
        player.containerMenu.getSlot(0).setByPlayer(new ItemStack(Items.IRON_INGOT));
        player.containerMenu.sendAllDataToRemote();
        return 1;
    }
}
