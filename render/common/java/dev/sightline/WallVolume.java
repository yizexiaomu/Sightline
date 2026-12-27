package dev.sightline;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/**
 * Conservative 16x16 screen mask. Each covered tile has a complete opaque
 * rectangle on one world plane between its near face and its far bound.
 * Neighbouring tiles may use different axes. No pixel or corner sampling
 * alone is sufficient to hide anything. Scratch stays on the render thread.
 */
public final class WallVolume {
    private static final int SIDE=16, STRIDE=SIDE+1, ALL=(1<<SIDE)-1;
    private static final FrontWall ENCLOSED=new FrontWall(4,0);
    private final Matrix4f clip=new Matrix4f(), inverse=new Matrix4f();
    private final Vector3f[] start=new Vector3f[STRIDE*STRIDE], direction=new Vector3f[STRIDE*STRIDE];
    private final int[] stamps=new int[STRIDE*STRIDE], corners=new int[4], closed=new int[SIDE];
    private final double[] eye=new double[3], depth=new double[SIDE*SIDE], low=new double[3], high=new double[3];
    private int stamp;
    private boolean partial;
    private double far;
    private static long builds, complete, masks, rejected;

    WallVolume(){
        for(int i=0;i<start.length;i++){start[i]=new Vector3f();direction[i]=new Vector3f();}
    }
    public static String diagnostics() {
        return "tileBuilds="+builds+" enclosed="+complete+" tileMasks="+masks+" tileRejected="+rejected;
    }
    void reset(){partial=false;}

    FrontWall scan(Matrix4fc projection,double x,double y,double z,Occlusion.Solids blocks,
                   double[] outMin,double[] outMax) {
        partial=false;
        clip.set(projection);
        clip.invert(inverse);
        if(!inverse.isFinite())return FrontWall.NONE;
        if(++stamp==0){java.util.Arrays.fill(stamps,0);stamp=1;}
        eye[0]=low[0]=high[0]=x;eye[1]=low[1]=high[1]=y;eye[2]=low[2]=high[2]=z;
        far=0;
        // A failed mid-screen test merely disables the optimization. It cannot
        // positively prove a tile, and the actual scan below still tests all cells.
        if (!tile(7,7,1,blocks,false) && !tile(3,8,1,blocks,false)
                && !tile(12,8,1,blocks,false) && !tile(8,11,1,blocks,false)) return FrontWall.NONE;
        builds++;
        java.util.Arrays.fill(closed,0);
        for(int row=0;row<SIDE;row+=4) for(int col=0;col<SIDE;col+=4) {
            if(tile(col,row,4,blocks,true))continue;
            for(int j=row;j<row+4;j+=2) for(int i=col;i<col+4;i+=2) {
                if(tile(i,j,2,blocks,true))continue;
                for(int b=j;b<j+2;b++)for(int a=i;a<i+2;a++)tile(a,b,1,blocks,true);
            }
        }
        int count=0;
        for(int row:closed)count+=Integer.bitCount(row);
        if(count<SIDE*SIDE){
            partial=count>=32;
            if(partial)masks++;
            return FrontWall.NONE;
        }
        for(int a=0;a<3;a++) {
            outMin[a]=low[a]-0.0625;
            outMax[a]=high[a]+0.0625;
        }
        // AABB rejection stays cheap for distant objects. The depth mask can
        // still reject objects close to an L-shaped wall inside the union box.
        partial=true;
        complete++;
        return ENCLOSED;
    }
    private boolean vertex(int i) {
        if(stamps[i]==stamp)return true;
        float u=(i%STRIDE)*(2f/SIDE)-1,v=(i/STRIDE)*(2f/SIDE)-1;
        Vector3f n=start[i],d=direction[i];
        inverse.transformProject(n.set(u,v,-1));
        inverse.transformProject(d.set(u,v,.5f));
        d.sub(n);
        if(!n.isFinite() || !d.isFinite() || !(clip.m03()*d.x+clip.m13()*d.y+clip.m23()*d.z>1e-5))return false;
        for(int a=0;a<3;a++){
            double p=eye[a]+n.get(a);
            low[a]=Math.min(low[a],p);
            high[a]=Math.max(high[a],p);
        }
        stamps[i]=stamp;
        return true;
    }
    private boolean tile(int ix,int iy,int size,Occlusion.Solids blocks,boolean commit) {
        int k=ix+iy*STRIDE;
        corners[0]=k;corners[1]=k+size;corners[2]=k+size*STRIDE;corners[3]=corners[2]+size;
        for(int i:corners)if(!vertex(i))return false;
        Vector3f d=direction[k];
        int first=Math.abs(d.x)>Math.abs(d.z)?0:2;
        if(Math.abs(d.y)>Math.abs(d.get(first)))first=1;
        for(int r=0;r<3;r++){
            int a=(first+r)%3,b=(a+1)%3,c=(a+2)%3;
            int sign=d.get(a)>0 ? 1:-1;
            boolean good=true;
            for(int i:corners)if(direction[i].get(a)*sign<0.006){good=false;break;}
            if(!good)continue;
            int cell=(int)Math.floor(eye[a]);
            search: for(int s=1;s<=5;s++){
                cell+=sign;
                int plane=sign>0?cell:cell+1;
                double b0=Double.POSITIVE_INFINITY,c0=b0,b1=-b0,c1=-b0;
                for(int i:corners){
                    Vector3f o=start[i],v=direction[i];
                    double delta=plane-eye[a]-o.get(a);
                    if(delta*sign<=.01)continue search;
                    double t=delta/v.get(a);
                    double p=eye[b]+o.get(b)+v.get(b)*t,q=eye[c]+o.get(c)+v.get(c)*t;
                    b0=Math.min(b0,p);b1=Math.max(b1,p);c0=Math.min(c0,q);c1=Math.max(c1,q);
                }
                if(!(b1-b0<=6 && c1-c0<=6 && b0>=eye[b]-12 && b1<=eye[b]+12 && c0>=eye[c]-12 && c1<=eye[c]+12))break;
                int l=(int)Math.floor(b0-.026),h=(int)Math.floor(b1+.026);
                int g=(int)Math.floor(c0-.026),j=(int)Math.floor(c1+.026);
                if(!solid(blocks,a,cell,(l+h)>>1,(g+j)>>1))continue;
                for(int p=l;p<=h;p++)for(int q=g;q<=j;q++)
                    if(!solid(blocks,a,cell,p,q))continue search;
                if(!commit)return true;
                low[a]=Math.min(low[a],cell);high[a]=Math.max(high[a],cell+1);
                low[b]=Math.min(low[b],l);high[b]=Math.max(high[b],h+1);
                low[c]=Math.min(low[c],g);high[c]=Math.max(high[c],j+1);
                // W is affine in world coordinates. Its maximum over the complete
                // covering blocks is a conservative far depth for the whole tile.
                double w=clip.m33()+maxW(a,cell,cell+1)+maxW(b,l,h+1)+maxW(c,g,j+1)+.0625;
                far=Math.max(far,w);
                int bits=((1<<size)-1)<<ix;
                for(int row=iy;row<iy+size;row++){
                    closed[row]|=bits;
                    for(int col=ix;col<ix+size;col++)depth[row*SIDE+col]=w;
                }
                return true;
            }
        }
        return false;
    }
    private static boolean solid(Occlusion.Solids blocks,int a,int cell,int p,int q){
        return a==0?blocks.solid(cell,p,q):a==1?blocks.solid(q,cell,p):blocks.solid(p,q,cell);
    }
    private double maxW(int a,int l,int h){
        double m=a==0?clip.m03():a==1?clip.m13():clip.m23();
        return m*((m>=0?h:l)-eye[a]);
    }
    boolean hidden(double x0,double y0,double z0,double x1,double y1,double z1) {
        if(!partial)return false;
        double x=(x0+x1)*.5-eye[0],y=(y0+y1)*.5-eye[1],z=(z0+z1)*.5-eye[2];
        double dx=(x1-x0)*.5,dy=(y1-y0)*.5,dz=(z1-z0)*.5;
        double wc=clip.m03()*x+clip.m13()*y+clip.m23()*z+clip.m33();
        double ew=Math.abs(clip.m03())*dx+Math.abs(clip.m13())*dy+Math.abs(clip.m23())*dz+.001;
        double near=wc-ew,back=wc+ew;
        if(!(near>.1 && back>=near && back<8192))return false;
        double u=clip.m00()*x+clip.m10()*y+clip.m20()*z+clip.m30();
        double du=Math.abs(clip.m00())*dx+Math.abs(clip.m10())*dy+Math.abs(clip.m20())*dz+.001;
        double v=clip.m01()*x+clip.m11()*y+clip.m21()*z+clip.m31();
        double dv=Math.abs(clip.m01())*dx+Math.abs(clip.m11())*dy+Math.abs(clip.m21())*dz+.001;
        int i0=Math.max(0,grid((u-du)/(u-du<0?near:back)-.00025));
        int i1=Math.min(SIDE-1,grid((u+du)/(u+du>0?near:back)+.00025));
        int j0=Math.max(0,grid((v-dv)/(v-dv<0?near:back)-.00025));
        int j1=Math.min(SIDE-1,grid((v+dv)/(v+dv>0?near:back)+.00025));
        if(i0>i1 || j0>j1)return false;
        int mask=(ALL<<i0)&((1<<(i1+1))-1);
        for(int j=j0;j<=j1;j++){
            if((closed[j]&mask)!=mask)return false;
            if(near<=far)for(int i=i0;i<=i1;i++)if(near<=depth[j*SIDE+i])return false;
        }
        rejected++;
        return true;
    }
    private static int grid(double x){return (int)Math.floor((x+1)*(SIDE*.5));}
}
