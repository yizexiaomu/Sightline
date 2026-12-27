package dev.sightline;

import org.joml.Matrix4f;

/** Maximum window depth per complete 8x8 tile. A single clear pixel makes its tile inconclusive. */
final class GpuDepthGrid {
    static final int TILE = 8;
    private static final int GUARD = 3, HISTORY_GUARD = 5;
    // Reject large turns, projection changes and translations. With
    // a fixed perspective eye a world ray is unchanged by a rotation, so
    // projecting the entire candidate into the old view is its inverse warp.
    private static final double COS_LIMIT = 0.9781476007; // 12 degrees
    private final Matrix4f clip = new Matrix4f();
    private double eyeX, eyeY, eyeZ;
    private int width, height, columns;
    private float[] samples = new float[0], coarse = new float[0];
    private int stride;
    private boolean reduced;
    // At a fixed eye a history test depends on the captured matrix and the
    // exact world box. Reprojected and ordinary tests use different guards.
    // A collision or any new readback is a miss, never an approximate hit.
    private static final int SLOTS=16384;
    private final long[] stamp=new long[SLOTS];
    private final double[] bounds=new double[SLOTS*6];
    private final boolean[] result=new boolean[SLOTS];
    private long sequence=1, reuse;
    long memoHits() { return reuse; }
    boolean cached(double a,double b,double c,double d,double e,double f,boolean history) {
        long x=(long)Math.floor(a*16.0),y=(long)Math.floor(b*16.0),z=(long)Math.floor(c*16.0);
        long h=(x*0x9e3779b97f4a7c15L)^(y*0xd6e8feb86659fd93L)^(z*0xc2b2ae3d27d4eb4fL);
        int i=(int)((h^(h>>>23))>>>50), j=i*6;
        long tag=(sequence<<1)|(history ? 1L : 0L);
        if (stamp[i]==tag && bounds[j]==a && bounds[j+1]==b && bounds[j+2]==c
                && bounds[j+3]==d && bounds[j+4]==e && bounds[j+5]==f) {
            reuse++;
            return result[i];
        }
        boolean hidden=hidden(a,b,c,d,e,f,history);
        bounds[j]=a; bounds[j+1]=b; bounds[j+2]=c;
        bounds[j+3]=d; bounds[j+4]=e; bounds[j+5]=f;
        stamp[i]=tag;
        return result[i]=hidden;
    }
    private void reduce() {
        int rows=(height+TILE-1)/TILE;
        stride=(columns+3)>>>2;
        int cells=stride*((rows+3)>>>2);
        if (coarse.length!=cells) coarse=new float[cells];
        else java.util.Arrays.fill(coarse,0f);
        for (int y=0;y<rows;y++) {
            int b=(y>>>2)*stride, offset=y*columns;
            for (int x=0;x<columns;x++) {
                float depth=samples[offset+x];
                int target=b+(x>>>2);
                coarse[target]=depth>0 && depth<1 ? Math.max(coarse[target],depth) : 1;
            }
        }
        reduced=true;
    }

    float[] resize(int w, int h) {
        sequence++;
        reduced=false;
        width = w;
        height = h;
        columns = (w + TILE - 1) / TILE;
        int cells = columns * ((h + TILE - 1) / TILE);
        if (samples.length != cells) samples = new float[cells];
        return samples;
    }

    void camera(Matrix4f matrix, double x, double y, double z) {
        sequence++;
        clip.set(matrix);
        eyeX = x;
        eyeY = y;
        eyeZ = z;
    }

    private static boolean perspective(Matrix4f m) {
        // Embedded translation (bobbing, stereo or third-party camera rigs)
        // changes the effective eye even if Minecraft's Camera is stationary.
        if (m.m30()!=0 || m.m31()!=0 || m.m33()!=0 || !(m.m32()<0) || !m.isFinite()) return false;
        double xx=m.m00(),xy=m.m10(),xz=m.m20(), yx=m.m01(),yy=m.m11(),yz=m.m21();
        double wx=m.m03(),wy=m.m13(),wz=m.m23();
        double zScale=m.m02()*wx+m.m12()*wy+m.m22()*wz;
        return Math.abs(wx*wx+wy*wy+wz*wz-1)<0.00001
                && Math.abs(xx*wx+xy*wy+xz*wz)<0.00001
                && Math.abs(yx*wx+yy*wy+yz*wz)<0.00001
                && Math.abs(xx*yx+xy*yy+xz*yz)<0.00001
                && zScale>=0.99998 && zScale<1.1
                && Math.abs(m.m02()-zScale*wx)<0.00001
                && Math.abs(m.m12()-zScale*wy)<0.00001
                && Math.abs(m.m22()-zScale*wz)<0.00001;
    }

    private static boolean matchingAxis(double x,double y,double z,double u,double v,double w) {
        double len=x*x+y*y+z*z, other=u*u+v*v+w*w;
        return len>0.000001 && Math.abs(other-len)<0.00001*len && x*u+y*v+z*w>COS_LIMIT*len;
    }

    private static double weight(double x,double y,double z,double u,double v,double w) {
        return Math.abs((x*u+y*v+z*w)/(x*x+y*y+z*z));
    }

    // The new clip w divided by the old one is affine in old NDC x and y.
    // Bound it on the full viewport, including ultrawide projections. With
    // window depth > 0.5 and zScale < 1.1, old w > 1.90 * near. A 0.55
    // ratio keeps even the nearest contributing sample above the near plane.
    private static boolean nearPlaneSafe(Matrix4f a,Matrix4f b) {
        double x=b.m03(),y=b.m13(),z=b.m23();
        double forward=x*a.m03()+y*a.m13()+z*a.m23();
        return forward-weight(a.m00(),a.m10(),a.m20(),x,y,z)
                -weight(a.m01(),a.m11(),a.m21(),x,y,z)>.55;
    }

    static boolean rotation(Matrix4f a, Matrix4f b) {
        return perspective(a) && perspective(b) && a.m32()==b.m32()
                && matchingAxis(a.m03(),a.m13(),a.m23(),b.m03(),b.m13(),b.m23())
                && matchingAxis(a.m00(),a.m10(),a.m20(),b.m00(),b.m10(),b.m20())
                && matchingAxis(a.m01(),a.m11(),a.m21(),b.m01(),b.m11(),b.m21())
                && nearPlaneSafe(a,b);
    }

    boolean sameView(Matrix4f current) { return clip.equals(current); }

    boolean canReproject(Matrix4f current,double x,double y,double z) {
        return x==eyeX && y==eyeY && z==eyeZ && rotation(clip,current);
    }

    boolean hidden(double x0, double y0, double z0, double x1, double y1, double z1) {
        return hidden(x0,y0,z0,x1,y1,z1,false);
    }

    boolean hidden(double x0, double y0, double z0, double x1, double y1, double z1, boolean reproject) {
        if (!(x0 < x1 && y0 < y1 && z0 < z1)) return false;
        x0 -= eyeX; y0 -= eyeY; z0 -= eyeZ;
        x1 -= eyeX; y1 -= eyeY; z1 -= eyeZ;
        double left = 1, right = -1, bottom = 1, top = -1, nearest = 1;
        for (int i = 0; i < 8; i++) {
            double x = (i & 1) == 0 ? x0 : x1;
            double y = (i & 2) == 0 ? y0 : y1;
            double z = (i & 4) == 0 ? z0 : z1;
            double w = clip.m03()*x + clip.m13()*y + clip.m23()*z + clip.m33();
            if (!(w > 0.01)) return false;
            double inv = 1.0 / w;
            double depth = (clip.m02()*x + clip.m12()*y + clip.m22()*z + clip.m32()) * inv;
            if (!(depth > -1 && depth < 1)) return false;
            double u = (clip.m00()*x + clip.m10()*y + clip.m20()*z + clip.m30()) * inv;
            double v = (clip.m01()*x + clip.m11()*y + clip.m21()*z + clip.m31()) * inv;
            left = Math.min(left, u); right = Math.max(right, u);
            bottom = Math.min(bottom, v); top = Math.max(top, v);
            nearest = Math.min(nearest, depth);
        }
        // Avoid clip-edge ambiguity, cover jitter, and round outwards to whole tiles.
        if (!(left < right && bottom < top && left < 1 && bottom < 1 && right > -1 && top > -1)) return false;
        // A clipped history query would miss newly exposed parts of the box.
        // Leave a full guard band inside the *previous* viewport on all sides.
        if (reproject && ((left+1)*width < HISTORY_GUARD*2 || (1-right)*width < HISTORY_GUARD*2
                || (bottom+1)*height < HISTORY_GUARD*2 || (1-top)*height < HISTORY_GUARD*2)) return false;
        left=Math.max(-1,left);bottom=Math.max(-1,bottom);
        right=Math.min(1,right);top=Math.min(1,top);
        int guard=reproject ? HISTORY_GUARD : GUARD;
        int xMin = (int) ((left + 1) * 0.5 * width) - guard;
        int xMax = (int) ((right + 1) * 0.5 * width) + guard;
        int yMin = (int) ((bottom + 1) * 0.5 * height) - guard;
        int yMax = (int) ((top + 1) * 0.5 * height) + guard;
        if (reproject && (xMax>=width || yMax>=height || xMin<0 || yMin<0)) return false;
        xMin=Math.max(0,xMin);yMin=Math.max(0,yMin);
        xMax=Math.min(width-1,xMax);yMax=Math.min(height-1,yMax);
        xMin /= TILE; xMax /= TILE; yMin /= TILE; yMax /= TILE;
        int area=(xMax-xMin+1)*(yMax-yMin+1);
        if (area>8192) return false;
        float cutoff = (float) ((nearest + 1) * 0.5 - 0.000008);
        // A coarse pass can only prove coverage. A single unproven group
        // goes back to the fine grid, including partially covered edges.
        if (area>=64) {
            if (!reduced) reduce();
            boolean full=true;
            outer: for (int row=yMin>>>2;row<=yMax>>>2;row++) {
                for (int n=row*stride+(xMin>>>2),end=row*stride+(xMax>>>2);n<=end;n++) {
                    if (!(coarse[n]<cutoff)) {full=false;break outer;}
                }
            }
            if (full) return true;
        }
        for (int row = yMin; row <= yMax; row++) {
            int end = row * columns + xMax;
            for (int n = row * columns + xMin; n <= end; n++) {
                float sample = samples[n];
                if (!(sample > 0 && sample < cutoff)) return false;
            }
        }
        return true;
    }
}
