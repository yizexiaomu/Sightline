package dev.sightline;

/**
 * Render-thread governor. Never sleeps or joins workers. Each frame has separate
 * lanes for expensive terrain jobs and smaller object jobs. A burst of either
 * kind cannot consume the other lane. Only optional proofs are deferred.
 */
public final class RenderBudget {
    private RenderBudget() {}
    private static long previous, mean=8_000_000L, limited, deferred, slices, completed, peaks;
    private static int pressure, mesh, object, queueCap, maxSlices;
    private static long captureNs, submittedNs;
    private static boolean adaptive;
    private static long peaks137,previousCost,currentCost;
    private static int lag;
    static boolean congested(){ return lag>0; }
    static void reset() { previous=0; mean=8_000_000L; pressure=0; lag=0;previousCost=currentCost=0; }
    static void begin(long now,int workers,int backlog,boolean motion,boolean auto) {
        long dt=now-previous;
        previous=now;
        adaptive=auto;
        if (dt>0 && dt<250_000_000L) {
            boolean slow=dt>Math.max(9_000_000L,mean+mean/2);
            if (slow || backlog>workers*24) pressure=Math.min(12,pressure+4);
            else if (pressure>0) pressure--;
            mean+=(Math.min(dt,32_000_000L)-mean)/16;
        } else { pressure=0; mean=8_000_000L; }
        int scale=!auto ? 100 : pressure>=8 ? 25 : pressure>=4 ? 50 : motion ? 75 : 100;
        if (auto && Tune137.smooth()) {
            // A previous burst of preparation or a long frame should not be
            // followed by an equally expensive catch-up frame.
            if ((dt>mean+mean/3 && dt>8_000_000L && dt<150_000_000L)
                    || currentCost>360_000L || backlog>workers*15) lag=4;
            else if (lag>0) lag--;
            previousCost=(previousCost*3+Math.min(currentCost,2_000_000L))/4;
            if (lag>0) {
                scale=Math.min(scale,lag>=3?32:58);
                peaks137++;
            } else if (previousCost>190_000L) scale=Math.min(scale,72);
        } else lag=0;
        currentCost=0;
        if (scale<100) limited++;
        int lanes=Math.max(1,Math.min(workers,12));
        object=auto ? Math.max(16,(lanes*48+80)*scale/100) : Integer.MAX_VALUE;
        mesh=auto ? Math.max(3,(lanes*3+12)*scale/100) : Integer.MAX_VALUE;
        queueCap=auto ? Math.max(12,(lanes*24+24)*scale/100) : 4096;
        maxSlices=auto ? Math.max(6,96*scale/100) : 256;
        captureNs=(auto ? 350_000L : 800_000L)*scale/100;
        submittedNs=0;
    }
    static boolean accept(boolean terrain,int queued) {
        if (queued>=queueCap || (terrain ? mesh : object)<=0 || (adaptive && submittedNs>420_000L)) {
            deferred++;
            return false;
        }
        if (terrain) mesh--; else object--;
        return true;
    }
    static void cost(long start) {
        if (adaptive) {
            long ns=Math.max(0,System.nanoTime()-start);
            submittedNs+=ns;currentCost+=ns;
        }
    }
    static void addCapture(long elapsed) { currentCost+=Math.max(0L,elapsed); }
    static long deadline() { return System.nanoTime()+captureNs; }
    static int sliceLimit() { return maxSlices; }
    static void capture(int n,boolean incomplete) {
        slices+=n;
        if (incomplete) peaks++;
    }
    static void published() { completed++; }
    public static String diagnostics() {
        return "peakCuts137="+peaks137+" budgetPressure="+pressure+" budgetLimited="+limited+" budgetDeferred="+deferred+
                " budgetCaptureSlices="+slices+" budgetStaged="+peaks+" budgetPublished="+completed;
    }
}