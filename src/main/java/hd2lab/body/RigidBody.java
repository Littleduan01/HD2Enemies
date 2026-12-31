package hd2lab.body;

import hd2lab.math.Quat;
import hd2lab.math.Vec;
import hd2lab.math.Vec3;

/**
 * One rigid body for / EXP-V4: mass, a box inertia tensor, and the six state numbers
 * XPBD actually integrates (position + orientation, velocity + angular velocity).
 *
 * <p><b>Why the state is doubles and not {@link Vec3}.</b> V3's version stored immutable records, so
 * every constraint correction produced a new object: four creatures cost 4.6 MB per tick, 92-410
 * MB/s at 20 Hz, which is a GC problem long before it is a CPU problem. The solver now reads and
 * writes doubles; the record-based accessors below still exist for tests and for the few cold-path
 * callers, and they allocate, which is exactly why the hot loop does not use them.
 *
 * <p><b>Units</b> are the lab's one system: blocks, ticks, {@code dt = 1.0}, gravity
 * {@code 0.024525} block/tick^2, mass in arbitrary units (titan torso 1000). Inertia is therefore
 * mass*block^2.
 */
public final class RigidBody {

    private double px;
    private double py;
    private double pz;
    private double qx;
    private double qy;
    private double qz;
    private double qw;

    private double vx;
    private double vy;
    private double vz;
    private double wx;
    private double wy;
    private double wz;

    private double prevPx;
    private double prevPy;
    private double prevPz;
    private double prevQx;
    private double prevQy;
    private double prevQz;
    private double prevQw;

    private final double mass;
    private final double invMass;
    private final double invIx;
    private final double invIy;
    private final double invIz;
    private final Vec3 inertiaLocal;
    private final Vec inertiaLocalRecord;

    private RigidBody(double px, double py, double pz, double qx, double qy, double qz, double qw,
            double mass, double ix, double iy, double iz) {
        this.px = px;
        this.py = py;
        this.pz = pz;
        this.qx = qx;
        this.qy = qy;
        this.qz = qz;
        this.qw = qw;
        this.prevPx = px;
        this.prevPy = py;
        this.prevPz = pz;
        this.prevQx = qx;
        this.prevQy = qy;
        this.prevQz = qz;
        this.prevQw = qw;
        this.mass = mass;
        this.inertiaLocal = new Vec3(ix, iy, iz);
        this.inertiaLocalRecord = new Vec(ix, iy, iz);
        if (mass <= 0.0) {
            this.invMass = 0.0;
            this.invIx = 0.0;
            this.invIy = 0.0;
            this.invIz = 0.0;
        } else {
            this.invMass = 1.0 / mass;
            this.invIx = 1.0 / ix;
            this.invIy = 1.0 / iy;
            this.invIz = 1.0 / iz;
        }
    }

    /**
     * A solid box. The inertia is the exact box tensor, not a rod approximation: the segments are
     * squat enough that the rod form would be off by the width term, and the pendulum test compares
     * against the physical pendulum period computed from whatever this returns.
     */
    public static RigidBody box(Vec3 size, double mass, Vec3 position, Quat orientation) {
        double w = size.x();
        double h = size.y();
        double d = size.z();
        double k = mass / 12.0;
        return new RigidBody(position.x(), position.y(), position.z(),
                orientation.x(), orientation.y(), orientation.z(), orientation.w(), mass,
                k * (h * h + d * d), k * (w * w + d * d), k * (w * w + h * h));
    }

    /** A box whose inertia is given directly - for fixtures that need a known pivot inertia. */
    public static RigidBody boxWithInertia(Vec3 size, double mass, Vec3 inertia,
            Vec3 position, Quat orientation) {
        return new RigidBody(position.x(), position.y(), position.z(),
                orientation.x(), orientation.y(), orientation.z(), orientation.w(), mass,
                inertia.x(), inertia.y(), inertia.z());
    }

    /** Immovable: inverse mass and inverse inertia are both zero. */
    public static RigidBody staticBox(Vec3 position, Quat orientation) {
        return new RigidBody(position.x(), position.y(), position.z(),
                orientation.x(), orientation.y(), orientation.z(), orientation.w(), 0.0,
                1.0, 1.0, 1.0);
    }

    // ---------------------------------------------------------------- scalar state

    public double px() {
        return px;
    }

    public double py() {
        return py;
    }

    public double pz() {
        return pz;
    }

    public double qx() {
        return qx;
    }

    public double qy() {
        return qy;
    }

    public double qz() {
        return qz;
    }

    public double qw() {
        return qw;
    }

    public double vx() {
        return vx;
    }

    public double vy() {
        return vy;
    }

    public double vz() {
        return vz;
    }

    public double wx() {
        return wx;
    }

    public double wy() {
        return wy;
    }

    public double wz() {
        return wz;
    }

    // ---------------------------------------------------------------- integration

    /** Velocity phase: gravity is an acceleration, so it is added before the position is advanced. */
    public void applyGravity(double h, Vec3 gravity) {
        if (invMass == 0.0) {
            return;
        }
        vx += gravity.x() * h;
        vy += gravity.y() * h;
        vz += gravity.z() * h;
    }

    /** Stores the pre-step state that {@link #recoverVelocity(double)} differentiates against. */
    public void beginSubstep() {
        prevPx = px;
        prevPy = py;
        prevPz = pz;
        prevQx = qx;
        prevQy = qy;
        prevQz = qz;
        prevQw = qw;
    }

    public void integrate(double h) {
        if (invMass == 0.0) {
            return;
        }
        px += vx * h;
        py += vy * h;
        pz += vz * h;
        // q += 0.5 * h * (0, w) * q, then normalise. The half factor is the quaternion derivative:
        // dq/dt = 0.5 * omega_quat * q for a world-frame omega.
        double hw = 0.5 * h;
        double ox = wx * hw;
        double oy = wy * hw;
        double oz = wz * hw;
        // (0, ox, oy, oz) * q
        double nx = ox * qw + oy * qz - oz * qy;
        double ny = -ox * qz + oy * qw + oz * qx;
        double nz = ox * qy - oy * qx + oz * qw;
        double nw = -ox * qx - oy * qy - oz * qz;
        nx = qx + nx;
        ny = qy + ny;
        nz = qz + nz;
        nw = qw + nw;
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz + nw * nw);
        if (len > 1.0E-12 && Double.isFinite(len)) {
            qx = nx / len;
            qy = ny / len;
            qz = nz / len;
            qw = nw / len;
        } else {
            qx = 0.0;
            qy = 0.0;
            qz = 0.0;
            qw = 1.0;
        }
    }

    /**
     * XPBD's velocity update: differentiate the positions that the constraints already corrected.
     * This is what makes the constraint corrections visible as impulses instead of teleports.
     */
    public void recoverVelocity(double h) {
        if (invMass == 0.0) {
            return;
        }
        vx = (px - prevPx) / h;
        vy = (py - prevPy) / h;
        vz = (pz - prevPz) / h;
        // dq = q * conj(prevQ)
        double ax = qx;
        double ay = qy;
        double az = qz;
        double aw = qw;
        double bx = -prevQx;
        double by = -prevQy;
        double bz = -prevQz;
        double bw = prevQw;
        double dx = aw * bx + ax * bw + ay * bz - az * by;
        double dy = aw * by - ax * bz + ay * bw + az * bx;
        double dz = aw * bz + ax * by - ay * bx + az * bw;
        double dw = aw * bw - ax * bx - ay * by - az * bz;
        // q and -q are the same rotation; take the shorter arc or a body that crossed the branch
        // reports a full-turn-per-substep spin.
        if (dw < 0.0) {
            dx = -dx;
            dy = -dy;
            dz = -dz;
        }
        wx = dx * (2.0 / h);
        wy = dy * (2.0 / h);
        wz = dz * (2.0 / h);
    }

    // ---------------------------------------------------------------- solver-facing

    /**
     * {@code g^T * invIw * g} for a world-space gradient {@code g} - the rotational half of a
     * constraint row's generalized inverse mass. Allocation-free.
     */
    public double invInertiaQuadratic(double gx, double gy, double gz) {
        if (invMass == 0.0) {
            return 0.0;
        }
        // local = R^T g
        double lx = rotateInverseX(gx, gy, gz);
        double ly = rotateInverseY(gx, gy, gz);
        double lz = rotateInverseZ(gx, gy, gz);
        // back to world after scaling by the inverse inertia
        double sx = lx * invIx;
        double sy = ly * invIy;
        double sz = lz * invIz;
        double wxx = rotateX(sx, sy, sz);
        double wyy = rotateY(sx, sy, sz);
        double wzz = rotateZ(sx, sy, sz);
        return gx * wxx + gy * wyy + gz * wzz;
    }

    /** Applies {@code invIw * g * lambda} as a world-space rotation. Allocation-free. */
    public void applyAngularCorrection(double gx, double gy, double gz, double lambda) {
        if (invMass == 0.0) {
            return;
        }
        double lx = rotateInverseX(gx, gy, gz) * invIx * lambda;
        double ly = rotateInverseY(gx, gy, gz) * invIy * lambda;
        double lz = rotateInverseZ(gx, gy, gz) * invIz * lambda;
        rotateByDelta(rotateX(lx, ly, lz), rotateY(lx, ly, lz), rotateZ(lx, ly, lz));
    }

    /** {@code omega += invIw * g}. Used by motors. Allocation-free. */
    public void applyAngularImpulseD(double gx, double gy, double gz) {
        if (invMass == 0.0) {
            return;
        }
        double lx = rotateInverseX(gx, gy, gz) * invIx;
        double ly = rotateInverseY(gx, gy, gz) * invIy;
        double lz = rotateInverseZ(gx, gy, gz) * invIz;
        wx += rotateX(lx, ly, lz);
        wy += rotateY(lx, ly, lz);
        wz += rotateZ(lx, ly, lz);
    }

    /** Position correction. */
    public void translateBy(double dx, double dy, double dz) {
        if (invMass == 0.0) {
            return;
        }
        px += dx;
        py += dy;
        pz += dz;
    }

    /** Rotation correction from a WORLD-frame rotation vector. Allocation-free. */
    public void rotateByDelta(double dx, double dy, double dz) {
        if (invMass == 0.0) {
            return;
        }
        double angle = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (angle < 1.0E-14) {
            return;
        }
        double half = 0.5 * angle;
        double s = Math.sin(half) / angle;
        double ax = dx * s;
        double ay = dy * s;
        double az = dz * s;
        double aw = Math.cos(half);
        // delta * orientation
        double nx = aw * qx + ax * qw + ay * qz - az * qy;
        double ny = aw * qy - ax * qz + ay * qw + az * qx;
        double nz = aw * qz + ax * qy - ay * qx + az * qw;
        double nw = aw * qw - ax * qx - ay * qy - az * qz;
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz + nw * nw);
        if (len < 1.0E-12 || !Double.isFinite(len)) {
            qx = 0.0;
            qy = 0.0;
            qz = 0.0;
            qw = 1.0;
            return;
        }
        qx = nx / len;
        qy = ny / len;
        qz = nz / len;
        qw = nw / len;
    }

    /** Writes {@code R * local} into {@code out}. Allocation-free. */
    public void rotateTo(double lx, double ly, double lz, Vec out) {
        out.x = rotateX(lx, ly, lz);
        out.y = rotateY(lx, ly, lz);
        out.z = rotateZ(lx, ly, lz);
    }

    // rotation components, matching Quat.rotate exactly
    private double rotateX(double lx, double ly, double lz) {
        return rotX(qx, qy, qz, qw, lx, ly, lz);
    }

    private double rotateY(double lx, double ly, double lz) {
        return rotY(qx, qy, qz, qw, lx, ly, lz);
    }

    private double rotateZ(double lx, double ly, double lz) {
        return rotZ(qx, qy, qz, qw, lx, ly, lz);
    }

    private double rotateInverseX(double vxIn, double vyIn, double vzIn) {
        return rotX(-qx, -qy, -qz, qw, vxIn, vyIn, vzIn);
    }

    private double rotateInverseY(double vxIn, double vyIn, double vzIn) {
        return rotY(-qx, -qy, -qz, qw, vxIn, vyIn, vzIn);
    }

    private double rotateInverseZ(double vxIn, double vyIn, double vzIn) {
        return rotZ(-qx, -qy, -qz, qw, vxIn, vyIn, vzIn);
    }

    private static double rotX(double nx, double ny, double nz, double nw, double lx, double ly,
            double lz) {
        double tx = ny * lz - nz * ly + nw * lx;
        double ty = nz * lx - nx * lz + nw * ly;
        double tz = nx * ly - ny * lx + nw * lz;
        return lx + 2.0 * (ny * tz - nz * ty);
    }

    private static double rotY(double nx, double ny, double nz, double nw, double lx, double ly,
            double lz) {
        double tx = ny * lz - nz * ly + nw * lx;
        double ty = nz * lx - nx * lz + nw * ly;
        double tz = nx * ly - ny * lx + nw * lz;
        return ly + 2.0 * (nz * tx - nx * tz);
    }

    private static double rotZ(double nx, double ny, double nz, double nw, double lx, double ly,
            double lz) {
        double tx = ny * lz - nz * ly + nw * lx;
        double ty = nz * lx - nx * lz + nw * ly;
        double tz = nx * ly - ny * lx + nw * lz;
        return lz + 2.0 * (nx * ty - ny * tx);
    }

    // ---------------------------------------------------------------- cold-path accessors

    public Vec3 position() {
        return new Vec3(px, py, pz);
    }

    public Quat orientation() {
        return new Quat(qx, qy, qz, qw);
    }

    public Vec3 velocity() {
        return new Vec3(vx, vy, vz);
    }

    public Vec3 angularVelocity() {
        return new Vec3(wx, wy, wz);
    }

    public double mass() {
        return mass;
    }

    public double invMass() {
        return invMass;
    }

    public Vec3 inertiaLocal() {
        return inertiaLocal;
    }

    public boolean isStatic() {
        return invMass == 0.0;
    }

    /** World-space point of a body-local point. Allocates - not for the hot loop. */
    public Vec3 worldPoint(Vec3 local) {
        Vec out = new Vec();
        rotateTo(local.x(), local.y(), local.z(), out);
        return new Vec3(px + out.x, py + out.y, pz + out.z);
    }

    /** Kinetic energy, used by the rest test. Includes the rotational term. */
    public double kineticEnergy() {
        if (invMass == 0.0) {
            return 0.0;
        }
        double lx = rotateInverseX(wx, wy, wz);
        double ly = rotateInverseY(wx, wy, wz);
        double lz = rotateInverseZ(wx, wy, wz);
        double rot = 0.5 * (inertiaLocalRecord.x * lx * lx + inertiaLocalRecord.y * ly * ly
                + inertiaLocalRecord.z * lz * lz);
        return 0.5 * mass * (vx * vx + vy * vy + vz * vz) + rot;
    }

    // ---------------------------------------------------------------- compatibility

    /** World-space inverse inertia applied to a vector. Allocates; kept for cold callers. */
    public Vec3 applyInvInertia(Vec3 worldVector) {
        if (invMass == 0.0) {
            return Vec3.ZERO;
        }
        Vec out = new Vec();
        applyInvInertiaTo(worldVector.x(), worldVector.y(), worldVector.z(), out);
        return new Vec3(out.x, out.y, out.z);
    }

    /** {@code invIw * v} written into {@code out}. Allocation-free. */
    public void applyInvInertiaTo(double vxin, double vyin, double vzin, Vec out) {
        if (invMass == 0.0) {
            out.set(0.0, 0.0, 0.0);
            return;
        }
        double lx = rotateInverseX(vxin, vyin, vzin) * invIx;
        double ly = rotateInverseY(vxin, vyin, vzin) * invIy;
        double lz = rotateInverseZ(vxin, vyin, vzin) * invIz;
        out.set(rotateX(lx, ly, lz), rotateY(lx, ly, lz), rotateZ(lx, ly, lz));
    }

    public void translate(Vec3 delta) {
        translateBy(delta.x(), delta.y(), delta.z());
    }

    public void rotateBy(Vec3 deltaTheta) {
        rotateByDelta(deltaTheta.x(), deltaTheta.y(), deltaTheta.z());
    }

    public void applyAngularImpulse(Vec3 impulse) {
        applyAngularImpulseD(impulse.x(), impulse.y(), impulse.z());
    }

    public void applyLinearImpulse(Vec3 impulse) {
        if (invMass == 0.0) {
            return;
        }
        vx += impulse.x() * invMass;
        vy += impulse.y() * invMass;
        vz += impulse.z() * invMass;
    }

    // ---------------------------------------------------------------- test hooks

    public void setPosition(Vec3 p) {
        px = p.x();
        py = p.y();
        pz = p.z();
        prevPx = px;
        prevPy = py;
        prevPz = pz;
    }

    public void setOrientation(Quat q) {
        qx = q.x();
        qy = q.y();
        qz = q.z();
        qw = q.w();
        prevQx = qx;
        prevQy = qy;
        prevQz = qz;
        prevQw = qw;
    }

    public void setVelocity(Vec3 v) {
        vx = v.x();
        vy = v.y();
        vz = v.z();
    }

    public void setAngularVelocity(Vec3 w) {
        wx = w.x();
        wy = w.y();
        wz = w.z();
    }

    /** Used by fixtures that want a body to start already settled. */
    public void freeze() {
        vx = 0.0;
        vy = 0.0;
        vz = 0.0;
        wx = 0.0;
        wy = 0.0;
        wz = 0.0;
        prevPx = px;
        prevPy = py;
        prevPz = pz;
        prevQx = qx;
        prevQy = qy;
        prevQz = qz;
        prevQw = qw;
    }
}
