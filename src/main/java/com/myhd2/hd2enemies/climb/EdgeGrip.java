package com.myhd2.hd2enemies.climb;

/**
 * Contact poses derived from the C2/C3 bind pivots, in GeckoLib bone radians.
 * The solver holds segment lengths, aims the top pair at (.42,+.025), and the
 * lower pair at (-.035,-.69) relative to the lip. 2 and 3 mirror each other.
 * Samples are blended per draw and per compensated shot, never stored in the shared rig.
 */
public final class EdgeGrip {
    private EdgeGrip() {}
    public record Channels(float rx,float ry,float rz,float px,float py,float pz) {}
    private static final float[][] POSES={
        // warrior up ledge — left front/rear, right front/rear, joints 1 to 3
        {0.16506564f, 0.09241539f, -0.06322794f},
        {-0.19563105f, -0.36119368f, -0.35450113f},
        {-0.32476089f, -0.07020023f, 0.37558674f},
        {-0.15985271f, -0.11407884f, -0.05377759f},
        {0.44363723f, 0.54754149f, -0.61184245f},
        {-0.00923274f, 0.06499631f, 0.59392155f},
        {0.16506564f, -0.09241539f, 0.06322794f},
        {-0.19569591f, 0.36125388f, 0.35467451f},
        {-0.32505333f, 0.06994290f, -0.37573370f},
        {-0.15985271f, 0.11407884f, 0.05377759f},
        {0.44395010f, -0.54751553f, 0.61189123f},
        {-0.00918718f, -0.06501402f, -0.59411079f},
        // warrior along edge — left front/rear, right front/rear, joints 1 to 3
        {0.16506564f, 0.09241539f, -0.06322794f},
        {-0.64031499f, -0.19046086f, -0.51043624f},
        {0.28906495f, 0.06627011f, -0.10473538f},
        {-0.15985271f, -0.11407884f, -0.05377759f},
        {0.77791740f, 0.24143799f, -0.43539499f},
        {-0.42821178f, 0.01020460f, 0.14986929f},
        {0.16506564f, -0.09241539f, 0.06322794f},
        {-0.66249154f, -0.05568116f, 0.30406043f},
        {0.21730499f, -0.14314090f, 0.69708024f},
        {-0.15985271f, 0.11407884f, 0.05377759f},
        {0.62110128f, 0.01561482f, 0.16544396f},
        {-0.19711257f, 0.16776721f, 0.45699844f},
        // hive_guard up ledge — left front/rear, right front/rear, joints 1 to 3
        {0.16506564f, 0.09241539f, -0.06322794f},
        {0.21263073f, -0.65163008f, -0.70162582f},
        {-0.66691058f, 0.15723743f, 0.77316313f},
        {-0.15985271f, -0.11407884f, -0.05377759f},
        {0.62077892f, 0.37152400f, -0.47788033f},
        {-0.35071513f, 0.12433256f, 0.48253374f},
        {0.16506564f, -0.09241539f, 0.06322794f},
        {0.21263073f, 0.65163008f, 0.70162582f},
        {-0.66691058f, -0.15723743f, -0.77316313f},
        {-0.15985271f, 0.11407884f, 0.05377759f},
        {0.62077892f, -0.37152400f, 0.47788033f},
        {-0.35071513f, -0.12433256f, -0.48253374f},
        // hive_guard along edge — left front/rear, right front/rear, joints 1 to 3
        {0.16506564f, 0.09241539f, -0.06322794f},
        {-0.64027284f, -0.12932940f, -0.44970159f},
        {0.25788517f, 0.07748130f, -0.24871487f},
        {-0.15985271f, -0.11407884f, -0.05377759f},
        {0.76733664f, 0.16439369f, -0.37540818f},
        {-0.37121631f, -0.03774693f, 0.00152325f},
        {0.16506564f, -0.09241539f, 0.06322794f},
        {-0.67592132f, -0.08654296f, 0.29092258f},
        {0.22889801f, -0.13407904f, 0.73571571f},
        {-0.15985271f, 0.11407884f, 0.05377759f},
        {0.64755821f, 0.04502791f, 0.16246309f},
        {-0.20436274f, 0.18478607f, 0.49523476f},
    };

    public static Channels adjust(String species,String bone,SurfacePose surface,
                                  float x,float y,float z,float px,float py,float pz) {
        if(surface.grip()==0 || !surface.active())return null;
        boolean guard=species.equals("hive_guard");
        if(!guard && !species.equals("warrior"))return null;
        // Full lock in the last few degrees removes locomotion wobble at the perch.
        double t=Math.clamp(Math.acos(Math.clamp(surface.normalY(),0.0,1.0))/Math.toRadians(39.7),0.0,1.0);
        float k=(float)(t*t*(3-2*t));
        if(k<=0)return null;
        boolean side=surface.grip()!=1;
        boolean mirror=surface.grip()==3;
        float sx=0,sy=0,sz=0;
        int index=switch(bone) {
            case "l_front_leg_1","r_front_leg_1" -> 0;
            case "l_front_leg_2","r_front_leg_2" -> 1;
            case "l_front_leg_3","r_front_leg_3" -> 2;
            case "l_rear_leg_1","r_rear_leg_1" -> 3;
            case "l_rear_leg_2","r_rear_leg_2" -> 4;
            case "l_rear_leg_3","r_rear_leg_3" -> 5;
            default -> -1;
        };
        if(index>=0) {
            int row=(guard?2:0)+(side?1:0);
            int leg=index+((bone.charAt(0)=='r')!=mirror?6:0);
            float[] q=POSES[row*12+leg];
            sx=q[0];
            sy=mirror?-q[1]:q[1];
            sz=mirror?-q[2]:q[2];
        } else {
            int hand=bone.startsWith("l_")?1:-1;
            switch(bone) {
                case "l_claw_1","r_claw_1" -> {
                    sx=side?-.13f:-.23f;
                    sy=hand*.067f;
                }
                case "l_claw_2","r_claw_2" -> sx=side?-.11f:-.37f;
                case "l_claw_5","r_claw_5" -> sx=-.14f;
                case "neck" -> {sx=side?.03f:-.11f;sz=side?(mirror?.12f:-.12f):0;}
                case "head" -> {sx=side?.04f:-.105f;sz=side?(mirror?.14f:-.14f):0;}
                case "spine_lower_1" -> sx=side?0:-.14f;
                default -> {
                    if((x==0 && y==0 && z==0 && px==0 && py==0 && pz==0))return null;
                }
            }
        }
        return new Channels(x*(1-k)+sx*k,y*(1-k)+sy*k,z*(1-k)+sz*k,
                px*(1-k),py*(1-k),pz*(1-k));
    }
}
