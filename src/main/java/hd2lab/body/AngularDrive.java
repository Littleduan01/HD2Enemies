package hd2lab.body;

/** Small compliant XPBD angular row with a torque cap and per-substep lambda. */
final class AngularDrive {
    private double stiffness;
    private double maxTorque;
    private double lambda;
    private double lastTorque;

    void configure(double stiffness, double maxTorque) {
        this.stiffness = Math.max(0.0, stiffness);
        this.maxTorque = Math.max(0.0, maxTorque);
    }

    void reset() {
        lambda = 0.0;
        lastTorque = 0.0;
    }

    double stiffness() {
        return stiffness;
    }

    double maxTorque() {
        return maxTorque;
    }

    double lastTorque() {
        return lastTorque;
    }

    /** Solve C=error with generalized angular gradients and XPBD compliance. */
    void solve(RigidBody a, RigidBody b, double gax, double gay, double gaz,
            double gbx, double gby, double gbz, double error, double h) {
        if (stiffness <= 0.0 || h <= 0.0) {
            lastTorque = 0.0;
            return;
        }
        double compliance = 1.0 / (stiffness * h * h);
        double k = a.invInertiaQuadratic(gax, gay, gaz)
                + b.invInertiaQuadratic(gbx, gby, gbz);
        double denom = k + compliance;
        if (denom < 1.0E-12) {
            lastTorque = 0.0;
            return;
        }
        double next = lambda + (-error - compliance * lambda) / denom;
        // XPBD lambda has impulse*seconds units; lambda/h^2 is the applied torque.
        double cap = maxTorque * h * h;
        if (maxTorque > 0.0) {
            next = Math.max(-cap, Math.min(cap, next));
        }
        double delta = next - lambda;
        lambda = next;
        lastTorque = lambda / (h * h);
        a.applyAngularCorrection(gax, gay, gaz, delta);
        b.applyAngularCorrection(gbx, gby, gbz, delta);
    }
}
