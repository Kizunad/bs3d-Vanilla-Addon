package dev.kizuna.bs3d.vanilla.server;

import dev.kizuna.backpack3d.protocol.StackCodec;
import dev.kizuna.backpack3d.protocol.pb.VolumeProtocol.Container;
import dev.kizuna.backpack3d.server.InventoryAccess;
import dev.kizuna.backpack3d.service.ContainerTree;
import dev.kizuna.bs3d.vanilla.protocol.RecipeMaterials;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.StackedItemContents;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 配方书快捷填入用到随身容器的三件事：统计、取料、退料。取料先原版物品栏后随身容器，容器之间按随身树的顺序。
 * 只碰身上和物品栏里的容器；地面上的背包、挂件格里的东西不算。
 */
public final class BagMaterials {
    private BagMaterials() {}

    private record Stored(String id, ItemStack stack) {}

    /** 把随身容器里能当材料的东西计入 contents。 */
    public static void account(Inventory inventory, StackedItemContents contents) {
        if (inventory.player instanceof ServerPlayer player) {
            stored(player, InventoryAccess.snapshot(player)).forEach(entry -> contents.accountStack(entry.stack()));
        }
    }

    /**
     * 原版物品栏里没有这种料时，从随身容器取最多 count 个放进合成格。
     *
     * @return 还差几个；容器里也没有时为 -1，和原版 moveItemToGrid 的约定一样
     */
    public static int fill(Inventory inventory, Slot slot, Holder<Item> item, int count) {
        if (!(inventory.player instanceof ServerPlayer player)) {
            return -1;
        }
        var snapshot = InventoryAccess.snapshot(player);
        ItemStack placed = slot.getItem();
        for (Stored entry : stored(player, snapshot)) {
            ItemStack stack = entry.stack();
            if (!stack.is(item) || !placed.isEmpty() && !ItemStack.isSameItemSameComponents(placed, stack)) {
                continue;
            }
            int taken = Math.min(count, stack.getCount());
            // 先从存档里扣掉再放进格子；扣不成会抛出，格子不动。
            InventoryAccess.rewriteStored(player, snapshot.equipment().getRevision(),
                    Map.of(entry.id(), stack.copyWithCount(stack.getCount() - taken)));
            if (placed.isEmpty()) {
                slot.set(stack.copyWithCount(taken));
            } else {
                placed.grow(taken);
            }
            return count - taken;
        }
        return -1;
    }

    /** 一次填入结束：告诉玩家的页面从随身容器取了几件料，一件没取就不说。 */
    public static void announce(Inventory inventory, int taken) {
        if (taken > 0 && inventory.player instanceof ServerPlayer player) {
            VanillaServer.materialsTaken(player, taken);
        }
    }

    /** 合成格退料：先进原版物品栏，放不下的进随身容器。stack 里剩下的是哪儿都放不下的。 */
    public static void giveBack(Inventory inventory, ItemStack stack) {
        // 创造模式物品栏满时原版 add 会直接清掉栈，交给原版自己处理。
        if (!(inventory.player instanceof ServerPlayer player) || player.hasInfiniteMaterials()) {
            return;
        }
        inventory.add(stack);
        if (!stack.isEmpty()) {
            store(player, stack);
        }
    }

    /**
     * 原版判定物品栏放不下合成格里的料时，把放不下的几格先收进随身容器。
     *
     * @param fits 原版的判定，每收走一格重新问一次
     * @return 现在放得下了
     */
    public static boolean makeRoom(Inventory inventory, List<Slot> grid, java.util.function.BooleanSupplier fits) {
        if (!(inventory.player instanceof ServerPlayer player)) {
            return false;
        }
        for (Slot slot : grid) {
            ItemStack stack = slot.getItem().copy();
            if (stack.isEmpty() || !store(player, stack)) {
                continue;
            }
            slot.set(ItemStack.EMPTY);
            if (fits.getAsBoolean()) {
                return true;
            }
        }
        return false;
    }

    private static boolean store(ServerPlayer player, ItemStack stack) {
        try {
            return InventoryAccess.tryStoreCarried(player, stack);
        } catch (IOException failure) {
            throw new UncheckedIOException("随身容器保存失败", failure);
        }
    }

    private static List<Stored> stored(ServerPlayer player, InventoryAccess.Snapshot snapshot) {
        var tree = new ContainerTree(player.registryAccess(), snapshot.equipment(),
                new ArrayList<>(snapshot.playerSlots()));
        var bags = tree.containers().stream().map(Container::getId).collect(Collectors.toSet());
        List<Stored> result = new ArrayList<>();
        for (var item : tree.items()) {
            // 穿在身上的容器自己也在清单里，它的 container 不是容器 ID。
            if (!bags.contains(item.getContainer())) {
                continue;
            }
            ItemStack stack = StackCodec.decode(item.getStackNbt(), player.registryAccess());
            if (RecipeMaterials.usable(stack)) {
                result.add(new Stored(item.getId(), stack));
            }
        }
        return result;
    }
}
