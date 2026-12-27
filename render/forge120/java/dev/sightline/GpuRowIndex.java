package dev.sightline;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL45.*;

/** Opt-in, per-program Colorwheel source-row indirection. No readback of the visible list. */
public final class GpuRowIndex {
    public static final boolean ENABLED=Boolean.getBoolean("sightline.rowIndex");
    private static final int MAX_MESHES=8, HEADER=MAX_MESHES*5;
    private static final String BLOCK="SightlineOrderedRows", SWITCH="sightlineUseRows";
    private static final Pattern VERSION=Pattern.compile("(?m)^\\s*#version\\s+(\\d+)[^\\r\\n]*");
    private static final Pattern READ=Pattern.compile("\\b_flw_unpackInstance\\s*\\(\\s*_flw_baseInstance\\s*\\+\\s*gl_InstanceID\\s*\\)");
    private static final Pattern BASE=Pattern.compile("\\buniform\\s+int\\s+_flw_baseInstance\\s*(?:=\\s*0\\s*)?;");
    private static final String ACCESS="""
            
            layout(std430) readonly buffer SightlineOrderedRows { uint sightlineRows[]; };
            uniform bool sightlineUseRows;
            int sightlineSourceIndex(int base, int instanceID) {
                if (!sightlineUseRows || base!=0) return base+instanceID;
                return int(sightlineRows[40u+uint(instanceID)]);
            }
            """;
    private static final String EMIT="""
            #version 430 core
            layout(local_size_x=128) in;
            layout(std430,binding=3) readonly buffer Visibility { uint words[]; };
            layout(std430,binding=7) writeonly buffer OrderedRows { uint rows[]; };
            layout(location=0) uniform uint rowCount;
            layout(location=1) uniform uint meshCount;
            shared uint partial[32];
            shared uint bias[4];
            void main() {
                uint lane=gl_LocalInvocationID.x, i=gl_GlobalInvocationID.x, group=gl_WorkGroupID.x;
                if (lane<32u) partial[lane]=lane<group ? words[128u+lane] : 0u;
                barrier();
                if (lane<4u) {
                    uint n=lane*8u;
                    bias[lane]=partial[n]+partial[n+1u]+partial[n+2u]+partial[n+3u]
                              +partial[n+4u]+partial[n+5u]+partial[n+6u]+partial[n+7u];
                }
                barrier();
                if (i>=rowCount) return;
                uint mask=words[i>>5u], bit=1u<<(i&31u);
                bool visible=(mask&bit)!=0u;
                if (!visible && i+1u!=rowCount) return;
                uint rank=bias[0]+bias[1]+bias[2]+bias[3]+uint(bitCount(mask&(bit-1u)));
                uint start=group*4u;
                if (lane>=32u) rank+=uint(bitCount(words[start]));
                if (lane>=64u) rank+=uint(bitCount(words[start+1u]));
                if (lane>=96u) rank+=uint(bitCount(words[start+2u]));
                if (i+1u==rowCount) {
                    uint count=rank+(visible?1u:0u);
                    for (uint m=0u;m<meshCount;m++) rows[5u*m+1u]=count;
                }
                if (visible) rows[40u+rank]=i;
            }
            """;
    private static int emit,orders,linked;
    private static long patched,verified,dispatches,shared,draws,reused,rejected,misses;
    private static boolean failed;
    private static String status=ENABLED?"waiting":"off";
    public record Link(int program,int slot,int toggle,int base) {}
    private static Link current;
    private GpuRowIndex() {}

    private static boolean supported() {
        var caps=GL.getCapabilities();
        return !failed && (caps.OpenGL43 || (caps.GL_ARB_shader_storage_buffer_object
                && caps.GL_ARB_program_interface_query)) && caps.glShaderStorageBlockBinding!=0
                && caps.glGetProgramResourceiv!=0 && caps.glGetProgramResourceIndex!=0
                && caps.glGetProgramInterfaceiv!=0 && caps.glNamedBufferSubData!=0
                && glGetInteger(GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS)>0;
    }

    // Require the exact postprocessed Colorwheel read, including its base
    // uniform. Do not alter other uses of gl_InstanceID or debug identifiers.
    static String candidate(String source) {
        Matcher read=READ.matcher(source),base=BASE.matcher(source),version=VERSION.matcher(source);
        if (!read.find() || !base.find() || !version.find() || source.contains(BLOCK)
                || source.contains(SWITCH) || source.contains("sightlineSourceIndex")) return source;
        int location=base.end(),a=read.start(),b=read.end();
        if (location>=a || read.find() || base.find()) return source;
        String transformed=source.substring(0,location)+ACCESS+source.substring(location,a)
                +"_flw_unpackInstance(sightlineSourceIndex(_flw_baseInstance, gl_InstanceID))"+source.substring(b);
        if (Integer.parseInt(version.group(1))<430) {
            int p=version.end();
            transformed=transformed.substring(0,p)+"\n#extension GL_ARB_shader_storage_buffer_object : require\n"
                    +transformed.substring(p);
        }
        return transformed;
    }

    public static String patch(String source) {
        if (!ENABLED || source==null || failed) return source;
        try {
            String changed=candidate(source);
            if (changed==source || !supported()) {rejected++;return source;}
            int shader=glCreateShader(GL_VERTEX_SHADER);
            if (shader==0) return source;
            try {
                glShaderSource(shader,changed);
                glCompileShader(shader);
                if (glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE) {
                    rejected++;status="vertex-rejected";return source;
                }
                patched++;status="patched";
                return changed;
            } finally { glDeleteShader(shader); }
        } catch (RuntimeException | LinkageError incompatible) {
            rejected++;
            return source;
        }
    }

    public static Link verify(int program,int base) {
        if (!ENABLED || program<=0 || base<0 || failed) return null;
        try {
            if (!supported() || glGetProgrami(program,GL_LINK_STATUS)==GL_FALSE) return null;
            int toggle=glGetUniformLocation(program,SWITCH);
            if (toggle<0 || glGetUniformLocation(program,"_flw_baseInstance")!=base) return null;
            int index=glGetProgramResourceIndex(program,GL_SHADER_STORAGE_BLOCK,BLOCK);
            if (index==GL_INVALID_INDEX) return null;
            int total=glGetProgramInterfacei(program,GL_SHADER_STORAGE_BLOCK,GL_ACTIVE_RESOURCES);
            int limit=glGetInteger(GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS);
            boolean[] used=new boolean[limit];
            int[] binding={GL_BUFFER_BINDING},value=new int[1];
            for (int block=0;block<total;block++) {
                if (block==index) continue;
                glGetProgramResourceiv(program,GL_SHADER_STORAGE_BLOCK,block,binding,(int[])null,value);
                if (value[0]<0 || value[0]>=limit) return null;
                used[value[0]]=true;
            }
            for (int slot=limit-1;slot>=0;slot--) {
                if (used[slot]) continue;
                glShaderStorageBlockBinding(program,index,slot);
                glGetProgramResourceiv(program,GL_SHADER_STORAGE_BLOCK,index,binding,(int[])null,value);
                if (value[0]!=slot) return null;
                linked++;verified++;status="linked";
                return new Link(program,slot,toggle,base);
            }
        } catch (RuntimeException | LinkageError incompatible) { rejected++; }
        return null;
    }
    public static void bind(Link link) { current=link; }
    public static void release(Link link) {
        if (link==null) return;
        if (link==current) current=null;
        if (linked>0) linked--;
    }
    static boolean ready() {
        if (!ENABLED || failed || linked==0) return false;
        if (emit!=0) return true;
        try {
            emit=GpuOwnerKernel.compile(EMIT);
            return true;
        } catch (RuntimeException | LinkageError error) {
            disable(error);
            return false;
        }
    }
    static void disable(Throwable error) {
        failed=true;status="fallback";
        System.getLogger("Sightline").log(System.Logger.Level.WARNING,
                "Row indexing unavailable. Using the original instance gather.",error);
    }

    /** One buffer per immutable table, holding up to eight immutable mesh
     * headers and one ordered, densely packed list of source row indices. */
    static final class Order {
        private final int[] headers=new int[HEADER];
        private int size,buffer;
        long pass;
        int register(int count,int indices,int first,int baseVertex) {
            if (!ready() || count<1 || count>4096 || indices<=0 || first<0 || baseVertex<0) return -1;
            for (int i=0;i<size;i++) {
                int a=i*5;
                if (headers[a]==indices && headers[a+2]==first && headers[a+3]==baseVertex) return i;
            }
            if (size>=MAX_MESHES) return -1;
            if (buffer==0) {
                buffer=glCreateBuffers();
                if (buffer==0) return -1;
                glNamedBufferData(buffer,4L*(HEADER+count),GL_DYNAMIC_COPY);
                orders++;
            }
            int n=size*5;
            headers[n]=indices;headers[n+2]=first;headers[n+3]=baseVertex;
            glNamedBufferSubData(buffer,20L*size,new int[]{indices,0,first,baseVertex,0});
            return size++;
        }
        void dispatch(long generation,int mask,int count) {
            if (generation==pass) {shared++;return;}
            glUseProgram(emit);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,3,mask);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,buffer);
            glUniform1ui(0,count);
            glUniform1ui(1,size);
            glDispatchCompute((count+127)>>>7,1,1);
            pass=generation;
            dispatches++;status="active";
        }
        boolean draw(int mesh,long expected,boolean reuse) {
            Link link=current;
            if (failed || link==null || mesh<0 || mesh>=size || pass!=expected || pass==0
                    || glGetInteger(GL_CURRENT_PROGRAM)!=link.program
                    || glGetUniformi(link.program,link.base)!=0 || glGetUniformi(link.program,link.toggle)!=0) {
                misses++;return false;
            }
            int previous=glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING);
            int generic=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
            int slot=link.slot;
            int old=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,slot);
            long offset=old==0?0:glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START,slot);
            long length=old==0?0:glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE,slot);
            try {
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER,slot,buffer);
                glBindBuffer(GL_DRAW_INDIRECT_BUFFER,buffer);
                glUniform1i(link.toggle,1);
                glDrawElementsIndirect(GL_TRIANGLES,GL_UNSIGNED_INT,20L*mesh);
                draws++;if (reuse) reused++;
                return true;
            } finally {
                glUniform1i(link.toggle,0);
                glBindBuffer(GL_DRAW_INDIRECT_BUFFER,previous);
                if (old!=0 && length>0) glBindBufferRange(GL_SHADER_STORAGE_BUFFER,slot,old,offset,length);
                else glBindBufferBase(GL_SHADER_STORAGE_BUFFER,slot,old);
                glBindBuffer(GL_SHADER_STORAGE_BUFFER,generic);
            }
        }
        void close() {
            if (buffer==0) return;
            glDeleteBuffers(buffer);buffer=0;size=0;pass=0;
            if (--orders==0 && emit!=0) {glDeleteProgram(emit);emit=0;}
        }
    }

    static String diagnostics() {
        return " rowIndex="+status+" rowPatches="+patched+" rowVerified="+verified+" rowRejected="+rejected
                +" rowDispatches="+dispatches+" rowShared="+shared+" rowDraws="+draws
                +" rowReuse="+reused+" rowFallback="+misses;
    }
}
