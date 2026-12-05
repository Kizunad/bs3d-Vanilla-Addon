package dev.kizuna.bs3d.vanilla.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;

/** 放不下时的失败声：两下闷响，本附属自己的一段，不和完成声、开合声共用。只在客户端界面上播，不进世界。 */
final class RejectSound {
    private static final SoundEvent EVENT = SoundEvent.createVariableRangeEvent(
            Identifier.fromNamespaceAndPath("bs3d_vanilla_addon", "ui.store_rejected"));
    private static final float PITCH = 1.0f;

    private RejectSound() {}

    static void play() {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(EVENT, PITCH));
    }
}
