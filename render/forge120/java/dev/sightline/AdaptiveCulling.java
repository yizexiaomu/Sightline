package dev.sightline;

/**
 * Render-thread feedback for optional CPU occlusion only. Hard distance, view,
 * known wall volumes and GPU depth are always evaluated first. A budget miss
 * draws the candidate. Worker, allocation and submission cost are sampled at
 * the point of use, never by waiting for a job or for the GPU.
 */
public final class AdaptiveCulling {
    private AdaptiveCulling() {}
    private static final int STRIDE = 32, MIN_BUDGET = 96;
    private static int budget, calls, checks, hits, samples, low, backoff, ticks, cursor, phase;
    private static long ns, totalTests, totalSaved, totalHits, measured, limitedFrames;
    private static boolean enabled, haveEye, moving;
    private static double x,y,z,fx,fy,fz;
    private static int nanosPerTest=280;
    private static int previousBudget = -1;

    static void reset() {
        enabled=haveEye=false;
        budget=previousBudget=-1;
        low=backoff=ticks=0;
        nanosPerTest=280;
    }

    static void begin(boolean scene, boolean allow,double cx,double cy,double cz,double dx,double dy,double dz) {
        if (!allow) { reset(); return; }
        double a=cx-x,b=cy-y,c=cz-z;
        double dot=fx*dx+fy*dy+fz*dz;
        moving=haveEye && (a*a+b*b+c*c>0.000004 || dot<0.999998);
        // Motion is common in real play. Reset for abrupt cuts, but keep the cost
        // model as the camera follows a steady pan or crosses a chunk boundary.
        if (!haveEye || scene || dot<0.91 || a*a+b*b+c*c>2.25) {
            low=backoff=ticks=0;
            nanosPerTest=280;
        }
        enabled=haveEye=true; x=cx;y=cy;z=cz;fx=dx;fy=dy;fz=dz;
        calls=checks=hits=samples=0; ns=0; ticks++;
        boolean probe=backoff>0 && ticks%32==0;
        int targetNs=moving ? 160_000 : 480_000;
        int byTime=Math.max(MIN_BUDGET, targetNs/Math.max(40,nanosPerTest));
        if (backoff>0 && !probe) {
            budget=moving?48:96;
            backoff--;
        } else if (moving) budget=Math.min(byTime,768);
        else if (ticks<=3 || probe) budget=8192;
        else budget=Math.min(byTime,8192);
        phase=(int)((ticks*0x9e3779b9L)>>>16);
        cursor=phase&31;
    }

    static boolean allow() {
        if (!enabled) return true;
        // Rotate a sparse sample over the whole stream when the last windows
        // found little to hide. Always retest on scene cuts and probe windows.
        int seq=++calls;
        if (checks>=budget || (budget<=96 && ((seq+phase)&15)!=0)) return false;
        checks++;
        return true;
    }
    static long start() { return enabled && ((cursor++)&(STRIDE-1))==0 ? System.nanoTime() : 0L; }
    static boolean finish(long start,boolean hidden) {
        if (start!=0) {
            ns+=Math.min(2_000_000L,System.nanoTime()-start);
            samples++;
        }
        if (hidden) hits++;
        return hidden;
    }
    static void end() {
        if (!enabled) return;
        previousBudget=budget;
        totalTests+=checks;totalHits+=hits;totalSaved+=calls-checks;
        if (calls>checks) limitedFrames++;
        if (samples>0) {
            measured+=ns;
            int estimate=(int)Math.min(100_000,ns/samples);
            nanosPerTest=(nanosPerTest*3+estimate+2)/4;
        }
        if (hits*30>=Math.max(1,checks)) { low=backoff=0; }
        else if (checks>=64 && hits*100<checks && (calls>=512 || (long)calls*nanosPerTest>180_000)) {
            if (++low>=3) {backoff=31;low=0;}
        }
    }
    static long savedCount() { return totalSaved; }
    static String indicator() {
        if (!enabled) return "off";
        return previousBudget<=96 ? "sparse" : moving ? "moving" : "normal";
    }
    public static String diagnostics() {
        return "adaptive="+(enabled?(previousBudget<=96?"sparse":moving?"moving":"normal"):"off")
                +" adaptiveBudget="+previousBudget+" adaptiveNs="+nanosPerTest
                +" adaptiveChecks="+totalTests+" adaptiveHits="+totalHits+" adaptiveSaved="+totalSaved
                +" adaptiveLimited="+limitedFrames+" adaptiveSampleNs="+measured;
    }
}