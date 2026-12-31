package com.myhd2.hd2enemies.client.bile;

import com.myhd2.hd2enemies.combat.bile.BileMouthKinematics;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** The same absolute model point as the server's baked trajectory, in the live jaw pose. */
public record BileNozzle(Vec3 position, Vec3 forward) {
    public static BileNozzle sample(Matrix4f inverseRoot, Matrix4f jaw, Vec3 origin) {
        // renderCubesOfBone runs after translating back from the pivot. Undo only the
        // camera/root frame, retaining the entity scale, yaw, pose and jaw rotation.
        Matrix4f relative = inverseRoot.mul(jaw, new Matrix4f());
        Vec3 bind = BileMouthKinematics.BIND_LOCAL;
        Vector3f p = relative.transformPosition(new Vector3f((float) -bind.x, (float) bind.y, (float) bind.z));
        Vector3f f = relative.transformDirection(new Vector3f(0, -.15F, -1));
        if (!p.isFinite() || !f.isFinite() || f.lengthSquared() < 1e-8F) return null;
        f.normalize();
        return new BileNozzle(origin.add(p.x, p.y, p.z), new Vec3(f.x, f.y, f.z));
    }

    public static float radius(float jet, boolean core, double distance) {
        // The refined mouth opening is ~4.5 model pixels tall. Constrain even burst
        // ripples inside the lips, then smoothly recover the full ballistic jet.
        float throat = Math.min(jet, core ? .058F : .105F);
        float t = (float) Math.clamp(distance / .40, 0, 1);
        return throat + (jet - throat) * t * t * (3 - 2 * t);
    }
}
