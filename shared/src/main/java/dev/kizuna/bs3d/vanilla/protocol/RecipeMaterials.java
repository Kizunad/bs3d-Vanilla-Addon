package dev.kizuna.bs3d.vanilla.protocol;

import dev.kizuna.backpack3d.item.AccessoryItems;
import dev.kizuna.backpack3d.item.ContainerItems;
import dev.kizuna.backpack3d.item.WearableItems;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/** 随身容器里哪些东西算配方书的材料。客户端判定可合成、服务端取料用同一条，两边不会对不上。 */
public final class RecipeMaterials {
    private RecipeMaterials() {}

    public static boolean usable(ItemStack stack) {
        // 原版规矩：用旧的、附了魔的、改过名的不当材料。容器、穿戴物和挂件不拆，要用先自己拿出来。
        return !stack.isEmpty() && Inventory.isUsableForCrafting(stack)
                && ContainerItems.definition(stack) == null
                && WearableItems.definition(stack) == null
                && AccessoryItems.definition(stack) == null;
    }
}
