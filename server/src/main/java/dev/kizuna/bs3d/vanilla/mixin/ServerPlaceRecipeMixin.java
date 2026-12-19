package dev.kizuna.bs3d.vanilla.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.kizuna.bs3d.vanilla.server.BagMaterials;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.recipebook.ServerPlaceRecipe;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.StackedItemContents;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 配方书快捷填入把随身容器接在原版物品栏后面：工作台、随身合成和三种熔炉都走这一个类。 */
@Mixin(ServerPlaceRecipe.class)
abstract class ServerPlaceRecipeMixin {
    @Shadow
    @Final
    private Inventory inventory;

    @Shadow
    @Final
    private List<Slot> slotsToClear;

    /** 这一次填入从随身容器取了几件；每点一次配方原版都新建一个实例。 */
    @Unique
    private int bs3dVanilla$taken;

    @WrapOperation(
            method = "placeRecipe(Lnet/minecraft/recipebook/ServerPlaceRecipe$CraftingMenuAccess;IILjava/util/List;Ljava/util/List;Lnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/world/item/crafting/RecipeHolder;ZZ)Lnet/minecraft/world/inventory/RecipeBookMenu$PostPlaceAction;",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/player/Inventory;fillStackedContents(Lnet/minecraft/world/entity/player/StackedItemContents;)V"))
    private static void bs3dVanilla$countBags(
            Inventory inventory, StackedItemContents contents, Operation<Void> original) {
        original.call(inventory, contents);
        BagMaterials.account(inventory, contents);
    }

    @WrapMethod(method = "moveItemToGrid")
    private int bs3dVanilla$fillFromBags(Slot slot, Holder<Item> item, int count, Operation<Integer> original) {
        int left = original.call(slot, item, count);
        if (left != -1) {
            return left;
        }
        int rest = BagMaterials.fill(inventory, slot, item, count);
        if (rest != -1) {
            bs3dVanilla$taken += count - rest;
        }
        return rest;
    }

    @Inject(method = "tryPlaceRecipe", at = @At("RETURN"))
    private void bs3dVanilla$announce(CallbackInfoReturnable<RecipeBookMenu.PostPlaceAction> callback) {
        BagMaterials.announce(inventory, bs3dVanilla$taken);
    }

    @WrapMethod(method = "testClearGrid")
    private boolean bs3dVanilla$makeRoomInBags(Operation<Boolean> original) {
        return original.call() || BagMaterials.makeRoom(inventory, slotsToClear, original::call);
    }

    @WrapOperation(method = "clearGrid",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/player/Inventory;placeItemBackInInventory(Lnet/minecraft/world/item/ItemStack;Z)V"))
    private void bs3dVanilla$overflowToBags(
            Inventory inventory, ItemStack stack, boolean sendPackets, Operation<Void> original) {
        BagMaterials.giveBack(inventory, stack);
        original.call(inventory, stack, sendPackets);
    }
}
