package dev.sightline;

/** Independent experimental paths. All paths fall back to the 1.3.6 implementation. */
public final class Tune137 {
    private Tune137() {}
    static final int LIGHT=1, TILES=2, GPU=4, MECHANICS=8, SHADOW=16, CPU=32, SMOOTH=64, COMPAT=128;
    private static final int DEFAULTS=255;
    private static final int BOOT=Integer.getInteger("sightline.features",DEFAULTS)&255;
    private static final boolean FIXED=Boolean.getBoolean("sightline.fixedFeatures");
    private static volatile int experiment=BOOT;
    private static volatile int active=BOOT;
    private static final BenefitProbe[] profiles={new BenefitProbe(),new BenefitProbe()};
    private static int profile=-1;
    private static long previous;
    private static boolean running;
    private static long switches;
    public static boolean light() { return Settings.enabled && (active&LIGHT)!=0; }
    public static boolean tiles() { return Settings.enabled && (active&TILES)!=0; }
    public static boolean gpu() { return Settings.enabled && (active&GPU)!=0; }
    public static boolean mechanics() { return Settings.enabled && (active&MECHANICS)!=0; }
    public static boolean shadows() { return Settings.enabled && (active&SHADOW)!=0; }
    public static boolean cpu() { return Settings.enabled && (active&CPU)!=0; }
    public static boolean smooth() { return Settings.enabled && (active&SMOOTH)!=0; }
    public static boolean compat() { return Settings.enabled && (active&COMPAT)!=0; }
    // Optional, process-local experimental control for the standalone comparison harness.
    public static void compare(int bits) { if (FIXED) experiment=bits&255; }
    static int mask() { return active; }
    static void reset() {
        if (!running) return;
        running=false;
        profile=-1;previous=0;active=experiment;
        for (var v:profiles) v.reset();
    }
    static boolean begin(boolean wall,boolean changed,boolean newWorld,boolean measurable) {
        int next=wall?1:0;
        if (newWorld) reset();
        running=true;
        long now=System.nanoTime();
        long dt=now-previous;
        previous=now;
        boolean stable=profile==next && !changed && measurable;
        if (profile!=next && profile>=0) profiles[profile].interrupt();
        profile=next;
        int bits=experiment;
        if (!FIXED && Settings.adaptive) {
            int relevant=bits&(CPU|SMOOTH|COMPAT);
            if (Settings.machines && Settings.machineBoost) relevant|=bits&MECHANICS;
            if (Settings.gpuOcclusion && !wall) relevant|=bits&GPU;
            if (Settings.pipelineBoost) relevant|=bits&(TILES|LIGHT);
            if (Settings.wallBoost) relevant|=bits&SHADOW;
            bits&=~profiles[next].test(dt,stable,relevant);
        } else profiles[next].interrupt();
        if (active==bits) return false;
        active=bits;switches++;
        return true;
    }
    public static String diagnostics() {
        return "features137="+active+" switches137="+switches+" guardOff137="+
                profiles[0].disabled()+"/"+profiles[1].disabled()+" checked137="+
                (profiles[0].tested()+profiles[1].tested());
    }
}