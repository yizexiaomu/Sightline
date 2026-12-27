package dev.sightline;

import me.jellysquid.mods.sodium.client.render.chunk.LocalSectionIndex;
import me.jellysquid.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import me.jellysquid.mods.sodium.client.util.iterator.ByteIterator;
import me.jellysquid.mods.sodium.client.util.iterator.ReversibleByteArrayIterator;
import net.minecraftforge.fml.ModList;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.WeakHashMap;

/** Leave the region, visibility graph, sprite list and block entity list untouched.
 * Scan the original iterator in its own order, including the reverse translucent pass.
 */
public final class EmbeddiumSections implements ByteIterator {
    static final boolean SUPPORTED = ModList.get().getModContainerById("embeddium")
            .map(c -> c.getModInfo().getVersion().toString().equals("0.3.31+mc1.20.1")).orElse(false);
    static final boolean OCULUS = ModList.get().getModContainerById("oculus")
            .map(c -> c.getModInfo().getVersion().toString().equals("1.8.0")).orElse(false);
    private final ByteIterator source;
    private final int cx,cy,cz;
    private final boolean distanceOnly;
    private final double limit;
    private int next=-1;

    private EmbeddiumSections(ChunkRenderList list, ByteIterator source, boolean distanceOnly, double limit) {
        this.source=source;
        this.distanceOnly=distanceOnly;
        this.limit=limit;
        var region=list.getRegion();
        cx=region.getChunkX();
        cy=region.getChunkY();
        cz=region.getChunkZ();
    }

    public static ByteIterator filter(ChunkRenderList list, boolean reverse) {
        if (!SUPPORTED || VersionBridge.shadowPass() || !Visibility.embeddiumPass())
            return list.sectionsWithGeometryIterator(reverse);
        int permission=OCULUS ? EmbeddiumOculus.permission() : 2;
        if (permission==0) return list.sectionsWithGeometryIterator(reverse);
        double limit=Visibility.terrainLimitSq();
        if (Visibility.wallBoxActive()) return wallSections(list,reverse,limit);
        if (permission==1 && !Double.isFinite(limit)) return list.sectionsWithGeometryIterator(reverse);
        int count=list.getSectionsWithGeometryCount();
        if (count<=0) return null;
        if (count>256) return list.sectionsWithGeometryIterator(reverse);
        Selection s=SELECTIONS.computeIfAbsent(list, ignored -> new Selection());
        long frame=Visibility.terrainFrame();
        if (!s.current(list,frame,count,permission,limit)) {
            if (s.reuse(list,frame,count,permission,limit)) return s.iterator(reverse);
            s.frame=frame;
            s.original=count;
            s.mode=permission;
            s.limit=limit;
            s.size=s.edgeCount=0;
            if (s.edgeMask!=null) java.util.Arrays.fill(s.edgeMask,0L);
            var region=list.getRegion();
            int x=region.getChunkX()<<4, y=region.getChunkY()<<4, z=region.getChunkZ()<<4;
            if (Double.isFinite(limit) && Bounds.distanceSquared(Visibility.cameraX(),Visibility.cameraY(),
                    Visibility.cameraZ(),x-0.5,y-0.5,z-0.5,x+128.5,y+64.5,z+128.5)>limit) {
                Visibility.recordSections(count);
                return null;
            }
            ByteIterator raw=list.sectionsWithGeometryIterator(false);
            if (raw==null) return null;
            if (s.kept==null) s.kept=new byte[256];
            EmbeddiumSections visible=new EmbeddiumSections(list,s.capture(list,raw,count),permission==1,limit);
            // The region and section tests include every center representable
            // in the packed geometry, including models protruding past a block.
            // Compute the boundary once for all layers in this camera snapshot.
            boolean boundary=Double.isFinite(limit) && !EmbeddiumDistance.inside(x,y,z,128,64,128,limit);
            if (!boundary) {
                while (visible.hasNext()) s.kept[s.size++]=(byte)visible.nextByteAsInt();
                return s.iterator(reverse);
            }
            while (visible.hasNext()) {
                int i=visible.nextByteAsInt();
                s.kept[s.size++]=(byte)i;
                if (!EmbeddiumDistance.inside(x+(LocalSectionIndex.unpackX(i)<<4),
                        y+(LocalSectionIndex.unpackY(i)<<4),z+(LocalSectionIndex.unpackZ(i)<<4),16,16,16,limit))
                    s.markEdge(i);
            }
        }
        return s.iterator(reverse);
    }

    // Render thread only. No region, level, or upload object is held by a value.
    // Only reuse between frames with the same visibility generation and the same
    // ordered list of sections. The original viewport, graph and lists stay intact.
    private static final WeakHashMap<ChunkRenderList,Selection> SELECTIONS = new WeakHashMap<>();

    static final class Selection {
        long frame = Long.MIN_VALUE, snapshot=Long.MIN_VALUE;
        int listFrame;
        byte[] ordered;
        boolean current(ChunkRenderList list,long now,int count,int permission,double distance) {
            return frame==now && listFrame==list.getLastVisibleFrame()
                    && original==count && mode==permission && limit==distance;
        }
        boolean reuse(ChunkRenderList list,long now,int count,int permission,double distance) {
            listFrame=list.getLastVisibleFrame();
            boolean valid=Tune137.compat() && Visibility.terrainSnapshotValid();
            boolean test=valid && frame!=now && snapshot==Visibility.terrainGeneration()
                    && mode==permission && original==count && limit==distance && ordered!=null;
            snapshot=Long.MIN_VALUE;
            if (!test) return false;
            ByteIterator actual=list.sectionsWithGeometryIterator(false);
            if (actual==null) return false;
            for (int i=0;i<count;i++)
                if (!actual.hasNext() || actual.nextByteAsInt()!=(ordered[i]&255)) return false;
            if (actual.hasNext()) return false;
            frame=now;
            snapshot=Visibility.terrainGeneration();
            Visibility.recordSections(count-size);
            Visibility.terrainReuse(count);
            return true;
        }
        ByteIterator capture(ChunkRenderList list,ByteIterator raw,int count) {
            if (!Tune137.compat() || !Visibility.terrainSnapshotValid()) return raw;
            if (ordered==null) ordered=new byte[256];
            int n=0;
            while (n<count && raw.hasNext()) ordered[n++]=(byte)raw.nextByteAsInt();
            if (n!=count || raw.hasNext()) return list.sectionsWithGeometryIterator(false);
            snapshot=Visibility.terrainGeneration();
            return new ReversibleByteArrayIterator(ordered,n,false);
        }
        int original, size, mode, edgeCount;
        double limit;
        byte[] kept, edge;
        long[] edgeMask;
        void markEdge(int section) {
            if (edge==null) {
                edge=new byte[256];
                edgeMask=new long[4];
            }
            edge[edgeCount++]=(byte)section;
            edgeMask[section>>>6]|=1L<<section;
        }
        boolean needsDistance(int section) {
            return edgeCount!=0 && (edgeMask[section>>>6] & (1L<<section))!=0;
        }
        ByteIterator iterator(boolean reverse) {
            return size==0 ? null : new ReversibleByteArrayIterator(kept,size,reverse);
        }
        ByteIterator boundary(boolean reverse) {
            return edgeCount==0 ? null : new ReversibleByteArrayIterator(edge,edgeCount,reverse);
        }
    }

    // The original command builder already visited the accepted section list.
    // On an optional-injection mismatch, fall back to the renderer's own order.
    static Selection cached(ChunkRenderList list, double limit, int permission) {
        Selection s=SELECTIONS.get(list);
        if (s!=null && s.current(list,Visibility.terrainFrame(),list.getSectionsWithGeometryCount(),permission,limit)) return s;
        return null;
    }

    /** This is only the terrain renderer's submission iterator. Sprite animation,
     * block entities and rebuilds still see Embeddium's untouched source lists. */
    public static Iterator<ChunkRenderList> regions(Iterator<ChunkRenderList> source) {
        if (!SUPPORTED || !Visibility.wallBoxActive() || VersionBridge.shadowPass()
                || !Visibility.embeddiumPass() || (OCULUS && EmbeddiumOculus.permission()==0)) return source;
        double limit=Visibility.terrainLimitSq();
        return new Iterator<>() {
            private ChunkRenderList next;

            @Override public boolean hasNext() {
                while (next==null && source.hasNext()) {
                    ChunkRenderList list=source.next();
                    int count=list.getSectionsWithGeometryCount();
                    if (count>256 || (count>0 && select(list,count,limit).size!=0)) next=list;
                }
                return next!=null;
            }

            @Override public ChunkRenderList next() {
                if (!hasNext()) throw new NoSuchElementException();
                ChunkRenderList result=next;
                next=null;
                return result;
            }
        };
    }

    static ByteIterator wallSections(ChunkRenderList list, boolean reverse, double limit) {
        int original=list.getSectionsWithGeometryCount();
        if (original<=0) return null;
        if (original>256) return list.sectionsWithGeometryIterator(reverse);
        Selection s=select(list,original,limit);
        return s.iterator(reverse);
    }

    private static Selection select(ChunkRenderList list, int original, double limit) {
        long frame=Visibility.terrainFrame();
        Selection s=SELECTIONS.computeIfAbsent(list, ignored -> new Selection());
        if (!s.current(list,frame,original,3,limit)) {
            if (s.reuse(list,frame,original,3,limit)) return s;
            s.frame=frame;
            s.original=original;
            s.mode=3;
            s.limit=limit;
            s.size=0;
            var region=list.getRegion();
            int rx=region.getChunkX()<<4, ry=region.getChunkY()<<4, rz=region.getChunkZ()<<4;
            // The region is 8 x 4 x 8 sections. Include possible model protrusions.
            if (!Visibility.wallBoxOutside(rx-8,ry-8,rz-8,rx+136,ry+72,rz+136)) {
                ByteIterator source=list.sectionsWithGeometryIterator(false);
                if (source==null) return s;
                source=s.capture(list,source,original);
                if (s.kept==null) s.kept=new byte[256];
                double margin=OCULUS ? 2.0 : 1.0;
                while (source.hasNext()) {
                    int i=source.nextByteAsInt();
                    int x=rx+(LocalSectionIndex.unpackX(i)<<4);
                    int y=ry+(LocalSectionIndex.unpackY(i)<<4);
                    int z=rz+(LocalSectionIndex.unpackZ(i)<<4);
                    if (Visibility.wallBoxOutside(x-margin,y-margin,z-margin,
                            x+16+margin,y+16+margin,z+16+margin)) continue;
                    if (Double.isFinite(limit) && Bounds.distanceSquared(Visibility.cameraX(),Visibility.cameraY(),
                            Visibility.cameraZ(),x-0.5,y-0.5,z-0.5,x+16.5,y+16.5,z+16.5)>limit) continue;
                    s.kept[s.size++]=(byte)i;
                }
            }
            Visibility.recordSections(original-s.size);
        }
        return s;
    }

    @Override public boolean hasNext() {
        if (next>=0) return true;
        while (source.hasNext()) {
            int i=source.nextByteAsInt();
            int x=(cx+LocalSectionIndex.unpackX(i))<<4;
            int y=(cy+LocalSectionIndex.unpackY(i))<<4;
            int z=(cz+LocalSectionIndex.unpackZ(i))<<4;
            if (distanceOnly) {
                if (Bounds.distanceSquared(Visibility.cameraX(), Visibility.cameraY(), Visibility.cameraZ(),
                        x-0.5,y-0.5,z-0.5,x+16.5,y+16.5,z+16.5)>limit) {
                    Visibility.recordSections(1);
                    continue;
                }
            } else if (Visibility.hideSection(x,y,z)) continue;
            next=i;
            return true;
        }
        return false;
    }

    @Override public int nextByteAsInt() {
        if (!hasNext()) throw new java.util.NoSuchElementException();
        int result=next;
        next=-1;
        return result;
    }
}
