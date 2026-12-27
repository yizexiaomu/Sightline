package dev.sightline;

import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL45.*;

/**
 * Stable parallel stream compaction. The input is a bit per source row from the owner visibility
 * pass. Each surviving row has a unique destination equal to its rank in the bit set. The final
 * invocation emits a DrawElementsIndirect command, including when the last source row is hidden.
 * No atomics, prefix readback or race between workgroups. Each bitmap fits in 512 bytes.
 */
final class ColorwheelIndirect {
    private static final int BASE=5;
    private static final String COMPUTE="""
            #version 430 core
            layout(local_size_x=128) in;
            layout(std430,binding=5) readonly buffer Source { uvec4 src[]; };
            layout(std430,binding=6) writeonly buffer OutputRows { uvec4 dst[]; };
            layout(std430,binding=7) buffer Command { uint plan[]; };
            void main() {
                uint i=gl_GlobalInvocationID.x;
                uint n=plan[5];
                if (i>=n) return;
                uint w=i>>5u;
                uint bit=1u<<(i&31u);
                uint bits=plan[10u+w];
                bool keep=(bits&bit)!=0u;
                if (!keep && i+1u!=n) return;
                uint rank=uint(bitCount(bits&(bit-1u)));
                for (uint j=0u; j<w; ++j) rank+=uint(bitCount(plan[10u+j]));
                if (i+1u==n) {
                    plan[0]=plan[7];
                    plan[1]=rank+(keep?1u:0u);
                    plan[2]=plan[8];
                    plan[3]=plan[9];
                    plan[4]=0u;
                }
                if (!keep) return;
                uint stride=plan[6];
                for (uint j=0u; j<stride; ++j) dst[rank*stride+j]=src[i*stride+j];
            }
            """;

    private static int program, clients;
    private static boolean unsupported;
    private static String status="idle";
    private static long draws, dispatches, rows, uploaded;
    private static final int[] bound=new int[3];
    private static final long[] offsets=new long[3], sizes=new long[3];
    private int plan;

    static String diagnostics() {
        return " gpuPacks="+dispatches+" gpuDraws="+draws+" gpuPackedRows="+rows
                +" gpuMaskBytes="+uploaded+" gpuPackStatus="+status;
    }

    static boolean available() { return !unsupported; }

    private static void disable(String why) {
        unsupported=true;
        status=why;
        if (clients==0 && program!=0) {
            glDeleteProgram(program);
            program=0;
        }
    }

    static boolean initialize() {
        if (unsupported) return false;
        if (program!=0) return true;
        var caps=GL.getCapabilities();
        boolean arb=caps.GL_ARB_compute_shader && caps.GL_ARB_shader_storage_buffer_object &&
                caps.GL_ARB_direct_state_access && caps.GL_ARB_draw_indirect && caps.GL_ARB_shader_image_load_store;
        if ((!caps.OpenGL45 && !arb) || caps.glDispatchCompute==0L || caps.glMemoryBarrier==0L
                || caps.glDrawElementsIndirect==0L || caps.glNamedBufferData==0L || caps.glCreateBuffers==0L
                || caps.glCopyNamedBufferSubData==0L || glGetInteger(GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS)<BASE+3
                || glGetInteger(GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS)<3) {
            disable("unsupported");
            return false;
        }
        int shader=glCreateShader(GL_COMPUTE_SHADER);
        try {
            glShaderSource(shader,COMPUTE);
            glCompileShader(shader);
            if (glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE) throw new IllegalStateException(glGetShaderInfoLog(shader));
            program=glCreateProgram();
            glAttachShader(program,shader);
            glLinkProgram(program);
            if (glGetProgrami(program,GL_LINK_STATUS)==GL_FALSE) throw new IllegalStateException(glGetProgramInfoLog(program));
            glDetachShader(program,shader);
            status="ready";
            return true;
        } catch (RuntimeException | LinkageError error) {
            disable("compile-fallback");
            System.getLogger("Sightline").log(System.Logger.Level.WARNING,
                    "Colorwheel compute compaction unavailable. Using ordered copies.",error);
            return false;
        } finally {
            glDeleteShader(shader);
        }
    }

    /** Source and destination must be different allocations. All indexed GL bindings are borrowed. */
    boolean gather(int original,int output,int stride,ColorwheelMask mask,int indices,int first,int baseVertex) {
        if (original==output || indices<=0 || first<0 || baseVertex<0 || !initialize()) return false;
        if (plan==0) {
            plan=glCreateBuffers();
            if (plan==0) { disable("buffer-fallback"); return false; }
            clients++;
        }
        int[] data=mask.data;
        data[6]=stride>>>4;
        data[7]=indices;
        data[8]=first;
        data[9]=baseVertex;
        // Orphan the tiny command/bitmap, so pending indirect draws keep their old allocation.
        glNamedBufferData(plan,data,GL_STREAM_DRAW);
        int old=glGetInteger(GL_CURRENT_PROGRAM);
        int generic=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        for (int i=0;i<3;i++) {
            bound[i]=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,BASE+i);
            if (bound[i]!=0) {
                offsets[i]=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START,BASE+i);
                sizes[i]=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE,BASE+i);
            }
        }
        try {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,BASE,original);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,BASE+1,output);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,BASE+2,plan);
            glUseProgram(program);
            glDispatchCompute((data[5]+127)>>>7,1,1);
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT
                    | GL_BUFFER_UPDATE_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
            dispatches++;
            uploaded+=4L*(data.length-ColorwheelMask.HEADER);
            rows+=mask.visible;
            status="active";
            return true;
        } finally {
            glUseProgram(old);
            for (int i=0;i<3;i++) {
                if (bound[i]!=0 && sizes[i]>0)
                    glBindBufferRange(GL_SHADER_STORAGE_BUFFER,BASE+i,bound[i],offsets[i],sizes[i]);
                else glBindBufferBase(GL_SHADER_STORAGE_BUFFER,BASE+i,bound[i]);
            }
            glBindBuffer(GL_SHADER_STORAGE_BUFFER,generic);
        }
    }

    void draw() {
        int old=glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING);
        try {
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,plan);
            glDrawElementsIndirect(GL_TRIANGLES,GL_UNSIGNED_INT,0L);
            draws++;
        } finally {
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,old);
        }
    }

    void close() {
        if (plan!=0) {
            glDeleteBuffers(plan);
            plan=0;
            if (--clients==0 && program!=0) {
                glDeleteProgram(program);
                program=0;
            }
        }
    }
}
