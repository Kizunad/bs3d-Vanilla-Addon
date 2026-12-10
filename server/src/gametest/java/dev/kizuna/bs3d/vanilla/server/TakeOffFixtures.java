package dev.kizuna.bs3d.vanilla.server;

import dev.kizuna.backpack3d.item.WearableRemoval;
import java.util.function.Supplier;
import net.fabricmc.api.ModInitializer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 两件由附属接管取下的穿戴物：夹板取下换回一根木棍，缠布取下什么也不回。 */
public final class TakeOffFixtures implements ModInitializer {
    static final Identifier SPLINT = Identifier.fromNamespaceAndPath("bs3d_vanilla_gametest", "splint");
    static final Identifier WRAP = Identifier.fromNamespaceAndPath("bs3d_vanilla_gametest", "wrap");

    @Override
    public void onInitialize() {
        WearableRemoval.register(SPLINT, new GivesBack(() -> new ItemStack(Items.STICK)));
        WearableRemoval.register(WRAP, new GivesBack(() -> ItemStack.EMPTY));
    }

    /** 登记时物品组件还没绑定，不能先建好物品栈，取下时再建。 */
    private record GivesBack(Supplier<ItemStack> result) implements WearableRemoval.Handler {
        @Override
        public WearableRemoval.Warning warning(ItemStack worn) {
            return null;
        }

        @Override
        public ItemStack takenOff(ItemStack worn) {
            return result.get();
        }
    }
}
