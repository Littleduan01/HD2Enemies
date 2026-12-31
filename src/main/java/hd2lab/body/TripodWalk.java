package hd2lab.body;

/** A bounded, flat-ground crawl trial driven entirely by the articulated joint targets. */
final class TripodWalk {
    static final int TICKS = 300;
    private static final int PHASE_TICKS = 115;
    private static final int SWING_START = 72;
    private static final int SWING_TICKS = 11;
    private static final int ROCK_TICKS = 62;
    private static final int AIR_START = 10;
    private static final int AIR_TICKS = 32;
    private static final double INSET = 0.32;
    private static final double SWING_CLEARANCE = 0.18;
    private static final double MIN_OBSERVED_CLEARANCE = 0.04;
    private static final double MIN_OBSERVED_STRIDE = 0.08;
    private static final int LANDING_CONFIRM_TICKS = 4;

    private final TripodRig rig;
    private final double startingZ;
    private double forward;
    private final int failedLeg;
    private final int referenceLeg;
    private final double[] footX = new double[4];
    private final double[] footZ = new double[4];
    private final double[] advance;
    private final FiveBlockCourse course;
    private boolean confirmed;
    private boolean missedLanding;
    private double stanceX;
    private double stanceZ;
    private double roll;
    private int tick;
    private int completed;
    private boolean lifted;
    private int landingTicks;
    private double swingStartZ;
    private double airLateral;
    private double airPitch;
    private double airExcursion;

    TripodWalk(TripodRig rig, int failedLeg, int referenceLeg, FiveBlockCourse course) {
        this.course = course;
        advance = new double[course == null ? 2 : FiveBlockCourse.PHASES];
        this.rig = rig;
        this.startingZ = rig.torso.pz();
        this.failedLeg = failedLeg;
        this.referenceLeg = referenceLeg;
        for (int i = 0; i < rig.legs.size(); i++) {
            TripodRig.Leg leg = rig.legs.get(i);
            footX[i] = leg.hipLocal.x();
            footZ[i] = leg.hipLocal.z();
        }
        stanceX = mean(footX, -1);
        stanceZ = mean(footZ, -1);
    }

    void step() {
        int phase = course == null ? tick / PHASE_TICKS : course.phase(tick);
        int local = course == null ? tick % PHASE_TICKS : tick % FiveBlockCourse.CYCLE_TICKS % FiveBlockCourse.PHASE_TICKS;
        boolean stepping = course == null ? phase < 2 : course.stepping(tick);
        int swing = stepping ? stepLeg(phase) : -1;
        int swingStart = course == null ? SWING_START : FiveBlockCourse.SWING_START;
        double stride = course == null ? stride(phase) : course.stride(phase, local, stepping, forward);
        if (stepping && local == 0) {
            swingStartZ = rig.legs.get(swing).soleZ();
            lifted = false;
            confirmed = false;
            landingTicks = 0;
        }

        // The body goes toward the supporting feet. On a tripod, the inset keeps it in the
        // three-foot triangle before lift and over the two sole patches during swing.
        double goalX = mean(footX, swing);
        double goalZ = mean(footZ, swing);
        if (stepping) {
            double reload = course == null ? 0.0 : course.reload(local, SWING_TICKS);
            double inset = course == null ? INSET : course.inset(local, reload);
            goalX += inset * (footX[swing] - goalX);
            goalZ += inset * (footZ[swing] - goalZ - reload * stride);
        } else if (course != null && !missedLanding && tick >= FiveBlockCourse.FINISH_TICK) {
            goalZ -= course.settleOverFeet(startingZ - rig.torso.pz());
        }
        stanceX = TripodStance.approach(stanceX, goalX, 0.023);
        stanceZ = TripodStance.approach(stanceZ, goalZ, 0.030);
        roll = TripodStance.approach(roll, (stepping ? rollTarget(phase, local, course == null ? ROCK_TICKS : swingStart - 3) : 0.0), 0.01);
        double lateralCorrection = course == null ? 0.0 : Math.clamp(0.20 * (rig.torso.px() - stanceX), -0.35, 0.35);
        double correctedX = stanceX - lateralCorrection - TripodStance.VELOCITY_LEAD * rig.torso.vx();
        double correctedZ = stanceZ - TripodStance.VELOCITY_LEAD * rig.torso.vz();

        double u = Math.max(0.0, Math.min(1.0, (local - (double) swingStart) / SWING_TICKS));
        double clearance = course == null ? SWING_CLEARANCE : (phase % 4 == 2 ? 1.25 : 1.0) * 0.17;
        double lift = clearance * Math.sin(Math.PI * u);
        double travel = stride * u * u * (3.0 - 2.0 * u);
        double yaw = course == null ? 0.0 : course.yawCorrection(rig.torso);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        for (int i = 0; i < rig.legs.size(); i++) {
            if (i == failedLeg) {
                continue;
            }
            double x = footX[i] - correctedX;
            double z = footZ[i] - correctedZ - (i == swing ? travel : 0.0);
            rig.legs.get(i).target(cos * x + sin * z, -TripodRig.STAND_Y + (i == swing ? lift : 0.0),
                    -sin * x + cos * z, roll);
        }

        updateAirSwing();
        rig.solver.step(1.0);
        if (tick < duration()) {
            forward = startingZ - rig.torso.pz();
        }
        if (stepping) {
            checkLanding(phase, local, swing, stride, swingStart);
        }
        if (failedLeg >= 0 && tick >= AIR_START && tick < AIR_START + AIR_TICKS) {
            airExcursion = Math.max(airExcursion, rig.legs.get(failedLeg).hip.secondAngle() - airPitch);
        }
        // Once the trial is over, keep the last two foot placements and support the body there.
        tick = Math.min(duration(), tick + 1);
    }

    private void checkLanding(int phase, int local, int swing, double stride, int swingStart) {
        TripodRig.Leg leg = rig.legs.get(swing);
        if (local >= swingStart && leg.soleY() > MIN_OBSERVED_CLEARANCE && !leg.loaded()) {
            lifted = true;
        }
        if (local >= swingStart + SWING_TICKS) {
            landingTicks = lifted && leg.loaded() ? landingTicks + 1 : 0;
        }
        if (course != null && landingTicks >= LANDING_CONFIRM_TICKS) {
            confirmed = true;
        }
        int phaseTicks = course == null ? PHASE_TICKS : FiveBlockCourse.PHASE_TICKS;
        if (local == phaseTicks - 1) {
            double observed = swingStartZ - leg.soleZ();
            if ((confirmed || landingTicks >= LANDING_CONFIRM_TICKS) && observed >= MIN_OBSERVED_STRIDE) {
                advance[phase] = observed;
                completed++;
                footZ[swing] -= stride;
            } else {
                // A missed landing terminates the scripted crawl and returns to planted targets.
                missedLanding = true;
                tick = duration();
            }
        }
    }

    private int stepLeg(int phase) {
        // The first step is made on the intact flank, then the remaining foot on the injured flank.
        return course == null ? referenceLeg ^ (phase == 0 ? 3 : 1) : course.leg(phase, referenceLeg);
    }

    private double stride(int phase) {
        if (failedLeg < 0) {
            return 1.36;
        }
        return phase == 0 ? 0.78 : 0.44;
    }

    private double rollTarget(int phase, int local, int rockTicks) {
        if (failedLeg < 0 || local >= rockTicks) {
            return 0.0;
        }
        double direction = (phase % 2 == 0 ? 1.0 : -1.0) * -Math.signum(footX[failedLeg]);
        return direction * Math.toRadians(2.0) * Math.sin(Math.PI * local / rockTicks);
    }

    private double mean(double[] feet, int swing) {
        double sum = 0.0;
        int count = 0;
        for (int i = 0; i < feet.length; i++) {
            if (i != failedLeg && i != swing) {
                sum += feet[i];
                count++;
            }
        }
        return sum / count;
    }

    private void updateAirSwing() {
        if (failedLeg < 0) {
            return;
        }
        UniversalJoint hip = rig.legs.get(failedLeg).hip;
        if (tick == AIR_START) {
            airLateral = hip.firstAngle();
            airPitch = hip.secondAngle();
            // The stump can still try to swing. Only its hip is driven, briefly and at low torque.
            // Its contacts and distal drives stay disabled for the whole trial.
            hip.drive(airLateral, airPitch, 180.0, 35.0);
        }
        if (tick >= AIR_START && tick < AIR_START + AIR_TICKS) {
            double progress = (tick - AIR_START) / (double) AIR_TICKS;
            hip.setTargets(airLateral, airPitch + 0.20 * Math.sin(Math.PI * progress));
        } else if (tick == AIR_START + AIR_TICKS) {
            stopAirSwing();
        }
    }

    void stopAirSwing() {
        if (failedLeg >= 0) {
            rig.legs.get(failedLeg).hip.disableMotor();
        }
    }

    int completed() {
        return completed;
    }

    int duration() {
        return course == null ? TICKS : FiveBlockCourse.DURATION;
    }

    int elapsedTicks() {
        return tick;
    }

    double forward() {
        return forward;
    }

    double advance(int step) {
        return advance[step];
    }

    double airExcursion() {
        return airExcursion;
    }
}
