package dev.sightline;

/** Orthographic sun projection. Translation cancels when comparing two world-space points. */
final class WallCasterPlane {
    private double ux,uy,uz,vx,vy,vz,rx,ry,rz,limitSq;

    boolean set(double ax,double ay,double az,double bx,double by,double bz,
                double x0,double y0,double z0,double x1,double y1,double z1) {
        limitSq=Double.POSITIVE_INFINITY;
        double uu=ax*ax+ay*ay+az*az, vv=bx*bx+by*by+bz*bz, uv=ax*bx+ay*by+az*bz;
        if (!(Math.abs(uu-1)<0.0001 && Math.abs(vv-1)<0.0001 && Math.abs(uv)<0.0001
                && x0<x1 && y0<y1 && z0<z1)) return false;
        double dx=(x1-x0)*0.5,dy=(y1-y0)*0.5,dz=(z1-z0)*0.5;
        double radius=Math.sqrt(dx*dx+dy*dy+dz*dz);
        if (!Double.isFinite(radius)) return false;
        rx=x0+dx; ry=y0+dy; rz=z0+dz;
        ux=ax; uy=ay; uz=az; vx=bx; vy=by; vz=bz;
        // The entire receiver volume, either half of an open double chest, and a
        // four-block soft-shadow guard. Round up for the float light basis.
        double padded=(radius+2.5+4.0)*1.001;
        limitSq=padded*padded;
        return true;
    }

    /** Record the minimum projection margin for a complete set of excluded
     * casters. For any point d, |(P'-P)d| <= ||P'-P||F |d|. A slowly moving
     * sun therefore only invalidates sections that could cross the guard. */
    static final class Certificate {
        private double a,b,c,d,e,f,cx,cy,cz,radius,tolerance;
        void begin(WallCasterPlane p) {
            a=p.ux;b=p.uy;c=p.uz;d=p.vx;e=p.vy;f=p.vz;
            cx=p.rx;cy=p.ry;cz=p.rz;
            radius=Math.sqrt(p.limitSq);
            tolerance=Double.POSITIVE_INFINITY;
        }
        void add(double x,double y,double z) {
            double dx=x-cx,dy=y-cy,dz=z-cz;
            double u=a*dx+b*dy+c*dz,v=d*dx+e*dy+f*dz;
            double remaining=Math.sqrt(u*u+v*v)-radius-1e-6;
            double length=Math.sqrt(dx*dx+dy*dy+dz*dz);
            tolerance=Math.min(tolerance,remaining/Math.max(1.0,length));
        }
        private static double sq(double v) { return v*v; }
        boolean covers(WallCasterPlane p) {
            if (!(tolerance>0 && Double.isFinite(tolerance) && cx==p.rx && cy==p.ry && cz==p.rz
                    && Math.sqrt(p.limitSq)<=radius)) return false;
            return sq(a-p.ux)+sq(b-p.uy)+sq(c-p.uz)+sq(d-p.vx)+sq(e-p.vy)+sq(f-p.vz)
                    < tolerance*tolerance;
        }
    }

    boolean separated(double x,double y,double z) {
        double dx=x-rx,dy=y-ry,dz=z-rz;
        double u=ux*dx+uy*dy+uz*dz, v=vx*dx+vy*dy+vz*dz;
        double distSq=u*u+v*v;
        return Double.isFinite(distSq) && distSq>limitSq;
    }
}
