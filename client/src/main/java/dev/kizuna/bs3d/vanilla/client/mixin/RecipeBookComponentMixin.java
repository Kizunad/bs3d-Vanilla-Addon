package dev.kizuna.bs3d.vanilla.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.kizuna.bs3d.vanilla.client.VanillaClient;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.StackedItemContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 配方书判定可合成时把随身容器里的材料也算上；容器变了就重算。 */
@Mixin(RecipeBookComponent.class)
abstract class RecipeBookComponentMixin {
    @Unique
    private long bs3dVanilla$counted;

    @Shadow
    private void updateStackedContents() {}

    @Shadow
    public abstract boolean isVisible();

    @WrapOperation(method = {"initVisuals", "updateStackedContents"},
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/player/Inventory;fillStackedContents(Lnet/minecraft/world/entity/player/StackedItemContents;)V"))
    private void bs3dVanilla$countBags(Inventory inventory, StackedItemContents contents, Operation<Void> original) {
        original.call(inventory, contents);
        bs3dVanilla$counted = VanillaClient.instance().countMaterials(contents);
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void bs3dVanilla$recount(CallbackInfo callback) {
        // 原版只在物品栏变动时重算；随身容器单独变了（取料、存入、刚连上）看修订号。
        if (isVisible() && VanillaClient.instance().materialsRevision() != bs3dVanilla$counted) {
            updateStackedContents();
        }
    }
}
