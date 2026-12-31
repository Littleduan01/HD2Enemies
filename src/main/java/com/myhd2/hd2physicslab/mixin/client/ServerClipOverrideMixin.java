package com.myhd2.hd2physicslab.mixin.client;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.net.AnimStateClient;
import com.myhd2.hd2physicslab.NativeAction;
import com.myhd2.hd2physicslab.OrdinaryLimbs;
import com.myhd2.hd2physicslab.net.OrdinaryRender;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import software.bernie.geckolib.animation.RawAnimation;
@Mixin(TerminidEntity.class)
public abstract class ServerClipOverrideMixin {
    @Inject(method = "forcedAnimation", at = @At("RETURN"), cancellable = true, remap = false)
    private void hd2lab$serverClip(CallbackInfoReturnable<RawAnimation> cir) {
        try {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            if (cir.getReturnValue() != null) {
                return; // an explicit /hd2enemy anim force wins over the server clock
            }
            TerminidEntity self = (TerminidEntity) (Object) this;
            var clock = AnimStateClient.clockFor(self.getId());
            // Let the synchronized injury mask select the native front/rear crawl and blend.
            if (self instanceof com.myhd2.hd2enemies.entity.terminid.WarriorEntity && self.collapsed()
                    && (clock == null || !clock.forced())) return;
            String clip = AnimStateClient.clipFor(self.getId());
            if (OrdinaryRender.applies(self) && (NativeAction.first(clip) != null || OrdinaryLimbs.isCrawl(clip))
                    && !AnimStateClient.clockFor(self.getId()).forced()) return;
            if (clip != null) {
                AnimStateClient.noteForced(self.getId(), clip);
                cir.setReturnValue(RawAnimation.begin().thenLoop(clip));
            }
        } catch (Throwable ignored) {
        }
    }
}
