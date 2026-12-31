package com.myhd2.hd2physicslab;

import com.myhd2.hd2enemies.combat.ImpactMarks;
import com.myhd2.hd2enemies.combat.TerminidDamagePipeline;
import com.myhd2.hd2enemies.combat.TerminidHitResolver;
import com.myhd2.hd2enemies.entity.TerminidEntity;
import com.myhd2.hd2physicslab.MeshBounds.Ray;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Cosmetic only. Resolve against the same visible quads/triangles as ExactMesh,
 * before any parts break. Supports both cube faces and refined poly_mesh faces.
 */
public final class ImpactSurface {
    private static long lastWarning;
    private ImpactSurface() {}

    public static boolean supported(String species) {
        return "bile_titan".equals(species) || "behemoth_charger".equals(species);
    }

    // For cube faces: origin=A, u=AB, v=AD (poly=null).
    // For poly_mesh faces: orthonormal tangent frame (u=|width|*t, v=|height|*b) over exact polygon poly=[u0,v0,...].
    record Face(int id, double x, double y, double z, double ux, double uy, double uz,
                double vx, double vy, double vz, double nx, double ny, double nz, double[] poly) {
        Face(int id, double x, double y, double z, double ux, double uy, double uz,
             double vx, double vy, double vz) {
            this(id, x, y, z, ux, uy, uz, vx, vy, vz,
                    uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx, null);
        }
    }

    /** Build an ImpactSurface face matching PolyMeshConverter's GeoQuad vertices and outward normal. */
    static Face polyFace(int id, double[] v0, double[] v1, double[] v2, double[] v3) {
        double e1x = v1[0] - v0[0], e1y = v1[1] - v0[1], e1z = v1[2] - v0[2];
        double e2x = v2[0] - v0[0], e2y = v2[1] - v0[1], e2z = v2[2] - v0[2];
        // PolyMeshConverter normal = e2 x e1 (outward for our refined poly_mesh export).
        double nx = e2y * e1z - e2z * e1y;
        double ny = e2z * e1x - e2x * e1z;
        double nz = e2x * e1y - e2y * e1x;
        double nLen = Math.sqrt(nx * nx + ny * ny + nz * nz);
        double e1Len = Math.sqrt(e1x * e1x + e1y * e1y + e1z * e1z);
        if (!(nLen > 1e-10 && e1Len > 1e-10)) return null;
        nx /= nLen; ny /= nLen; nz /= nLen;
        double tx = e1x / e1Len, ty = e1y / e1Len, tz = e1z / e1Len;
        double bx = ny * tz - nz * ty;
        double by = nz * tx - nx * tz;
        double bz = nx * ty - ny * tx;
        double bLen = Math.sqrt(bx * bx + by * by + bz * bz);
        if (!(bLen > 1e-10)) return null;
        bx /= bLen; by /= bLen; bz /= bLen;
        int count = v3 == null ? 3 : 4;
        double[][] verts = v3 == null ? new double[][]{v0, v1, v2} : new double[][]{v0, v1, v2, v3};
        double[] uvRaw = new double[count * 2];
        double uMin = Double.POSITIVE_INFINITY, uMax = Double.NEGATIVE_INFINITY;
        double wMin = Double.POSITIVE_INFINITY, wMax = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            double rx = verts[i][0] - v0[0], ry = verts[i][1] - v0[1], rz = verts[i][2] - v0[2];
            double u = rx * tx + ry * ty + rz * tz;
            double w = rx * bx + ry * by + rz * bz;
            uvRaw[i * 2] = u;
            uvRaw[i * 2 + 1] = w;
            if (u < uMin) uMin = u;
            if (u > uMax) uMax = u;
            if (w < wMin) wMin = w;
            if (w > wMax) wMax = w;
        }
        double width = uMax - uMin, height = wMax - wMin;
        if (!(width > 1e-10 && height > 1e-10)) return null;
        double[] poly = new double[count * 2];
        for (int i = 0; i < count; i++) {
            poly[i * 2] = (uvRaw[i * 2] - uMin) / width;
            poly[i * 2 + 1] = (uvRaw[i * 2 + 1] - wMin) / height;
        }
        return new Face(id,
                v0[0] + uMin * tx + wMin * bx,
                v0[1] + uMin * ty + wMin * by,
                v0[2] + uMin * tz + wMin * bz,
                tx * width, ty * width, tz * width,
                bx * height, by * height, bz * height,
                nx, ny, nz, poly);
    }

    private static boolean insidePolygon(double u, double v, double[] poly) {
        int n = poly.length / 2;
        boolean pos = false, neg = false;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            double x0 = poly[i * 2], y0 = poly[i * 2 + 1];
            double x1 = poly[j * 2], y1 = poly[j * 2 + 1];
            double cross = (x1 - x0) * (v - y0) - (y1 - y0) * (u - x0);
            if (cross > 1e-6) pos = true;
            else if (cross < -1e-6) neg = true;
            if (pos && neg) return false;
        }
        return true;
    }

    static ImpactMarks.Contact locate(String bone, List<Face> faces, Ray at, boolean graze) {
        if (faces == null) return null;
        double best = 0;
        ImpactMarks.Contact contact = null;
        for (Face f : faces) {
            double x = at.x - f.x, y = at.y - f.y, z = at.z - f.z;
            double area2 = f.nx * f.nx + f.ny * f.ny + f.nz * f.nz;
            double distance = x * f.nx + y * f.ny + z * f.nz;
            if (!(distance * distance <= 1e-12 * area2)) continue;
            double front = -(f.nx * at.dx + f.ny * at.dy + f.nz * at.dz);
            if (!(front > 0 && front * front > best * area2)) continue;
            double w2 = f.ux * f.ux + f.uy * f.uy + f.uz * f.uz;
            double h2 = f.vx * f.vx + f.vy * f.vy + f.vz * f.vz;
            double u = (x * f.ux + y * f.uy + z * f.uz) / w2;
            double v = (x * f.vx + y * f.vy + z * f.vz) / h2;
            if (u < -1e-6 || u > 1.000001 || v < -1e-6 || v > 1.000001) continue;
            if (f.poly != null && !insidePolygon(u, v, f.poly)) continue;
            best = front * front / area2;
            contact = ImpactMarks.contact(bone, f.id, u, v, Math.sqrt(w2), Math.sqrt(h2), graze);
        }
        return contact;
    }

    public record Pick(ImpactMarks.Contact mark, String bone, String path) {
        public void commit(TerminidEntity actor, Entity bullet, TerminidDamagePipeline.HitResult result,
                           boolean wasBleeding) {
            var before = actor.impacts();
            boolean removed = result.gibbed() || actor.isRemoved();
            if (mark != null && !removed) {
                actor.recordImpact(mark, result.dealt() > 0 && result.penMultiplier() > 0,
                        !wasBleeding && actor.isBleeding());
            }
            if (com.myhd2.hd2core.debug.CombatTrace.combat()) {
                var after = actor.impacts();
                String outcome = removed ? "removed" : mark == null ? "skip"
                        : before == after ? "unchanged" : before.size() == after.size() ? "merged" : "added";
                com.myhd2.hd2enemies.HD2Enemies.logger().info(
                        "[impact-mark] id={} bullet={} part={} path={} bone={} face={} result={} count={}",
                        actor.getId(), bullet == null ? -1 : bullet.getId(), result.part().id(), path, bone,
                        mark == null ? -1 : ImpactMarks.face(mark.location()), outcome, after.size());
            }
        }
    }

    public static Pick resolve(TerminidEntity actor, TerminidHitResolver.PartHitResult hit,
                               Entity bullet, Vec3 point, Vec3 velocity) {
        if (!supported(actor.speciesId().getPath())) return null;
        if (hit.meshBone() != null) return new Pick(hit.mark(), hit.meshBone(), "mesh");
        if (point == null || velocity == null) return new Pick(null, null, "no-ray");
        try {
            return recast(actor, bullet, point, velocity);
        } catch (RuntimeException unavailable) {
            long now = System.nanoTime();
            if (lastWarning == 0 || now - lastWarning > 30_000_000_000L) {
                lastWarning = now;
                com.myhd2.hd2enemies.HD2Enemies.logger().warn("Skipping impact mark for {}",
                        actor.speciesId(), unavailable);
            }
            return new Pick(null, null, "unavailable");
        }
    }

    private static Pick recast(TerminidEntity actor, Entity bullet, Vec3 point, Vec3 velocity) {
        if (!MeshHit.enabled() || actor.isPassenger() || actor.isStaggered() || actor.isEmerging()
                || actor.collapsed() || !LabReactions.clip(actor).isEmpty()) return new Pick(null, null, "pose-blocked");
        var entry = AnimClock.entry(actor.getId());
        if (entry == null || entry.forced()) return new Pick(null, null, "no-clock");
        String species = actor.speciesId().getPath();
        boolean titan = "bile_titan".equals(species);
        boolean stomp = titan && entry.action() != null && entry.action().stomp();
        if (entry.action() != null && !stomp) return new Pick(null, null, "unsupported-action");
        long now = actor.level().getGameTime();
        double visual = now;
        double yaw = 180 - actor.yBodyRot;
        if (titan && bullet instanceof Projectile projectile) {
            var shot = StaticMeshShots.renderFrame(projectile);
            var frame = shot == null ? null : shot.target(actor);
            if (frame != null && frame.animationStart() == entry.startTick()
                    && frame.brokenMask() == actor.visualMask()
                    && Math.abs(frame.renderTime() - now) <= 1) {
                visual = frame.renderTime();
                yaw = frame.yaw();
            }
        }
        double length = ServerPose.clipLength(species, entry.clip());
        long tick = (long) Math.floor(visual);
        double phase = stomp ? entry.action().sample(entry.clip(), entry.startTick(), visual, length)
                : OrdinaryLoops.phase(species, entry.clip(), entry.startTick(), tick, visual - tick, length);
        if (!Double.isFinite(phase)) return new Pick(null, null, "transition");
        double scale = MeshHit.renderScaleOf(actor);
        Vec3 unit = velocity.normalize();
        double angle = Math.toRadians(yaw);
        double c = Math.cos(angle), s = Math.sin(angle);
        Vec3 from = point.subtract(actor.position()).scale(1 / scale);
        double x = c * from.x - s * from.z, y = from.y - .01, z = s * from.x + c * from.z;
        double dx = c * unit.x - s * unit.z, dy = unit.y, dz = s * unit.x + c * unit.z;
        var pose = surfacePose(actor, species, entry.clip(), phase, stomp, visual);
        if (pose == null) return new Pick(null, null, "overlay");
        double back = .25;
        if (titan && bullet instanceof Projectile projectile && projectile.getOwner() != null) {
            back = Math.clamp(point.subtract(projectile.getOwner().getEyePosition()).dot(unit) / scale, 0, 3);
        }
        double span = back + 1.75;
        var hit = pose.trace(0, x - back * dx, y - back * dy, z - back * dz, dx * span, dy * span, dz * span);
        if (hit == null) return new Pick(null, null, stomp ? "stomp-miss" : "loop-miss");
        return new Pick(pose.contact(hit, dx, dy, dz), hit.bone(), stomp ? "stomp" : "loop");
    }

    private static ExactMesh.Prepared surfacePose(TerminidEntity actor, String species, String clip,
                                                  double phase, boolean stomp, double visual) {
        var overlay = actor.getEntityData().get(LabPose.POSE);
        if (overlay.isEmpty() && !stomp)
            return ExactMesh.prepare(actor.definition(), actor.visualMask(), clip, phase);
        if (overlay.contains("handoff") || overlay.getBoolean("titanTripod")) return null;
        String cut = M55Pose.cutRoot(overlay.getString("cut"));
        double[][] transforms;
        if (overlay.isEmpty() || overlay.getBoolean("visibilityOnly")) {
            transforms = stomp && actor instanceof com.myhd2.hd2enemies.entity.terminid.BileTitanEntity titan
                    ? TitanAttackPose.transforms(titan, clip, phase, visual)
                    : ServerPose.transforms(species, clip, phase, null);
        } else {
            long age = actor.level().getGameTime() - overlay.getLong("tick");
            if (!overlay.contains("tick") || age < 0 || age > 2) return null;
            if (overlay.getBoolean("autoGait") && "bile_titan".equals(species)) {
                transforms = M55Pose.collapseTransforms(overlay, true, clip, phase);
            } else if (Impulse.transientLean(actor.getUUID()) && !overlay.contains("rx")
                    && overlay.contains("pitch") && overlay.contains("roll")) {
                var root = M55Pose.root(overlay, overlay.getFloat("pitch"), true);
                transforms = ServerPose.transformsWithOverrides(species, clip, phase, java.util.Map.of("boss", root));
            } else return null;
        }
        return ExactMesh.preparePose(actor.definition(), actor.visualMask(), transforms, cut);
    }
}
