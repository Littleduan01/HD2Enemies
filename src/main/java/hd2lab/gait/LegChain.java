package hd2lab.gait;

import hd2lab.io.Tsv;
import hd2lab.math.Vec3;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The four bile-titan legs as a kinematic chain, read from {@code data/leg_chain.tsv}.
 *
 * <p><b>Where the numbers come from.</b> Not from the production hitboxes and not hand-typed: the
 * file is written by {@code tools/extract_leg_chain.py}, which reads the bone pivots of the
 * <b>runtime</b> geometry ({@code assets/hd2enemies/geo/bile_titan.geo.json} - the file
 * {@code BileTitanModel.getModelResource()} returns) and divides by 16 model units per block.
 * V1 established that the hitboxes are a coarse fit of that mesh (false positives 39.8-44.2 %);
 * building a gait on hitbox centres would inherit that error into every IK solution. The
 * hitboxes are still used - as an independent check that each pivot lands inside its own leg's
 * volumes.
 *
 * <p><b>Chain shape</b> (measured, see {@code data/leg_chain_report.txt}):
 * <pre>
 *   hip  = {l,r}_{front,back}_leg1   the femur's attachment to the body
 *   mid  = ..._leg2                  parsed for the record; V2.0 never reads it
 *   knee = ..._leg3                  the apex the tibia+tarsus hang from
 *   tip  = ..._leg4                  leaf bone (no poly_mesh): the ankle pivot
 * </pre>
 * So a leg is a <b>two-link arm</b>: hip→knee ({@code l1}) and knee→tip ({@code l2}).
 *
 * <p><b>Which "extension" number matters.</b> {@link Leg#restExtension()} measures the
 * <i>contact</i> point against the hip: <b>0.9058 front / 0.8626 rear</b> since 2026-10-06, when the
 * contact stopped being "straight down from the ankle" and became the <b>sole</b> (the mesh's lowest
 * vertex, 0.12-0.27 blocks away from that line). The pre-change figures were 0.882 / 0.853. The IK
 * clamps on the <b>ankle</b>, whose bind extension is unchanged at 0.778-0.799, because the ankle
 * sits a {@code footDrop} above the contact. Quoting the contact figure as "the legs are already
 * 90 % extended" still overstates the ankle margin by ~11 points; the honest statement is
 * "~78-80 % extended at bind, so a fifth of the leg is the whole stride budget". V2.0's sweep puts
 * the practical limit at a 3.40-block stride, after which the correction's guard binds before the
 * geometry does (unchanged by the contact definition - the clamp is on the ankle).
 *
 * <p><b>{@code footDrop}</b> is the distance from the ankle pivot straight down to the lowest
 * rendered vertex of that leg, measured per leg (0.7437-0.7744). It is why the contact point is
 * {@code tip + (0, -footDrop, 0)} and why the gait cannot use a single shared constant: the
 * front and back feet differ by 3 cm.
 *
 * <p>A missing or malformed file is a hard failure - the gait has no defaults to fall back on,
 * and a silently defaulted joint would show up as a leg that "looks a bit off" and nothing else.
 */
public final class LegChain {

    /**
     * One leg. All vectors are in <b>creature space</b> (the space of the production
     * {@code hitVolumes}); {@code contact} is the bind-pose ground contact point.
     */
    public record Leg(String key, Vec3 hip, Vec3 mid, Vec3 knee, Vec3 tip, Vec3 contact,
                      double footDrop, double l1, double l2, double meshMinY, int tris) {

        /**
         * The geo bone prefix for this leg: key {@code fl} -> {@code l_front}.
         *
         * <p>Transcribed from {@code tools/extract_leg_chain.py}'s
         * {@code GEO_PREFIX} table, which is where the geo was read; the key is
         * {@code <front|back><left|right>} while a bone is {@code <left|right>_<front|back>}.
         * Getting this backwards is not a crash - it poses the wrong leg, which looks like a bug in
         * the gait.
         */
        public String bonePrefix() {
            return bonePrefixFor(key);
        }

        /** Hip bone: the femur's attachment to the body. Gets the IK's hip rotation. */
        public String hipBone() {
            return bonePrefix() + "_leg1";
        }

        /** The femur's mid joint, rigidly attached to the hip. The adapter must FREEZE it. */
        public String midBone() {
            return bonePrefix() + "_leg2";
        }

        /** Knee bone: the tibia and tarsus hang from it. Gets the IK's tibia rotation. */
        public String tibiaBone() {
            return bonePrefix() + "_leg3";
        }

        /** Ankle leaf bone, rigid with the tibia. The adapter must FREEZE it. */
        public String tipBone() {
            return bonePrefix() + "_leg4";
        }

        /** Fully extended length: the hard limit the IK clamps against. */
        public double maxReach() {
            return l1 + l2;
        }

        // ------------------------------------------------------------------------------------------
        // Extendable femur (prototype 2026-10-20).
        //
        // The rig is hip -> mid -> knee -> tip, and V2.0 froze `mid`, so the first link's usable
        // length is the straight-line |knee - hip| = 1.88 while its two segments are 1.32 + 2.36.
        // Straightening `mid` can therefore add 1.80 blocks of reach - the user's observation that
        // "the legs have three joints and can extend, they are just folded in the normal pose".
        // These accessors expose that budget WITHOUT changing maxReach(), so every existing metric
        // and every one of the 300 checks keeps its old meaning until the mode is switched on.
        // ------------------------------------------------------------------------------------------

        /** Hip -> mid segment (frozen in V2.0). */
        public double femurA() {
            return mid.sub(hip).length();
        }

        /** Mid -> knee segment. */
        public double femurB() {
            return knee.sub(mid).length();
        }

        /** Longest the hip->knee link can be when `mid` straightens: {@code l1Max > l1}. */
        public double l1Max() {
            return femurA() + femurB();
        }

        /** Full reach if the femur is allowed to straighten. */
        public double maxReachExtended() {
            return l1Max() + l2;
        }

        /**
         * Interior angle at {@code mid} (between mid->hip and mid->knee) for a given |knee - hip|.
         *
         * <p>This is the angle the client's {@code leg2} bone would have to take. At bind the link
         * is {@code l1} (folded); as the link lengthens toward {@code l1Max} the angle opens toward
         * {@code pi}.
         */
        public double midAngleFor(double femurLength) {
            double a = femurA();
            double b = femurB();
            double c = Math.max(Math.abs(a - b) + 1.0E-6, Math.min(a + b - 1.0E-6, femurLength));
            return Math.acos((a * a + b * b - c * c) / (2.0 * a * b));
        }

        /** The bind interior angle at {@code mid}: the folded pose the animation ships. */
        public double midAngleBind() {
            return midAngleFor(l1);
        }

        /** Hip-to-contact distance in the bind pose. */
        public double restReach() {
            return contact.sub(hip).length();
        }

        /**
         * Contact-point extension at bind: {@code |contact - hip| / (l1 + l2)}. 0.88 for the front
         * legs. See {@link #restAnkleExtension()} for the figure the IK actually clamps on.
         */
        public double restExtension() {
            return restReach() / maxReach();
        }

        /** Ankle extension at bind - the IK's own measure, 0.778-0.799. */
        public double restAnkleExtension() {
            return tip().sub(hip()).length() / maxReach();
        }

        /**
         * Bind-pose knee offset from the hip: the IK's pole reference.
         *
         * <p>Using the bind knee (rather than "knees bend outward" or some axis convention) is
         * what keeps a posed leg looking like the authored leg: the knee stays in the plane the
         * modeller put it in, for every target, without a special case per leg.
         */
        public Vec3 poleReference() {
            return knee.sub(hip);
        }

        /** Bind-pose material foot point: the point that must stay put while the foot is planted. */
        public Vec3 materialFoot() {
            return contact;
        }
    }

    /**
     * The geo bone prefix for a leg key, WITHOUT needing the TSV: {@code fl} -> {@code l_front}.
     *
     * <p>Static on purpose. A client that has to pose bones must not need the server's config file
     * to know what a bone is called, and two implementations of this rule (one per side) is how a
     * leg ends up posed by a different name than the one the server measured. Transcribed from
     * {@code tools/extract_leg_chain.py}'s {@code GEO_PREFIX} table.
     */
    public static String bonePrefixFor(String legKey) {
        if (legKey == null || legKey.length() != 2) {
            throw new IllegalArgumentException("leg key must be 2 chars (fl/fr/bl/br), got: " + legKey);
        }
        char end = legKey.charAt(0);
        char side = legKey.charAt(1);
        if ((end != 'f' && end != 'b') || (side != 'l' && side != 'r')) {
            throw new IllegalArgumentException("leg key must be 2 chars (fl/fr/bl/br), got: " + legKey);
        }
        return (side == 'l' ? "l" : "r") + "_" + (end == 'f' ? "front" : "back");
    }

    private final List<Leg> legs;
    private final double meanFootDrop;

    private LegChain(List<Leg> legs) {
        this.legs = List.copyOf(legs);
        double sum = 0.0;
        for (Leg l : legs) {
            sum += l.footDrop();
        }
        this.meanFootDrop = sum / legs.size();
    }

    public List<Leg> legs() {
        return legs;
    }

    public int size() {
        return legs.size();
    }

    public Leg leg(String key) {
        for (Leg l : legs) {
            if (l.key().equals(key)) {
                return l;
            }
        }
        throw new IllegalArgumentException("no such leg: " + key);
    }

    /**
     * Mean {@code footDrop} - the body height above the support surface that keeps every leg near
     * its rest extension. Per-leg {@code footDrop} is still used for the IK target, so this is a
     * body-level constant only.
     */
    public double meanFootDrop() {
        return meanFootDrop;
    }

    public double maxFootDrop() {
        double m = 0.0;
        for (Leg l : legs) {
            m = Math.max(m, l.footDrop());
        }
        return m;
    }

    /**
     * Reads {@code leg_chain.tsv} (21 TAB columns; {@code #} lines are comments).
     *
     * <p>Every derived value is re-derived here and compared against the file: {@code l1} must
     * equal {@code |knee - hip|}, {@code l2} must equal {@code |tip - knee|}, and {@code contact}
     * must sit exactly {@code footDrop} below the tip. A file that disagrees with itself is a bug in
     * the extraction tool or a stale copy - either way the gait must not run on it.
     *
     * <p><b>{@code contact} is the SOLE</b> - the centroid of the mesh's lowest vertices, which is
     * 0.12-0.27 blocks horizontally away from the ankle's down-line. It must not be forced back
     * under the ankle: see the class comment and.
     */
    public static LegChain load(Path file) throws IOException {
        return parse(Tsv.readRows(file, false), file);
    }

    /**
     * The same chain, from a stream - for the copy the client carries inside its own jar.
     *
     * <p>{@code label} appears in every error message and is never opened (a jar entry has no
     * {@code Path}); the caller passes something like {@code Path.of("<jar:...>")}. The point of
     * reusing this loader rather than parsing the packaged copy somewhere else is that the
     * self-consistency checks below then run on the client too: a packaged chain that disagrees with
     * the geometry it claims to describe is refused instead of quietly moving every foot.
     */
    public static LegChain load(java.io.InputStream in, Path label) throws IOException {
        return parse(Tsv.readRows(in, label), label);
    }

    private static LegChain parse(List<String[]> rows, Path file) {
        List<Leg> legs = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            String[] row = rows.get(i);
            Tsv.requireColumns(row, 21, file, i + 1);
            String key = row[0].strip();
            Vec3 hip = vec(row, 1, file, i);
            Vec3 mid = vec(row, 4, file, i);
            Vec3 knee = vec(row, 7, file, i);
            Vec3 tip = vec(row, 10, file, i);
            Vec3 contact = vec(row, 13, file, i);
            double footDrop = Tsv.parseDouble(row, 16, file, i);
            double l1 = Tsv.parseDouble(row, 17, file, i);
            double l2 = Tsv.parseDouble(row, 18, file, i);
            double meshMinY = Tsv.parseDouble(row, 19, file, i);
            int tris = Tsv.parseInt(row, 20, file);

            check(file, i, "l1", l1, knee.sub(hip).length());
            check(file, i, "l2", l2, tip.sub(knee).length());
            check(file, i, "contact.y", contact.y(), tip.y() - footDrop);
            // The contact is the SOLE (the mesh's lowest vertices), which sits 0.12-0.27 blocks
            // horizontally from the ankle's down-line. That offset is expected and required - it is
            // what makes the planted point the point that actually touches the ground. What is not
            // acceptable is a sole that is nowhere near the ankle: past 0.35 the bone-to-vertex
            // mapping is suspect and every number in the file is built on it. The old loader
            // demanded contact.x == tip.x and would now reject the corrected file, which is a good
            // reminder of how a "consistency check" can freeze a wrong definition.
            double soleOffset = Math.hypot(contact.x() - tip.x(), contact.z() - tip.z());
            if (soleOffset > 0.35) {
                throw new IllegalArgumentException(file + " row " + (i + 1) + ": " + key
                        + " sole is " + soleOffset + " blocks from the ankle down-line (> 0.35)");
            }
            check(file, i, "meshMinY", meshMinY, contact.y());
            if (l1 <= 0.0 || l2 <= 0.0) {
                throw new IllegalArgumentException(file + " row " + (i + 1) + ": " + key
                        + " has a non-positive link length (l1=" + l1 + ", l2=" + l2 + ")");
            }
            legs.add(new Leg(key, hip, mid, knee, tip, contact, footDrop, l1, l2, meshMinY, tris));
        }
        if (legs.isEmpty()) {
            throw new IllegalArgumentException("leg chain is empty: " + file);
        }
        return new LegChain(legs);
    }

    private static void check(Path file, int row, String what, double actual, double expected) {
        if (Math.abs(actual - expected) > 1.0E-5) {
            throw new IllegalArgumentException(file + " row " + (row + 1) + ": " + what
                    + " in the file (" + actual + ") disagrees with the geometry ("
                    + expected + "); refusing to build a gait on an inconsistent chain");
        }
    }

    private static Vec3 vec(String[] row, int at, Path file, int line) {
        return new Vec3(Tsv.parseDouble(row, at, file, line),
                Tsv.parseDouble(row, at + 1, file, line),
                Tsv.parseDouble(row, at + 2, file, line));
    }
}
