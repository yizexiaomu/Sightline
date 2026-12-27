package dev.sightline;

import java.util.Arrays;
import java.util.ArrayList;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL45.*;

/**
 * One instancer owns one immutable, layout-ordered table of world bounds.
 * The first dispatch produces 128 visibility bits per group. The second
 * uses their ranks for a stable gather and writes a five-word indexed draw.
 * Rendering never queries the survivor count or maps the visibility mask.
 */
final class GpuOwnerKernel {
    private static final int BASE=3, SLOTS=5;
    private static final String COMMON="""
            #version 430 core
            layout(local_size_x=128) in;
            layout(location=0) uniform uvec4 drawArgs;
            layout(location=1) uniform uint units;
            """;
    private static final String TEST=COMMON+"""
            layout(std430,binding=7) buffer Visibility { uint words[]; };
            struct Owner { vec4 center; vec4 lo; vec4 hi; };
            layout(std430,binding=3) readonly buffer Owners { Owner owner[]; };
            layout(std430,binding=4) readonly buffer Grid { float depth[]; };
            layout(location=2) uniform mat4 currentClip;
            layout(location=6) uniform mat4 captureClip;
            layout(location=10) uniform dvec4 cameraRange;
            layout(location=11) uniform ivec3 screen;
            layout(location=12) uniform uint depthTag;
            shared uint bits[4];
            bool depthVisible(vec3 low,vec3 high) {
                vec3 a=vec3(1.), b=vec3(-1.);
                for (uint j=0u;j<8u;j++) {
                    vec3 p=mix(low,high,notEqual(uvec3(j)&uvec3(1,2,4),uvec3(0)));
                    vec4 clip=captureClip*vec4(p,1.);
                    if (!(clip.w>0.01) || !(abs(clip.z)<clip.w)) return true;
                    vec3 q=clip.xyz/clip.w;
                    a=min(a,q); b=max(b,q);
                }
                if (any(greaterThanEqual(a.xy,b.xy))) return true;
                int guard=screen.z!=0 ? 6 : 4;
                ivec2 start=ivec2((a.xy+1.)*(.5*vec2(screen.xy)))-guard;
                ivec2 end=ivec2((b.xy+1.)*(.5*vec2(screen.xy)))+guard;
                if (screen.z!=0 && (any(lessThan(start,ivec2(0))) ||
                        any(greaterThanEqual(end,screen.xy)))) return true;
                start=max(start,ivec2(0))/8; end=min(end,screen.xy-1)/8;
                if ((end.x-start.x+1)*(end.y-start.y+1)>8192) return true;
                float limit=(a.z+1.)*.5-.000009;
                int columns=(screen.x+7)/8;
                // Quickly reject windows over sky or other discontinuities.
                int center=((start.y+end.y)/2)*columns+(start.x+end.x)/2;
                if (!(depth[center]<limit)) return true;
                int rows=(screen.y+7)/8, wide=(columns+3)/4;
                if ((end.x-start.x+1)*(end.y-start.y+1)>=64 &&
                        depth.length()>=columns*rows+wide*((rows+3)/4)) {
                    // A coarser proof may only hide a row if every overlapping
                    // 32x32 cell passes. An inconclusive edge needs finer tiles.
                    bool full=true;
                    for (int y=start.y/4;y<=end.y/4 && full;y++) {
                        int offset=columns*rows+y*wide;
                        for (int x=start.x/4;x<=end.x/4;x++) {
                            float d=depth[offset+x];
                            if (!(d>0. && d<limit)) {full=false;break;}
                        }
                    }
                    if (full) return false;
                }
                for (int y=start.y;y<=end.y;y++) {
                    int last=y*columns+end.x;
                    for (int q=y*columns+start.x;q<=last;q++) {
                        float d=depth[q];
                        if (!(d>0. && d<limit)) return true;
                    }
                }
                return false;
            }
            bool keepRow(uint row) {
                Owner o=owner[row];
                dvec3 delta=dvec3(o.center.xyz)-cameraRange.xyz;
                if (cameraRange.w>0. && dot(delta,delta)>cameraRange.w) return false;
                // World coordinates were shifted by the integer render origin.
                // Expand outwards to cover conversion and matrix roundoff.
                vec3 low=vec3(dvec3(o.lo.xyz)-cameraRange.xyz)-vec3(0.002);
                vec3 high=vec3(dvec3(o.hi.xyz)-cameraRange.xyz)+vec3(0.002);
                vec4 c=currentClip*vec4((high+low)*0.5,1.);
                vec3 r=(high-low)*0.5;
                vec4 e=abs(currentClip[0])*r.x+abs(currentClip[1])*r.y+abs(currentClip[2])*r.z;
                if (any(greaterThan(abs(c.xyz)-e.xyz,vec3(c.w+e.w+0.0001)))) return false;
                // Translation or an abrupt turn invalidates the old depth.
                // Continue with only this frame's camera, never sample stale tiles.
                if (screen.z<0) return true;
                if (all(lessThanEqual(low,vec3(.1))) && all(greaterThanEqual(high,vec3(-.1)))) return true;
                // Only the previous-pose depth test can be memoized. The
                // exact range and the current frustum above always run, so a
                // row entering the new view cannot inherit an old rejection.
                if (depthTag==0u) return depthVisible(low,high);
                uint record=words[160u+row];
                if ((record>>1u)==depthTag) return (record&1u)!=0u;
                bool visible=depthVisible(low,high);
                words[160u+row]=(depthTag<<1u)|(visible?1u:0u);
                return visible;
            }
            void main() {
                uint lane=gl_LocalInvocationID.x, i=gl_GlobalInvocationID.x;
                if (lane<4u) bits[lane]=0u;
                barrier();
                if (i<drawArgs.w && keepRow(i)) atomicOr(bits[lane>>5u],1u<<(lane&31u));
                barrier();
                if (lane<4u) words[gl_WorkGroupID.x*4u+lane]=bits[lane];
                if (lane==0u) words[128u+gl_WorkGroupID.x]=uint(bitCount(bits[0])+bitCount(bits[1])
                        +bitCount(bits[2])+bitCount(bits[3]));
            }
            """;
    private static final String EMIT=COMMON+"""
            layout(std430,binding=5) readonly buffer Source { uvec4 src[]; };
            layout(std430,binding=6) writeonly buffer Destination { uvec4 outRows[]; };
            layout(std430,binding=3) readonly buffer Visibility { uint words[]; };
            layout(std430,binding=7) writeonly buffer Command { uint plan[]; };
            shared uint partial[32];
            shared uint bias[4];
            void main() {
                uint lane=gl_LocalInvocationID.x, i=gl_GlobalInvocationID.x;
                uint group=gl_WorkGroupID.x;
                // The table is capped at 32 groups. One warp fetches preceding
                // group totals. Four lanes then reduce them in parallel.
                if (lane<32u) partial[lane]=lane<group ? words[128u+lane] : 0u;
                barrier();
                if (lane<4u) {
                    uint n=lane*8u;
                    bias[lane]=partial[n]+partial[n+1u]+partial[n+2u]+partial[n+3u]
                              +partial[n+4u]+partial[n+5u]+partial[n+6u]+partial[n+7u];
                }
                barrier();
                if (i>=drawArgs.w) return;
                uint word=i>>5u, bit=1u<<(i&31u), mask=words[word];
                bool keep=(bit&mask)!=0u;
                if (!keep && i+1u!=drawArgs.w) return;
                uint rank=bias[0]+bias[1]+bias[2]+bias[3]+uint(bitCount(mask&(bit-1u)));
                uint start=group*4u;
                if (lane>=32u) rank+=uint(bitCount(words[start]));
                if (lane>=64u) rank+=uint(bitCount(words[start+1u]));
                if (lane>=96u) rank+=uint(bitCount(words[start+2u]));
                if (i+1u==drawArgs.w) {
                    plan[0]=drawArgs.x; plan[1]=rank+(keep?1u:0u);
                    plan[2]=drawArgs.y; plan[3]=drawArgs.z; plan[4]=0u;
                }
                if (!keep) return;
                for (uint t=0u;t<units;t++) outRows[rank*units+t]=src[i*units+t];
            }
            """;
    private static int test,emit,clients;
    private static boolean unsupported;
    private static String state="idle";
    private static long dispatched,draws,rows,reused,uploads,frustum;
    private static final int[] old=new int[SLOTS];
    private static final long[] offsets=new long[SLOTS],lengths=new long[SLOTS];
    private static final float[] matrix=new float[16];
    // Tables are immutable and only interned at layout changes. This permits
    // chest base, lid and latch to share the mask only if their exact owner
    // order and bounds agree. No world objects live in this pool.
    private static final ArrayList<Table> tables=new ArrayList<>();
    private static long sequence,batches,tests,shared,memoPasses;
    private static final class Table {
        final float[] data;
        final int hash,owners,mask;
        long tested,accepted=-1;
        GpuRowIndex.Order order;
        int refs,tag,priorDepth;
        boolean priorHistory;
        double x,y,z;
        int tag(int depth,long revision,boolean history,double eyeX,double eyeY,double eyeZ) {
            if (depth==0 || revision<0) return 0;
            if (tag!=0 && accepted==revision && priorDepth==depth && priorHistory==history
                    && x==eyeX && y==eyeY && z==eyeZ) {
                memoPasses++;
                return tag;
            }
            if (tag==Integer.MAX_VALUE) {
                glNamedBufferData(mask,new int[160+data.length/12],GL_DYNAMIC_COPY);
                tag=0;
            }
            accepted=revision;priorDepth=depth;priorHistory=history;
            x=eyeX;y=eyeY;z=eyeZ;
            return ++tag;
        }
        Table(float[] data,int hash,int owners,int mask) {
            this.data=data;this.hash=hash;this.owners=owners;this.mask=mask;
        }
        void release() {
            if (--refs>0) return;
            tables.remove(this);
            if (order!=null) order.close();
            glDeleteBuffers(owners);
            glDeleteBuffers(mask);
        }
    }
    private Table table;
    private int plan,source,dest,units,count,indices,first,baseVertex;
    private boolean queued,indexed;
    private int meshSlot=-1;
    private long issued;
    private static final Batch single=new Batch();
    static int compile(String source) {
        int shader=glCreateShader(GL_COMPUTE_SHADER);
        try {
            glShaderSource(shader,source);
            glCompileShader(shader);
            if (glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE)
                throw new IllegalStateException(glGetShaderInfoLog(shader));
            int result=glCreateProgram();
            glAttachShader(result,shader);
            glLinkProgram(result);
            if (glGetProgrami(result,GL_LINK_STATUS)==GL_FALSE) {
                String log=glGetProgramInfoLog(result);
                glDeleteProgram(result);
                throw new IllegalStateException(log);
            }
            glDetachShader(result,shader);
            return result;
        } finally { glDeleteShader(shader); }
    }
    static boolean available() { return !unsupported; }
    static boolean initialize() {
        if (unsupported) return false;
        if (test!=0 && emit!=0) return true;
        var caps=GL.getCapabilities();
        if ((!caps.OpenGL45 && !(caps.GL_ARB_compute_shader && caps.GL_ARB_direct_state_access
                && caps.GL_ARB_shader_storage_buffer_object && caps.GL_ARB_draw_indirect
                && caps.GL_ARB_gpu_shader_fp64 && caps.GL_ARB_explicit_uniform_location))
                || caps.glUniform4d==0L || caps.glDispatchCompute==0L || caps.glDrawElementsIndirect==0L
                || caps.glCreateBuffers==0L || caps.glMemoryBarrier==0L || caps.glNamedBufferData==0L
                || glGetInteger(GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS)<8
                || glGetInteger(GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS)<4) {
            unsupported=true;state="unsupported";
            return false;
        }
        try {
            test=compile(TEST); emit=compile(EMIT);
            state="ready";
            return true;
        } catch (RuntimeException | LinkageError e) {
            if (test!=0) glDeleteProgram(test);
            if (emit!=0) glDeleteProgram(emit);
            test=emit=0;
            unsupported=true;state="compile-fallback";
            System.getLogger("Sightline").log(System.Logger.Level.WARNING,
                    "Owner compaction unavailable. Retaining normal visibility checks.",e);
            return false;
        }
    }
    static String diagnostics() {
        return " gpuOwnerStatus="+state+" gpuOwnerDispatch="+dispatched+" gpuOwnerDraws="+draws
                +" gpuOwnerRows="+rows+" gpuOwnerReuse="+reused+" gpuOwnerUploads="+uploads+" gpuOwnerFrustum="+frustum
                +" gpuOwnerBatches="+batches+" gpuOwnerTests="+tests+" gpuOwnerShared="+shared+" gpuOwnerMemoPasses="+memoPasses+GpuRowIndex.diagnostics();
    }
    boolean upload(float[] data) {
        if (data.length==0 || data.length%12!=0 || data.length>4096*12 || !initialize()) return false;
        if (queued) return false;
        int hash=Arrays.hashCode(data);
        Table next=null;
        for (int i=0;i<tables.size();i++) {
            Table other=tables.get(i);
            if (hash==other.hash && Arrays.equals(data,other.data)) { next=other;break; }
        }
        if (next==null) {
            int owners=glCreateBuffers(),mask=glCreateBuffers();
            if (owners==0 || mask==0) {
                if (owners!=0) glDeleteBuffers(owners);
                if (mask!=0) glDeleteBuffers(mask);
                return false;
            }
            glNamedBufferData(owners,data,GL_STATIC_DRAW);
            glNamedBufferData(mask,new int[160+data.length/12],GL_DYNAMIC_COPY);
            next=new Table(data,hash,owners,mask);
            tables.add(next);
            uploads++;
        }
        next.refs++;
        if (plan==0) {
            plan=glCreateBuffers();
            if (plan==0) {next.release();return false;}
            glNamedBufferData(plan,20L,GL_DYNAMIC_COPY);
            clients++;
        }
        if (table!=null) table.release();
        table=next;
        return true;
    }
    boolean queueRows(Batch batch,int count,int indices,int first,int baseVertex) {
        if (!GpuRowIndex.ENABLED || queued || table==null || table.data.length!=count*12 || !GpuRowIndex.ready()) return false;
        try {
            if (table.order==null) table.order=new GpuRowIndex.Order();
            meshSlot=table.order.register(count,indices,first,baseVertex);
            if (meshSlot<0) return false;
        } catch (RuntimeException | LinkageError error) {
            GpuRowIndex.disable(error);
            return false;
        }
        this.count=count;
        indexed=true;queued=true;issued=0;
        batch.jobs.add(this);
        return true;
    }
    boolean drawRows(boolean reuse) {
        if (!indexed || table==null || table.order==null || !table.order.draw(meshSlot,issued,reuse)) return false;
        draws++;if (reuse) reused++;
        return true;
    }
    boolean queue(Batch batch,int original,int output,int stride,int count,int indices,int first,int baseVertex) {
        if (queued || table==null || original==output || table.data.length!=count*12) return false;
        indexed=false;
        this.source=original;this.dest=output;this.units=stride>>>4;
        this.count=count;this.indices=indices;this.first=first;this.baseVertex=baseVertex;
        batch.jobs.add(this);
        queued=true;
        return true;
    }
    void gather(int original,int output,int stride,int count,int indices,int first,int baseVertex,
                int depth,int w,int h,boolean history,Matrix4fc current,Matrix4fc captured,
                double x,double y,double z,int distance) {
        if (!queue(single,original,output,stride,count,indices,first,baseVertex))
            throw new IllegalStateException("Invalid owner layout");
        single.run(depth,w,h,history,current,captured,x,y,z,distance,-1);
    }
    /** One transition into compute per draw list. Every producer runs before
     * any consumer. Only the two dependencies between phases need barriers. */
    static final class Batch {
        private final ArrayList<GpuOwnerKernel> jobs=new ArrayList<>(8);
        boolean empty() { return jobs.isEmpty(); }
        void run(int depth,int w,int h,boolean history,Matrix4fc current,Matrix4fc captured,
                 double x,double y,double z,int distance,long revision) {
            if (jobs.isEmpty()) return;
            long pass=++sequence;
            int program=glGetInteger(GL_CURRENT_PROGRAM),generic=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
            for (int n=0;n<SLOTS;n++) {
                int slot=BASE+n;
                old[n]=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,slot);
                if (old[n]!=0) {
                    offsets[n]=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START,slot);
                    lengths[n]=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE,slot);
                }
            }
            try {
                glUseProgram(test);
                glUniformMatrix4fv(2,false,current.get(matrix));
                glUniformMatrix4fv(6,false,captured.get(matrix));
                glUniform4d(10,x,y,z,(double)distance*distance);
                glUniform3i(11,w,h,depth==0 ? -1 : history?1:0);
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER,4,depth==0 ? jobs.get(0).table.owners : depth);
                for (int i=0;i<jobs.size();i++) {
                    GpuOwnerKernel job=jobs.get(i);
                    Table t=job.table;
                    if (t.tested==pass) { shared++;continue; }
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER,3,t.owners);
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,t.mask);
                    glUniform4ui(0,0,0,0,job.count);
                    glUniform1ui(12,t.tag(depth,revision,history,x,y,z));
                    glDispatchCompute((job.count+127)>>>7,1,1);
                    t.tested=pass;
                    tests++;
                }
                glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
                boolean gathering=false;
                for (int i=0;i<jobs.size();i++) {
                    GpuOwnerKernel job=jobs.get(i);
                    if (job.indexed) {
                        gathering=false;
                        try {
                            job.table.order.dispatch(pass,job.table.mask,job.count);
                            job.issued=pass;
                        } catch (RuntimeException | LinkageError error) {
                            GpuRowIndex.disable(error);
                        }
                        rows+=job.count;
                        continue;
                    }
                    if (!gathering) { glUseProgram(emit); gathering=true; }
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER,3,job.table.mask);
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER,5,job.source);
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER,6,job.dest);
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,job.plan);
                    glUniform4ui(0,job.indices,job.first,job.baseVertex,job.count);
                    glUniform1ui(1,job.units);
                    glDispatchCompute((job.count+127)>>>7,1,1);
                    rows+=job.count;
                }
                glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_COMMAND_BARRIER_BIT
                        | GL_SHADER_STORAGE_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT);
                if (depth==0) frustum+=jobs.size();
                dispatched+=jobs.size();
                batches++;
                state="active";
            } catch (RuntimeException | LinkageError unavailable) {
                state="dispatch-fallback";unsupported=true;
                System.getLogger("Sightline").log(System.Logger.Level.WARNING,
                        "Owner dispatch failed. Retaining CPU visibility checks.",unavailable);
            } finally {
                for (int i=0;i<jobs.size();i++) jobs.get(i).queued=false;
                jobs.clear();
                glUseProgram(program);
                for (int i=0;i<SLOTS;i++) {
                    if (old[i]!=0 && lengths[i]>0) glBindBufferRange(GL_SHADER_STORAGE_BUFFER,BASE+i,old[i],offsets[i],lengths[i]);
                    else glBindBufferBase(GL_SHADER_STORAGE_BUFFER,BASE+i,old[i]);
                }
                glBindBuffer(GL_SHADER_STORAGE_BUFFER,generic);
            }
        }
    }
    void draw(boolean reuse) {
        int before=glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING);
        try {
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,plan);
            glDrawElementsIndirect(GL_TRIANGLES,GL_UNSIGNED_INT,0L);
            draws++;
            if (reuse) reused++;
        } finally { glBindBuffer(GL_DRAW_INDIRECT_BUFFER,before); }
    }
    void close() {
        if (plan==0) return;
        table.release();table=null;
        glDeleteBuffers(plan);
        plan=0;
        if (--clients==0) {
            glDeleteProgram(test);glDeleteProgram(emit);
            test=emit=0;
        }
    }
}
