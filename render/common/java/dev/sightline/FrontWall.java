package dev.sightline;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** A short-lived proof for the particular case where a nearby wall fills the viewport. */
record FrontWall(int axis, int back) {
    static final FrontWall NONE = new FrontWall(0,0);

    boolean covers(double x0,double y0,double z0,double x1,double y1,double z1) {
        return switch (axis) {
            case 1 -> x0>=back;
            case -1 -> x1<=back;
            case 2 -> y0>=back;
            case -2 -> y1<=back;
            case 3 -> z0>=back;
            case -3 -> z1<=back;
            default -> false;
        };
    }

    /** Scratch belongs exclusively to the render thread. Only the immutable result may leave it. */
    static final class Probe {
        private final WallVolume tiles=new WallVolume();
        boolean masked(double x0,double y0,double z0,double x1,double y1,double z1) {
            return tiles.hidden(x0,y0,z0,x1,y1,z1);
        }
        private final double[] lo=new double[3], hi=new double[3];
        double min(int axis) { return lo[axis]; }
        double max(int axis) { return hi[axis]; }
        boolean outside(double x0,double y0,double z0,double x1,double y1,double z1) {
            return x0>hi[0] || y0>hi[1] || z0>hi[2] || x1<lo[0] || y1<lo[1] || z1<lo[2];
        }
        private final Matrix4f inverse=new Matrix4f();
        private final Vector3f[] near=new Vector3f[4], rays=new Vector3f[4];
        private final double[] eye=new double[3];
        Probe() {
            for(int i=0;i<4;i++) {near[i]=new Vector3f();rays[i]=new Vector3f();}
        }

        FrontWall find(Matrix4fc clip,double x,double y,double z,double fx,double fy,double fz,
                       Occlusion.Solids blocks) {
            tiles.reset();
            FrontWall simple=flat(clip,x,y,z,fx,fy,fz,blocks);
            if (simple!=NONE) return simple;
            return tiles.scan(clip,x,y,z,blocks,lo,hi);
        }
        private FrontWall flat(Matrix4fc clip,double x,double y,double z,double fx,double fy,double fz,
                       Occlusion.Solids blocks) {
            int a=Math.abs(fx)>=Math.abs(fz)?0:2;
            if (Math.abs(fy)>Math.max(Math.abs(fx),Math.abs(fz))) a=1;
            int b=(a+1)%3, c=(a+2)%3;
            int sign=(a==0?fx:a==1?fy:fz)>0?1:-1;
            eye[0]=x;eye[1]=y;eye[2]=z;
            clip.invert(inverse);
            if(!inverse.isFinite()) return NONE;
            for(int i=0;i<4;i++) {
                float u=(i&1)==0?-1:1,v=i<2?-1:1;
                inverse.transformProject(near[i].set(u,v,-1));
                inverse.transformProject(rays[i].set(u,v,0.5f));
                rays[i].sub(near[i]);
                if(!near[i].isFinite() || !rays[i].isFinite() || rays[i].get(a)*sign<0.005) return NONE;
            }
            // Test the actual front surface, strictly beyond the near plane. Every visible ray
            // crosses the convex quadrilateral spanned by these four intersections. Demand a
            // full opaque block at every cell of its expanded rectangle, including all seams.
            int cell=(int)Math.floor(eye[a]);
            for(int step=1;step<=4;step++) {
                cell+=sign;
                int front=sign>0?cell:cell+1;
                double db=Double.POSITIVE_INFINITY, dc=db, ub=-db, uc=-dc;
                boolean valid=true;
                for(int i=0;i<4;i++) {
                    double delta=front-eye[a]-near[i].get(a);
                    if(delta*sign<=0.01) { valid=false;break; }
                    double t=delta/rays[i].get(a);
                    double p=eye[b]+near[i].get(b)+t*rays[i].get(b);
                    double q=eye[c]+near[i].get(c)+t*rays[i].get(c);
                    db=Math.min(db,p); dc=Math.min(dc,q); ub=Math.max(ub,p); uc=Math.max(uc,q);
                }
                if(!valid)continue;
                if(!(ub-db<=16 && uc-dc<=16))return NONE;
                int b0=(int)Math.floor(db-0.02), b1=(int)Math.floor(ub+0.02);
                int c0=(int)Math.floor(dc-0.02), c1=(int)Math.floor(uc+0.02);
                if(!solid(blocks,a,cell,(b0+b1)>>1,(c0+c1)>>1))continue;
                scan:for(int j=b0;j<=b1;j++)for(int k=c0;k<=c1;k++) {
                    if(!solid(blocks,a,cell,j,k)) {valid=false;break scan;}
                }
                if(valid) {
                    // Bound the clipped view volume by both its near-plane corners
                    // and the complete wall cells. Never discard the wall itself.
                    lo[a]=cell;hi[a]=cell+1;
                    lo[b]=b0;hi[b]=b1+1;
                    lo[c]=c0;hi[c]=c1+1;
                    for(int axis=0;axis<3;axis++) {
                        double lower=Math.min(lo[axis],eye[axis]), upper=Math.max(hi[axis],eye[axis]);
                        for(Vector3f corner:near) {
                            double v=eye[axis]+corner.get(axis);
                            lower=Math.min(lower,v);upper=Math.max(upper,v);
                        }
                        lo[axis]=lower-0.0625;
                        hi[axis]=upper+0.0625;
                    }
                    return new FrontWall(sign*(a+1),front+sign);
                }
            }
            return NONE;
        }

        private static boolean solid(Occlusion.Solids s,int a,int u,int v,int w) {
            return a==0?s.solid(u,v,w):a==1?s.solid(w,u,v):s.solid(v,w,u);
        }
    }
}
