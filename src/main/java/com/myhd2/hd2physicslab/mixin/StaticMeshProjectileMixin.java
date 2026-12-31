package com.myhd2.hd2physicslab.mixin;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.myhd2.hd2physicslab.MultipartHits;
import com.myhd2.hd2physicslab.MovingMeshImpact;
import com.myhd2.hd2physicslab.RenderTimeServer;
import com.myhd2.hd2physicslab.StaticMeshShots.BoundFrame;
import com.myhd2.hd2physicslab.StaticMeshShots.ProjectileFrame;
import com.myhd2.hd2physicslab.net.RenderTimePayload;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
@Mixin(value = EntityKineticBullet.class, remap = false)
public abstract class StaticMeshProjectileMixin implements ProjectileFrame {
    @Unique
    private BoundFrame hd2lab$meshFrame;
    @Unique
    private RenderTimeServer.Entry hd2lab$renderFrame;
    @Unique
    private Map<UUID, MovingMeshImpact> hd2lab$meshImpacts;
    @Unique
    private long hd2lab$meshImpactTick = Long.MIN_VALUE;
    @Unique private MultipartHits hd2lab$contacts;
    @ModifyExpressionValue(method = "onHitEntity(Lcom/tacz/guns/util/TacHitResult;"
            + "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At(value = "INVOKE", target = "Lcom/tacz/guns/api/event/common/EntityHurtByGunEvent$Pre;"
                    + "getHurtEntity()Lnet/minecraft/world/entity/Entity;"), require = 1, allow = 1)
    private Entity hd2lab$recordContact(Entity victim) {
        if (victim != null && !victim.level().isClientSide()) {
            UUID parent = MultipartHits.parentId(victim);
            if (parent != null) {
                if (hd2lab$contacts == null) hd2lab$contacts = new MultipartHits();
                hd2lab$contacts.record(parent);
            }
        }
        return victim;
    }
    @Override
    public boolean hd2lab$contacted(UUID parent) {
        return hd2lab$contacts != null && hd2lab$contacts.contains(parent);
    }
    @Override
    public void hd2lab$clearContacts() {
        hd2lab$contacts = null;
    }
    @Unique private Map<UUID, Vec3> hd2lab$ordinary;
    @Unique private Vec3 hd2lab$from;
    @Unique private Vec3 hd2lab$to;
    @Override
    public void hd2lab$ordinarySweep(Vec3 start, Vec3 end, Map<UUID, Vec3> hits) {
        hd2lab$ordinary = hits;
        hd2lab$from = hits == null ? null : start;
        hd2lab$to = hits == null ? null : end;
    }
    @Override
    public Vec3 hd2lab$takeOrdinaryPoint(UUID id, Vec3 start, Vec3 end) {
        if (hd2lab$ordinary == null || hd2lab$from != start || hd2lab$to != end) return null;
        Vec3 point = hd2lab$ordinary.remove(id);
        if (hd2lab$ordinary.isEmpty()) hd2lab$ordinarySweep(null, null, null);
        return point;
    }
    @Override
    public void hd2lab$bindStaticFrame(BoundFrame frame) {
        hd2lab$meshFrame = frame;
    }
    @Override
    public BoundFrame hd2lab$staticFrame() {
        return hd2lab$meshFrame;
    }
    @Override
    public void hd2lab$bindRenderFrame(RenderTimeServer.Entry frame) {
        hd2lab$renderFrame = frame;
    }
    @Override
    public RenderTimeServer.Entry hd2lab$renderFrame() {
        return hd2lab$renderFrame;
    }
    @Override
    public void hd2lab$recordMeshImpact(MovingMeshImpact impact) {
        if (hd2lab$meshImpacts == null) {
            hd2lab$meshImpacts = new HashMap<>();
        } else if (impact.tick() != hd2lab$meshImpactTick) {
            hd2lab$meshImpacts.clear();
        }
        hd2lab$meshImpactTick = impact.tick();
        if (hd2lab$meshImpacts.size() < RenderTimePayload.MAX_TARGETS + 1
                || hd2lab$meshImpacts.containsKey(impact.target())) {
            hd2lab$meshImpacts.put(impact.target(), impact);
        }
    }
    @Override
    public MovingMeshImpact hd2lab$takeMeshImpact(UUID target, long tick, Vec3 point) {
        if (hd2lab$meshImpacts == null || hd2lab$meshImpactTick != tick) {
            hd2lab$meshImpacts = null;
            return null;
        }
        MovingMeshImpact impact = hd2lab$meshImpacts.get(target);
        if (impact == null || !(impact.worldPoint().distanceToSqr(point) <= 1.0e-12)) {
            return null;
        }
        return hd2lab$meshImpacts.remove(target);
    }
}
