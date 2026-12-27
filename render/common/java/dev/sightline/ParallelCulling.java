package dev.sightline;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * The render thread publishes small immutable occupancy masks. A worker never owns
 * a Level, Section, VertexBuffer, Entity, or a mutable game transform. Results are
 * polled, not awaited. Unknown cells are air. A mutation retires the relevant mask
 * before a previously positive proof can be reused in a subsequent render.
 */
public final class ParallelCulling {
    private ParallelCulling() {}
    private static final int PROCESSORS = Runtime.getRuntime().availableProcessors();
    private static final int MAX_TILES = 32_768, MAX_JOBS = 4_096;
    private static final long[] AIR = new long[64];
    private static final AtomicInteger IDS = new AtomicInteger();
    private static final LongAdder FINISHED = new LongAdder(), FAILED = new LongAdder();
    private static final IdentityHashMap<int[], Slot> MESHES = new IdentityHashMap<>();
    private static final HashMap<Box, Slot> OBJECTS = new HashMap<>();
    private static final ArrayDeque<Slot> MAINTENANCE=new ArrayDeque<>();
    private static long swept,evicted,boxHits,delayedRefinements;
    private static final Slot[] HOT=new Slot[16384];
    private static boolean trim;
    private static WeakReference<Object> level = new WeakReference<>(null);
    private static volatile Store store;
    private static ThreadPoolExecutor pool;
    private static View view;
    private static boolean active;
    private static long frame, used, offered, lastMove;
    private static int threads;

    public static int workerCount(int value) {
        if (value < 0) return 0;
        if (value == 0) return Math.max(1, Math.min(6, PROCESSORS-2));
        return Math.max(1, Math.min(Math.min(12, value), PROCESSORS-1));
    }
    public static boolean active() { return active && store != null && !store.retired; }
    public static String diagnostics() {
        return "workers="+threads+" submitted="+offered+" finished="+FINISHED.sum()+" used="+used
                +" failures="+FAILED.sum()+" queued="+(pool == null ? 0 : pool.getQueue().size())
                +" snapshots="+(store == null ? 0 : store.copied)
                +" boxHits137="+boxHits+" delayed137="+delayedRefinements+" sweepChecks="+swept+" sweepEvictions="+evicted+" slots="+MAINTENANCE.size()
                +" "+RenderBudget.diagnostics();
    }

    private static long columnKey(int x,int z) {
        return (((long)x << 32) ^ (z & 0xffffffffL)) * 0x9e3779b97f4a7c15L;
    }
    private static final class Column {
        final ConcurrentHashMap<Integer,Tile> rows = new ConcurrentHashMap<>();
        volatile boolean dead;
    }
    private static final class Tile {
        final Column column;
        final int x,y,z;
        volatile long[] data;
        volatile boolean dead;
        Tile(Column column,int x,int y,int z) { this.column=column; this.x=x; this.y=y; this.z=z; }
        boolean invalid() { return dead || column.dead; }
    }
    private static final class Store {
        final ConcurrentHashMap<Long,Column> columns = new ConcurrentHashMap<>();
        final ConcurrentLinkedQueue<Tile> requests = new ConcurrentLinkedQueue<>();
        final AtomicLong revision = new AtomicLong();
        final AtomicInteger size = new AtomicInteger();
        volatile boolean retired;
        long copied;
        Tile staging;
        WorldCapture.Slice reader;

        Tile lookup(int x,int y,int z) {
            Column c=columns.computeIfAbsent(columnKey(x,z),k->new Column());
            Tile t=c.rows.get(y);
            if (t!=null) return t;
            if (size.get()>=MAX_TILES || retired) return null;
            Tile fresh=new Tile(c,x,y,z);
            t=c.rows.putIfAbsent(y,fresh);
            if (t!=null) return t;
            size.incrementAndGet();
            requests.offer(fresh);
            return fresh;
        }
        // Only this method reads game data, and only on the calling render thread.
        void capture() {
            if (staging==null && requests.isEmpty()) return;
            long start=System.nanoTime(),deadline=RenderBudget.deadline();
            int n=0, published=0;
            while (n<RenderBudget.sliceLimit() && published<32) {
                if (staging==null) {
                    staging=requests.poll();
                    if (staging==null) break;
                    reader=new WorldCapture.Slice();
                }
                Tile t=staging;
                n++;
                if (t.invalid()) staging=null;
                else {
                    long[] bits=reader.step(t.x,t.y,t.z);
                    if (bits!=null) {
                        if (!t.invalid()) {
                            t.data=bits;
                            copied++; published++;
                            RenderBudget.published();
                        }
                        staging=null;
                    }
                }
                if (staging==null) reader=null;
                if (System.nanoTime()>=deadline) break;
            }
            RenderBudget.capture(n,staging!=null);
            RenderBudget.addCapture(System.nanoTime()-start);
        }
    }

    public static void dirty(int x,int y,int z) {
        Visibility.sceneChanged();
        Store s=store;
        if (s==null || s.retired) return;
        Column c=s.columns.get(columnKey(x,z));
        if (c==null) return;
        Tile t=c.rows.remove(y);
        if (t!=null) { t.dead=true; s.revision.incrementAndGet(); s.size.decrementAndGet(); }
    }
    public static void dirtyColumn(int x,int z) {
        Visibility.sceneChanged();
        Store s=store;
        if (s==null || s.retired) return;
        Column c=s.columns.remove(columnKey(x,z));
        if (c!=null) { c.dead=true; s.revision.incrementAndGet(); s.size.addAndGet(-c.rows.size()); }
    }
    public static void clearWorld() {
        Visibility.sceneChanged();
        Store s=store;
        if (s!=null) s.retired=true;
    }
    // A full-screen wall already bounds every camera ray. Avoid snapshots and
    // new tasks without tearing down and re-creating the pool on every turn.
    static void park() { active=false; RenderBudget.reset(); }
    static void stop() {
        active=false;
        if (pool==null) return;
        clearWorld();
        store=null;
        pool.shutdownNow(); // never wait for termination
        pool=null; threads=0; view=null;
        MESHES.clear(); OBJECTS.clear(); MAINTENANCE.clear(); Arrays.fill(HOT,null); RenderBudget.reset(); level.clear();
    }
    static void begin(Object world, int setting, double x,double y,double z,double fx,double fy,double fz,
                      double limit,Matrix4fc clip,double ox,double oy,double oz,FrontWall wall) {
        int count=workerCount(setting);
        if (count==0 || world==null) { stop(); return; }
        if (threads!=count || level.get()!=world || store==null || store.retired) {
            stop();
            store=new Store(); level=new WeakReference<>(world); threads=count;
            pool=new ThreadPoolExecutor(count,count,3,TimeUnit.SECONDS,new LinkedBlockingQueue<>(MAX_JOBS),
                    r->{ Thread t=new Thread(r,"Sightline-worker-"+IDS.incrementAndGet());
                         t.setDaemon(true); t.setPriority(Thread.NORM_PRIORITY-1); return t; });
            pool.allowCoreThreadTimeOut(true);
        }
        frame++;
        if (view==null || view.x!=x || view.y!=y || view.z!=z) lastMove=frame;
        if (view==null || !view.wall.equals(wall) || !view.same(x,y,z,fx,fy,fz,limit,clip,ox,oy,oz))
            view=new View(x,y,z,fx,fy,fz,limit,clip,ox,oy,oz,wall);
        RenderBudget.begin(System.nanoTime(),count,pool.getQueue().size(),frame-lastMove<4,Settings.adaptive);
        // Clock sweep. A large burst of temporary moving entities no longer
        // scans both maps in a single frame. Never republish a stale proof.
        int entries=MAINTENANCE.size();
        trim=Tune137.smooth() && Settings.adaptive && RenderBudget.congested();
        int checks=Math.min(entries,Math.min(1024,16+(entries>>>5)));
        if (trim && entries<48_000) checks=Math.max(4,checks>>>2);
        for (int i=0;i<checks;i++) {
            Slot cursor=MAINTENANCE.removeFirst();
            if (cursor.expired()) {
                if (cursor.key instanceof Box b) {
                    OBJECTS.remove(b);
                    int lane=index(b.x0,b.y0,b.z0,b.sample);
                    if (HOT[lane]==cursor) HOT[lane]=null;
                }
                else MESHES.remove((int[])cursor.key);
                evicted++;
            } else MAINTENANCE.addLast(cursor);
        }
        swept+=checks;
        store.capture();
        active=true;
    }

    /** Camera axes, frustum origin, and matrix have independent lifetimes in vanilla. */
    private static final class View {
        final double x,y,z,fx,fy,fz,limit,ox,oy,oz;
        final Matrix4f matrix;
        final FrustumIntersection frustum;
        final FrontWall wall;
        View(double x,double y,double z,double fx,double fy,double fz,double limit,Matrix4fc clip,double ox,double oy,double oz,FrontWall wall) {
            this.wall=wall;
            this.x=x; this.y=y; this.z=z; this.fx=fx; this.fy=fy; this.fz=fz; this.limit=limit;
            this.ox=ox; this.oy=oy; this.oz=oz;
            matrix=new Matrix4f(clip); frustum=new FrustumIntersection(matrix);
        }
        boolean same(double x,double y,double z,double fx,double fy,double fz,double limit,Matrix4fc clip,double ox,double oy,double oz) {
            return this.x==x && this.y==y && this.z==z && this.fx==fx && this.fy==fy && this.fz==fz
                    && this.limit==limit && this.ox==ox && this.oy==oy && this.oz==oz && matrix.equals(clip);
        }
        boolean outside(int x0,int y0,int z0,int x1,int y1,int z1) {
            if (wall.covers(x0,y0,z0,x1,y1,z1)) return true;
            double d=Bounds.distanceSquared(x,y,z,x0,y0,z0,x1,y1,z1);
            return d>0.01 && (d>limit || Bounds.behind(x,y,z,fx,fy,fz,x0,y0,z0,x1,y1,z1)
                 || !frustum.testAab((float)(x0-ox),(float)(y0-oy),(float)(z0-oz),
                                     (float)(x1-ox),(float)(y1-oy),(float)(z1-oz)));
        }
    }
    private static int index(double x,double y,double z,boolean sample) {
        long bits=(long)Math.floor(x*16)*0xd6e8feb86659fd93L
                ^ (long)Math.floor(y*16)*0x9e3779b97f4a7c15L
                ^ (long)Math.floor(z*16)*0xc2b2ae3d27d4eb4fL;
        return ((int)((bits^(bits>>>31))>>>50)) ^ (sample?0x1d23:0);
    }
    private record Box(double x0,double y0,double z0,double x1,double y1,double z1,boolean sample) {
        boolean same(double a,double b,double c,double d,double e,double f,boolean sampling) {
            return x0==a && y0==b && z0==c && x1==d && y1==e && z1==f && sample==sampling;
        }
    }
    private static final class Slot {
        final Object key;
        Slot(Object key) { this.key=key; MAINTENANCE.addLast(this); }
        long seen=frame;
        Job pending,ready;
        View projected;
        Job projectedJob;
        Runs runs;
        boolean expired() {
            if (seen>=frame-48) return false;
            if (pending!=null) pending.cancel=true;
            return true;
        }
    }
    // A worker's private read set avoids repeated lookups in the concurrent directory.
    // A missing mask is frozen as air for this job and triggers a retry after publication.
    private static final class Reader implements Occlusion.Solids {
        final Store source;
        final Long2ObjectOpenHashMap<long[]> masks=new Long2ObjectOpenHashMap<>(8);
        final ArrayList<Tile> deps=new ArrayList<>(8), missing=new ArrayList<>();
        long last=Long.MIN_VALUE;
        long[] bits;
        Reader(Store source) { this.source=source; }
        @Override public boolean solid(int x,int y,int z) {
            int sx=x>>4, sy=y>>4, sz=z>>4;
            long key=((long)sx<<42) ^ (((long)sz & 0x3fffffL)<<20) ^ (sy&0xfffffL);
            if (bits==null || key!=last) {
                last=key; bits=masks.get(key);
                if (bits==null) {
                    Tile t=source.lookup(sx,sy,sz);
                    if (t!=null) {
                        deps.add(t);
                        bits=t.data;
                        if (bits==null) missing.add(t);
                    }
                    if (bits==null) bits=AIR;
                    masks.put(key,bits);
                }
            }
            int i=((y&15)<<8)|((z&15)<<4)|(x&15);
            return (bits[i>>>6] & (1L<<(i&63)))!=0;
        }
    }
    static final class Runs {
        static final Runs NONE=new Runs(0,new int[0]);
        final int rejected;
        final int[] ranges;
        Runs(int rejected,int[] ranges) { this.rejected=rejected; this.ranges=ranges; }
    }
    private static final class Job implements Runnable {
        final Store source;
        final View eye;
        final int[] mesh;
        final Box box;
        final int x,y,z;
        final double margin;
        volatile boolean cancel,done;
        // Everything below is published by the volatile write to done.
        Tile[] deps,missing;
        long verified=-1;
        boolean hidden;
        long[] walls;
        Runs runs;
        Job(int[] mesh,int x,int y,int z,Box box,double margin) {
            this.source=store; this.eye=view; this.mesh=mesh; this.x=x; this.y=y; this.z=z;
            this.box=box; this.margin=margin;
        }
        boolean nearby() {
            return Math.abs(eye.x-view.x)<=margin && Math.abs(eye.y-view.y)<=margin
                    && Math.abs(eye.z-view.z)<=margin && !source.retired && !cancel
                    && (mesh==null || eye.limit>=view.limit);
        }
        boolean valid() {
            if (!nearby()) return false;
            long rev=source.revision.get();
            if (verified!=rev) {
                for (Tile t:deps) if (t.invalid()) return false;
                verified=rev;
            }
            return true;
        }
        boolean retry() {
            if (missing.length==0) return false;
            for (Tile t:missing) if (t.data==null && !t.invalid()) return false;
            return true;
        }
        @Override public void run() {
            if (cancel || source.retired) return;
            try {
                Reader voxels=new Reader(source);
                if (box!=null) {
                    hidden=occluded(voxels,box.x0,box.y0,box.z0,box.x1,box.y1,box.z1,box.sample);
                } else {
                    // For a moving eye the proof applies to a cube of radius margin.
                    // Only trace faces that could enter the cutoff anywhere inside it.
                    double radius=Math.sqrt(eye.limit)+Math.sqrt(3)*margin+1e-6;
                    double queryLimit=radius*radius;
                    for (int i=0;i<mesh.length;i++) {
                        if ((i&31)==0 && (cancel || source.retired)) return;
                        int q=mesh[i];
                        if (q<0) continue;
                        int x0=x+(q&31), y0=y+((q>>>5)&31), z0=z+((q>>>10)&31);
                        int x1=x+((q>>>15)&31), y1=y+((q>>>20)&31), z1=z+((q>>>25)&31);
                        double distance=Bounds.distanceSquared(eye.x,eye.y,eye.z,x0,y0,z0,x1,y1,z1);
                        if (distance<=0.01 || distance>queryLimit) continue;
                        if (occluded(voxels,x0-.001,y0-.001,z0-.001,x1+.001,y1+.001,z1+.001,false)) {
                            if (walls==null) walls=new long[(mesh.length+63)>>>6];
                            walls[i>>>6]|=1L<<(i&63);
                        }
                    }
                    runs=project(eye,mesh,x,y,z,walls);
                }
                deps=voxels.deps.toArray(new Tile[0]);
                missing=voxels.missing.toArray(new Tile[0]);
                FINISHED.increment();
            } catch (RuntimeException bad) {
                cancel=true;
                FAILED.increment();
                if (FAILED.sum()==1) System.getLogger("Sightline").log(System.Logger.Level.WARNING,
                        "Worker failed. Drawing unverified targets.",bad);
            } finally { done=true; }
        }
        private boolean occluded(Reader voxels,double a,double b,double c,double d,double e,double f,boolean sample) {
            return margin==0
                    ? Occlusion.hiddenFull(voxels,eye.x,eye.y,eye.z,a,b,c,d,e,f,sample)
                    : Occlusion.hiddenRegion(voxels,eye.x,eye.y,eye.z,a,b,c,d,e,f,margin);
        }
    }
    private static Job poll(Slot slot,int[] mesh,int x,int y,int z,Box box) {
        slot.seen=frame;
        Job j=slot.pending;
        if (j!=null) {
            if (!j.nearby() || j.x!=x || j.y!=y || j.z!=z) { j.cancel=true; slot.pending=null; }
            else if (j.done) {
                if (j.valid()) slot.ready=j;
                slot.pending=null;
            }
        }
        j=slot.ready;
        if (j!=null && (j.x!=x || j.y!=y || j.z!=z || !j.valid())) slot.ready=j=null;
        // While moving, prove occlusion for a whole camera cell. Once stationary,
        // refine against the exact eye, including optional aggressive object sampling.
        double margin=frame-lastMove<4 ? 0.375 : 0;
        // An already valid proof for the whole camera cell remains valid at
        // the exact eye. Defer refinement only, never invalidation or first use.
        boolean refine=j!=null && margin==0 && j.margin!=0;
        if (trim && refine && (frame&3)!=0) { refine=false; delayedRefinements++; }
        if (slot.pending==null && (j==null || j.retry() || refine)
                && RenderBudget.accept(mesh!=null,pool.getQueue().size())) {
            long started=System.nanoTime();
            Job task=new Job(mesh,x,y,z,box,margin);
            try { pool.execute(task); slot.pending=task; offered++; }
            catch (RejectedExecutionException ignored) { /* Full queue: render and retry next frame. */ }
            RenderBudget.cost(started);
        }
        if (j!=null) used++;
        return j;
    }

    static boolean hidden(double x0,double y0,double z0,double x1,double y1,double z1,boolean sample) {
        if (!active()) return false;
        boolean quick=Tune137.cpu();
        int lane=quick ? index(x0,y0,z0,sample) : 0;
        Slot saved=quick ? HOT[lane] : null;
        if (saved!=null && saved.key instanceof Box exact && exact.same(x0,y0,z0,x1,y1,z1,sample)) {
            boxHits++;
            Job prior=poll(saved,null,0,0,0,exact);
            return prior!=null && prior.hidden;
        }
        Box box=new Box(x0,y0,z0,x1,y1,z1,sample);
        Slot slot=OBJECTS.get(box);
        if (slot==null) {
            if (OBJECTS.size()>=65_536) return false;
            OBJECTS.put(box,slot=new Slot(box));
        }
        if (quick) HOT[lane]=slot;
        Job result=poll(slot,null,0,0,0,box);
        return result!=null && result.hidden;
    }

    static Runs faces(int[] mesh,int x,int y,int z) {
        if (!active()) return Runs.NONE;
        Slot slot=MESHES.get(mesh);
        if (slot==null) {
            if (MESHES.size()>=16_384) return Runs.NONE;
            MESHES.put(mesh,slot=new Slot(mesh));
        }
        Job j=poll(slot,mesh,x,y,z,null);
        if (j!=null && j.eye==view) return j.runs;
        // Reuse wall proofs across rotations, but never outdated view/distance decisions.
        if (slot.projected!=view || slot.projectedJob!=j) {
            slot.projected=view; slot.projectedJob=j;
            slot.runs=project(view,mesh,x,y,z,j==null ? null : j.walls);
        }
        return slot.runs;
    }
    private static Runs project(View v,int[] mesh,int x,int y,int z,long[] walls) {
        int from=0, skipped=0, n=0;
        int[] runs=null;
        for (int i=0;i<mesh.length;i++) {
            int q=mesh[i];
            if (q<0) continue;
            if ((walls==null || (walls[i>>>6] & (1L<<(i&63)))==0)
                    && !v.outside(x+(q&31),y+((q>>>5)&31),z+((q>>>10)&31),
                    x+((q>>>15)&31),y+((q>>>20)&31),z+((q>>>25)&31))) continue;
            if (i>from) {
                if (runs==null) runs=new int[16];
                if (n==runs.length) runs=Arrays.copyOf(runs,n*2);
                runs[n++]=from; runs[n++]=i;
            }
            skipped++; from=i+1;
        }
        if (skipped==0) return Runs.NONE;
        int[] packed=runs==null ? new int[2] : Arrays.copyOf(runs,n+2);
        if (from<mesh.length) { packed[n++]=from; packed[n++]=mesh.length; }
        return new Runs(skipped,n==packed.length ? packed : Arrays.copyOf(packed,n));
    }
}
