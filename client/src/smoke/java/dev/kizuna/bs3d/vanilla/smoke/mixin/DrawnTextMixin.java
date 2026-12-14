package dev.kizuna.bs3d.vanilla.smoke.mixin;

import dev.kizuna.bs3d.vanilla.smoke.DrawnText;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 只给语言验收用：把画到界面上的字交给 {@link DrawnText}；没开记录时什么都不做。三种入参各挂一处，重复记不要紧。 */
@Mixin(GuiGraphicsExtractor.class)
public abstract class DrawnTextMixin {
    @Inject(method = "text(Lnet/minecraft/client/gui/Font;Ljava/lang/String;IIIZ)V", at = @At("HEAD"))
    private void bs3dVanillaSmoke$string(Font font, String text, int x, int y, int color, boolean shadow,
            CallbackInfo callback) {
        DrawnText.add(text);
    }

    @Inject(method = "text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/util/FormattedCharSequence;IIIZ)V",
            at = @At("HEAD"))
    private void bs3dVanillaSmoke$sequence(Font font, FormattedCharSequence text, int x, int y, int color,
            boolean shadow, CallbackInfo callback) {
        DrawnText.add(text);
    }

    @Inject(method = "text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)V",
            at = @At("HEAD"))
    private void bs3dVanillaSmoke$component(Font font, Component text, int x, int y, int color, boolean shadow,
            CallbackInfo callback) {
        DrawnText.add(text.getString());
    }
}
