package dev.kizuna.bs3d.vanilla.server;

import dev.kizuna.backpack3d.item.ContainerItems;
import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Mount;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.WornContainer;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.backpack3d.server.PlayerStorage;
import dev.kizuna.backpack3d.service.ContainerTree;
import java.io.IOException;
import java.util.ArrayList;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.StackedItemContents;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.GameType;

/** 配方书快捷填入从随身容器取料、往随身容器退料；每一步都按总数核，不多不少。 */
public final class RecipeBookGameTest {
    private static final Identifier BASKET = Identifier.fromNamespaceAndPath("bs3d", "gu_jia_bei_lou");
    private static final int MAIN_SLOTS = 36;
    private static final int BAG_LIMIT = 512;
    private static final double DROP_RANGE = 4;

    @GameTest
    public void craftsFromTheBagAlone(GameTestHelper context) throws IOException {
        with(context, player -> {
            store(player, new ItemStack(Items.OAK_PLANKS, 5));
            var menu = open(context, player);
            var contents = new StackedItemContents();
            BagMaterials.account(player.getInventory(), contents);
            context.assertTrue(contents.canCraft(recipe(context, "stick").value(), null), "料在背包里，没判定可合成");
            place(context, player, menu, "stick", false);
            total(context, player, menu, Items.OAK_PLANKS, 5);
            context.assertTrue(inBag(player, Items.OAK_PLANKS) == 3, "背包里该剩 3 块，实际 " + inBag(player, Items.OAK_PLANKS));
            context.assertTrue(menu.getResultSlot().getItem().is(Items.STICK), "填好以后没有成品");
            menu.clicked(CraftingMenu.RESULT_SLOT, 0, ContainerInput.PICKUP, player);
            context.assertTrue(menu.getCarried().is(Items.STICK) && menu.getCarried().getCount() == 4, "没拿到 4 根木棍");
            total(context, player, menu, Items.OAK_PLANKS, 3);
        });
        context.succeed();
    }

    @GameTest
    public void vanillaSlotsGoFirstAndTheBagFillsTheRest(GameTestHelper context) throws IOException {
        with(context, player -> {
            store(player, new ItemStack(Items.COBBLESTONE, 20));
            player.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 5));
            var menu = open(context, player);
            place(context, player, menu, "furnace", false);
            total(context, player, menu, Items.COBBLESTONE, 25);
            context.assertTrue(player.getInventory().countItem(Items.COBBLESTONE) == 0, "物品栏里的没先用完");
            context.assertTrue(inBag(player, Items.COBBLESTONE) == 17, "背包里该剩 17 块");
            context.assertTrue(menu.getResultSlot().getItem().is(Items.FURNACE), "两处凑的料没合出熔炉");
        });
        context.succeed();
    }

    @GameTest
    public void repeatedAndShiftClicksKeepTheCount(GameTestHelper context) throws IOException {
        with(context, player -> {
            store(player, new ItemStack(Items.OAK_PLANKS, 64));
            store(player, new ItemStack(Items.OAK_PLANKS, 30));
            player.getInventory().setItem(3, new ItemStack(Items.OAK_PLANKS, 10));
            var menu = open(context, player);
            for (int click = 1; click <= 5; click++) {
                place(context, player, menu, "stick", false);
                total(context, player, menu, Items.OAK_PLANKS, 104);
                context.assertTrue(menu.getInputGridSlots().stream().mapToInt(slot -> slot.getItem().getCount()).max()
                        .orElse(0) == click, "连点第 " + click + " 下，格里不是每格 " + click + " 块");
            }
            place(context, player, menu, "stick", true);
            total(context, player, menu, Items.OAK_PLANKS, 104);
            context.assertTrue(grid(menu, Items.OAK_PLANKS) == 104, "潜行点击没把两格填到最多：" + grid(menu, Items.OAK_PLANKS));
            // 换一个配方：木板退回来，再按新配方取。
            place(context, player, menu, "crafting_table", false);
            total(context, player, menu, Items.OAK_PLANKS, 104);
            context.assertTrue(menu.getResultSlot().getItem().is(Items.CRAFTING_TABLE), "换配方以后成品不对");
        });
        context.succeed();
    }

    @GameTest
    public void leftoversGoToTheBagWhenSlotsAreFull(GameTestHelper context) throws IOException {
        with(context, player -> {
            store(player, new ItemStack(Items.OAK_PLANKS, 8));
            for (int slot = 0; slot < MAIN_SLOTS; slot++) {
                player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
            }
            var menu = open(context, player);
            menu.getInputGridSlots().get(4).set(new ItemStack(Items.COBBLESTONE, 12));
            place(context, player, menu, "stick", false);
            total(context, player, menu, Items.OAK_PLANKS, 8);
            total(context, player, menu, Items.COBBLESTONE, 12);
            context.assertTrue(inBag(player, Items.COBBLESTONE) == 12, "物品栏满时格里的圆石没退进背包");
            context.assertTrue(menu.getResultSlot().getItem().is(Items.STICK), "退料以后没填上新配方");
        });
        context.succeed();
    }

    @GameTest
    public void nothingIsLostWhenLeftoversFitNowhere(GameTestHelper context) throws IOException {
        with(context, player -> {
            store(player, new ItemStack(Items.OAK_PLANKS, 8));
            // 背篓和物品栏都塞满泥土，格里的两种料哪儿都退不回去。
            fillBag(player);
            for (int slot = 0; slot < MAIN_SLOTS; slot++) {
                player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
            }
            int dirt = everywhere(context, player, null, Items.DIRT);
            var menu = open(context, player);
            menu.getInputGridSlots().get(4).set(new ItemStack(Items.COBBLESTONE, 12));
            menu.getInputGridSlots().get(8).set(new ItemStack(Items.GRAVEL, 7));
            for (boolean max : new boolean[] {false, true, false}) {
                place(context, player, menu, "stick", max);
                same(context, player, menu, Items.OAK_PLANKS, 8);
                same(context, player, menu, Items.COBBLESTONE, 12);
                same(context, player, menu, Items.GRAVEL, 7);
                same(context, player, menu, Items.DIRT, dirt);
            }
            context.assertTrue(menu.getResultSlot().getItem().isEmpty(), "料退不回去还填上了新配方");
        });
        context.succeed();
    }

    @GameTest
    public void changedBagIsNotCounted(GameTestHelper context) throws IOException {
        with(context, player -> {
            store(player, new ItemStack(Items.OAK_PLANKS, 2));
            var menu = open(context, player);
            // 客户端按旧背包点了配方，到服务端时木板已经没了。
            var snapshot = InventoryAccess.snapshot(player);
            String id = tree(player).items().stream()
                    .filter(item -> decode(player, item.getStackNbt()).is(Items.OAK_PLANKS)).findFirst().orElseThrow().getId();
            InventoryAccess.rewriteStored(player, snapshot.equipment().getRevision(), java.util.Map.of(id, ItemStack.EMPTY));
            place(context, player, menu, "stick", false);
            total(context, player, menu, Items.OAK_PLANKS, 0);
            context.assertTrue(menu.getResultSlot().getItem().isEmpty(), "背包里没料了还填出了成品");
        });
        context.succeed();
    }

    @GameTest
    public void namedItemsAndBagsStayPut(GameTestHelper context) throws IOException {
        with(context, player -> {
            var named = new ItemStack(Items.OAK_PLANKS, 4);
            named.set(DataComponents.CUSTOM_NAME, Component.literal("留着"));
            store(player, named);
            var menu = open(context, player);
            place(context, player, menu, "stick", false);
            context.assertTrue(grid(menu, Items.OAK_PLANKS) == 0, "改过名的木板被当材料用了");
            context.assertTrue(inBag(player, Items.OAK_PLANKS) == 4, "改过名的木板少了");
        });
        context.succeed();
    }

    @GameTest
    public void furnaceTakesFromTheBag(GameTestHelper context) throws IOException {
        with(context, player -> {
            store(player, new ItemStack(Items.RAW_IRON, 9));
            var menu = new FurnaceMenu(1, player.getInventory(), new SimpleContainer(3), new SimpleContainerData(4));
            player.containerMenu = menu;
            menu.handlePlacement(true, false, recipe(context, "iron_ingot_from_smelting_raw_iron"), context.getLevel(),
                    player.getInventory());
            int placed = menu.getSlot(0).getItem().getCount();
            context.assertTrue(menu.getSlot(0).getItem().is(Items.RAW_IRON) && placed == 9, "熔炉里放了 " + placed + " 块粗铁");
            context.assertTrue(inBag(player, Items.RAW_IRON) == 0, "粗铁进了熔炉，背包里还有");
        });
        context.succeed();
    }

    private static void with(GameTestHelper context, Consumer<ServerPlayer> test) throws IOException {
        ServerPlayer player = context.makeMockServerPlayerInLevel();
        try {
            // 原版测试玩家是创造模式，取料退料按生存玩家验。
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().clearContent();
            var storage = (PlayerStorage) player;
            storage.bs3d$setInventory(storage.bs3d$getInventory().toBuilder().addWorn(WornContainer.newBuilder()
                    .setStackNbt(StackCodec.encode(ContainerItems.create(BASKET), player.registryAccess()))
                    .setMount(Mount.TORSO_BACK)
                    .setWaistAngleDegrees(ContainerTree.defaultAngle(Mount.TORSO_BACK))).build());
            test.accept(player);
        } finally {
            context.getLevel().getServer().getPlayerList().remove(player);
        }
    }

    private static void store(ServerPlayer player, ItemStack stack) {
        try {
            if (!InventoryAccess.tryStoreCarried(player, stack)) {
                throw new IllegalStateException("夹具没能存进背篓：" + stack);
            }
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void fillBag(ServerPlayer player) {
        try {
            for (int stored = 0; stored < BAG_LIMIT; stored++) {
                if (!InventoryAccess.tryStoreCarried(player, new ItemStack(Items.DIRT, 64))) {
                    return;
                }
            }
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
        throw new IllegalStateException("背篓塞了 " + BAG_LIMIT + " 组还没满");
    }

    private static CraftingMenu open(GameTestHelper context, ServerPlayer player) {
        var menu = new CraftingMenu(1, player.getInventory(),
                ContainerLevelAccess.create(context.getLevel(), player.blockPosition()));
        player.containerMenu = menu;
        return menu;
    }

    private static void place(GameTestHelper context, ServerPlayer player, RecipeBookMenu menu, String recipe, boolean max) {
        // 测试玩家的 isCreative() 写死为真，照抄原版那个参数会变成「放不下就扔地上」；这里按生存玩家传。
        menu.handlePlacement(max, false, recipe(context, recipe), context.getLevel(), player.getInventory());
    }

    private static RecipeHolder<?> recipe(GameTestHelper context, String path) {
        return context.getLevel().getServer().getRecipeManager()
                .byKey(ResourceKey.create(Registries.RECIPE, Identifier.withDefaultNamespace(path))).orElseThrow();
    }

    /** 合成格、物品栏、背包三处加起来应当正好是 expected。 */
    private static void total(GameTestHelper context, ServerPlayer player, CraftingMenu menu, Item item, int expected) {
        int grid = grid(menu, item);
        int slots = player.getInventory().countItem(item);
        int bag = inBag(player, item);
        context.assertTrue(grid + slots + bag == expected,
                item + " 总数应为 " + expected + "，格里 " + grid + "、物品栏 " + slots + "、背包 " + bag);
    }

    /** 合成格、物品栏、背包加上掉在地上的，正好是 expected。 */
    private static void same(GameTestHelper context, ServerPlayer player, CraftingMenu menu, Item item, int expected) {
        int count = everywhere(context, player, menu, item);
        context.assertTrue(count == expected, item + " 总数应为 " + expected + "，实际 " + count);
    }

    private static int everywhere(GameTestHelper context, ServerPlayer player, CraftingMenu menu, Item item) {
        int dropped = context.getLevel()
                .getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(DROP_RANGE)).stream()
                .map(ItemEntity::getItem).filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
        return (menu == null ? 0 : grid(menu, item)) + player.getInventory().countItem(item) + inBag(player, item) + dropped;
    }

    private static int grid(CraftingMenu menu, Item item) {
        return menu.getInputGridSlots().stream().filter(slot -> slot.getItem().is(item))
                .mapToInt(slot -> slot.getItem().getCount()).sum();
    }

    private static int inBag(ServerPlayer player, Item item) {
        return tree(player).items().stream().map(entry -> decode(player, entry.getStackNbt()))
                .filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
    }

    private static ContainerTree tree(ServerPlayer player) {
        var snapshot = InventoryAccess.snapshot(player);
        return new ContainerTree(player.registryAccess(), snapshot.equipment(), new ArrayList<>(snapshot.playerSlots()));
    }

    private static ItemStack decode(ServerPlayer player, com.google.protobuf.ByteString nbt) {
        return StackCodec.decode(nbt, player.registryAccess());
    }
}
