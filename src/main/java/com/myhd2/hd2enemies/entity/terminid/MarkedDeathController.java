package com.myhd2.hd2enemies.entity.terminid;

import com.myhd2.hd2enemies.entity.TerminidEntity;
import software.bernie.geckolib.animation.Animation;
import software.bernie.geckolib.animation.AnimationController;

/** Late tracking only. Keep the normal two-tick transition when the observer saw the kill. */
final class MarkedDeathController<T extends TerminidEntity> extends AnimationController<T> {
    MarkedDeathController(T actor, AnimationStateHandler<T> handler) {
        super(actor, "damage", 2, handler);
    }

    @Override
    protected double adjustTick(double tick) {
        double local = super.adjustTick(tick);
        long start = animatable.deathStartTick();
        if (!animatable.level().isClientSide() || start == -1 || !animatable.isDying()) return local;
        transitionLength(0);
        if (currentAnimation == null || currentAnimation.loopType() != Animation.LoopType.HOLD_ON_LAST_FRAME
                || getAnimationState() == State.TRANSITIONING) return local;
        double age = animatable.level().getGameTime() - start - 2;
        return Math.min(currentAnimation.animation().length(), Math.max(local, age));
    }
}
