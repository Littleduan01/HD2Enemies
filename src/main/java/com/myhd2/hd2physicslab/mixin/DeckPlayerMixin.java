package com.myhd2.hd2physicslab.mixin;

import com.myhd2.hd2physicslab.collision.TitanDeck;
import com.myhd2.hd2physicslab.collision.ChargerDeck;
import com.myhd2.hd2enemies.entity.terminid.BehemothChargerEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Player.class, remap = false)
public abstract class DeckPlayerMixin {
    @Unique private TitanDeck.Contact hd2deck$prior;
    @Unique private Vec3 hd2deck$beforeWalk = Vec3.ZERO;

    @Inject(method = "tick", at = @At("HEAD"), remap = false)
    private void hd2deck$carry(CallbackInfo ci) {
        Player player = (Player) (Object) this;
        if (player.isLocalPlayer()) {
            TitanDeck.carry(player, hd2deck$prior);
            hd2deck$beforeWalk = player.position();
        }
    }

    // Capture the first landing immediately, even if the following sample is a step uphill.
    @Inject(method = "tick", at = @At("TAIL"), remap = false)
    private void hd2deck$land(CallbackInfo ci) {
        Player player = (Player) (Object) this;
        if (player.isLocalPlayer()) {
            hd2deck$prior = TitanDeck.afterWalk(player, hd2deck$beforeWalk);
        }
    }

    // Vanilla's sneak check only queries real blocks. Apply its edge guard to the virtual top too.
    @Inject(method = "maybeBackOffFromEdge", at = @At("HEAD"), cancellable = true, remap = false)
    private void hd2deck$sneak(Vec3 step, MoverType cause, CallbackInfoReturnable<Vec3> ci) {
        Player player = (Player) (Object) this;
        if ((cause != MoverType.SELF && cause != MoverType.PLAYER) || !player.isShiftKeyDown()
                || !player.onGround() || step.y > 0 || step.horizontalDistanceSqr() > 4
                || !TitanDeck.eligible(player)) return;
        TitanDeck.Contact hit = TitanDeck.contact(player);
        BehemothChargerEntity charger = hit == null ? ChargerDeck.support(player) : null;
        if (hit == null && charger == null) return;
        double x = step.x, z = step.z;
        while (x != 0 && !hd2deck$supported(player, hit, charger, x, 0)) x = hd2deck$shrink(x);
        while (z != 0 && !hd2deck$supported(player, hit, charger, 0, z)) z = hd2deck$shrink(z);
        while (x != 0 && z != 0 && !hd2deck$supported(player, hit, charger, x, z)) {
            x = hd2deck$shrink(x);
            z = hd2deck$shrink(z);
        }
        ci.setReturnValue(new Vec3(x, step.y, z));
    }

    @Unique private static double hd2deck$shrink(double d) {
        return Math.abs(d) <= .05 ? 0 : d - Math.copySign(.05, d);
    }

    @Unique private static boolean hd2deck$supported(Player p, TitanDeck.Contact hit,
                                                     BehemothChargerEntity charger, double x, double z) {
        var feet = p.getBoundingBox().move(x, 0, z);
        return (hit != null ? TitanDeck.over(hit.frame(), feet) : ChargerDeck.canStep(charger, feet, p.maxUpStep()))
                || !p.level().noCollision(p, feet.move(0, -p.maxUpStep(), 0));
    }
}
