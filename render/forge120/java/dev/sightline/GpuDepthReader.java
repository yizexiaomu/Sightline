package dev.sightline;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL45.*;

/** Render-thread GPU reduction. One read-only persistent mapping and at most one outstanding fence. */
final class GpuDepthReader {
    private static final int SLOT = 6;
    private static final int MAP_FLAGS = GL_MAP_READ_BIT | GL_MAP_PERSISTENT_BIT | GL_MAP_COHERENT_BIT;
    private static final String COMPUTE = """
            #version 430 core
            #ifdef PYRAMID
            layout(local_size_x=16, local_size_y=16) in;
            shared float maximum[256];
            #else
            layout(local_size_x=4, local_size_y=4) in;
            shared float maximum[16];
            #endif
            layout(binding=0) uniform sampler2D mainDepth;
            layout(std430, binding=6) writeonly buffer CoarseDepth { float cells[]; };
            void main() {
                ivec2 dim = textureSize(mainDepth, 0);
                ivec2 p = ivec2(gl_GlobalInvocationID.xy) * 2;
                uint lane = (gl_LocalInvocationID.y&3u)*4u + (gl_LocalInvocationID.x&3u);
                uint base = ((gl_LocalInvocationID.y>>2u)*4u + (gl_LocalInvocationID.x>>2u))*16u;
                uint row = base+lane;
                float z = 1.0;
                if (all(lessThan(p + 1, dim))) {
                    vec4 a = vec4(texelFetch(mainDepth,p,0).r,
                                  texelFetch(mainDepth,p+ivec2(1,0),0).r,
                                  texelFetch(mainDepth,p+ivec2(0,1),0).r,
                                  texelFetch(mainDepth,p+ivec2(1,1),0).r);
                    // With the rotation bound in GpuDepthGrid, a point above
                    // 0.5 stays in front of the near clip plane after a turn.
                    // A tile containing even one closer sample is uncertain.
                    if (all(greaterThan(a,vec4(0.5))) && all(lessThan(a,vec4(1.0))))
                        z = max(max(a.x,a.y), max(a.z,a.w));
                }
                maximum[row] = z;
                for (uint n = 8u; n > 0u; n >>= 1u) {
                    barrier();
                    if (lane < n) maximum[row] = max(maximum[row], maximum[row+n]);
                }
                ivec2 dims=(dim+7)/8, tile=p/8;
                if (lane==0u && all(lessThan(tile,dims)))
                    cells[tile.y*dims.x+tile.x]=maximum[base];
                #ifdef PYRAMID
                // Sixteen adjacent 8x8 depths share one workgroup. Derive
                // their conservative 32x32 maximum without a second pass.
                barrier();
                if (gl_LocalInvocationIndex==0u) {
                    float farthest=maximum[0];
                    for (int k=16;k<256;k+=16) farthest=max(farthest,maximum[k]);
                    uint offset=uint(dims.x*dims.y);
                    cells[offset+gl_WorkGroupID.y*gl_NumWorkGroups.x+gl_WorkGroupID.x]=farthest;
                }
                #endif
            }
            """;
    private final int[] viewport = new int[4];
    private final float[] depthRange = new float[2];
    private int program,deviceProgram,sampler,buffer,capacity;
    // The accepted GPU depth remains unchanged while a later capture is in flight.
    // CPU consumers request a mirror for the next capture; the draw path itself
    // never needs to map an owner result or an indirect command.
    private int gpuFront,gpuBack,frontBytes,backBytes;
    private boolean resident,pendingGpu,pendingCpu,cpuReady,frontReady,wantCpu=true;
    private long deviceCaptures, deviceOnly, cpuBytes;
    void resident(boolean enabled) { resident=enabled; }
    int acceptedBuffer() { return frontReady ? gpuFront : 0; }
    boolean requestCpu() { wantCpu=true; return cpuReady; }
    String diagnostics() {
        return " gpuDeviceDepth="+deviceCaptures+" gpuDeviceOnly="+deviceOnly+" depthCpuBytes="+cpuBytes;
    }
    private ByteBuffer mapping;
    private FloatBuffer floats;
    private long fence;
    private boolean unsupported;
    String status = "idle";
    int width, height;

    boolean pending() { return fence != 0; }

    private boolean initialize() {
        if (unsupported) return false;
        if (program != 0) return true;
        var caps=GL.getCapabilities();
        // Forge requests a 3.2 core context. A recent NVIDIA driver can expose
        // all needed functions there through ARB extensions.
        boolean equivalent=caps.GL_ARB_direct_state_access && caps.GL_ARB_compute_shader
                && caps.GL_ARB_shader_storage_buffer_object && caps.GL_ARB_shader_image_load_store
                && caps.GL_ARB_buffer_storage && caps.GL_ARB_sampler_objects
                && caps.GL_ARB_stencil_texturing && caps.GL_ARB_clip_control;
        if ((!caps.OpenGL45 && !equivalent) || caps.glGetNamedFramebufferAttachmentParameteriv==0L
                || caps.glGetTextureParameteriv==0L || caps.glGetTextureLevelParameteriv==0L
                || caps.glCreateBuffers==0L || caps.glNamedBufferStorage==0L
                || caps.glMapNamedBufferRange==0L || caps.glUnmapNamedBuffer==0L
                || caps.glCreateSamplers==0L || caps.glDispatchCompute==0L || caps.glMemoryBarrier==0L
                || glGetInteger(GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS)<=SLOT) {
            status = "requires-GL45-or-ARB";
            unsupported = true;
            return false;
        }
        program=compile(COMPUTE);
        sampler = glCreateSamplers();
        glSamplerParameteri(sampler, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glSamplerParameteri(sampler, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glSamplerParameteri(sampler, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        return true;
    }

    private static int compile(String source) {
        int shader = glCreateShader(GL_COMPUTE_SHADER);
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE)
                throw new IllegalStateException(glGetShaderInfoLog(shader));
            int handle=glCreateProgram();
            glAttachShader(handle,shader);
            glLinkProgram(handle);
            if (glGetProgrami(handle,GL_LINK_STATUS)==GL_FALSE) {
                String reason=glGetProgramInfoLog(handle);
                glDeleteProgram(handle);
                throw new IllegalStateException(reason);
            }
            glDetachShader(handle,shader);
            return handle;
        } finally {
            glDeleteShader(shader);
        }
    }

    private void allocate(int cells) {
        if (cells <= capacity) return;
        freeBuffer();
        buffer = glCreateBuffers();
        long bytes = (long) cells * Float.BYTES;
        glNamedBufferStorage(buffer, bytes, MAP_FLAGS | GL_CLIENT_STORAGE_BIT);
        mapping = glMapNamedBufferRange(buffer, 0, bytes, MAP_FLAGS);
        if (mapping == null) throw new IllegalStateException("Depth mapping failed");
        floats = mapping.order(ByteOrder.nativeOrder()).asFloatBuffer();
        capacity = cells;
    }

    boolean submit(int expectedDepth, int w, int h) {
        if (pending() || !initialize()) return false;
        int fbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        if (fbo <= 0 || expectedDepth <= 0 || w < 32 || h < 32 || w > 16384 || h > 16384
                || glGetNamedFramebufferAttachmentParameteri(fbo, GL_DEPTH_ATTACHMENT,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_TEXTURE
                || glGetNamedFramebufferAttachmentParameteri(fbo, GL_DEPTH_ATTACHMENT,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) != expectedDepth) {
            status = "depth-target";
            return false;
        }
        if (glGetTextureParameteri(expectedDepth, GL_TEXTURE_TARGET) != GL_TEXTURE_2D
                || glGetTextureLevelParameteri(expectedDepth, 0, GL_TEXTURE_DEPTH_SIZE) <= 0
                || glGetTextureParameteri(expectedDepth, GL_DEPTH_STENCIL_TEXTURE_MODE) != GL_DEPTH_COMPONENT
                || glGetTextureLevelParameteri(expectedDepth, 0, GL_TEXTURE_WIDTH) != w
                || glGetTextureLevelParameteri(expectedDepth, 0, GL_TEXTURE_HEIGHT) != h
                || glGetNamedFramebufferAttachmentParameteri(fbo, GL_DEPTH_ATTACHMENT,
                        GL_FRAMEBUFFER_ATTACHMENT_TEXTURE_LEVEL) != 0) {
            status = "texture-layout";
            return false;
        }
        glGetIntegerv(GL_VIEWPORT, viewport);
        glGetFloatv(GL_DEPTH_RANGE, depthRange);
        int func = glGetInteger(GL_DEPTH_FUNC);
        if (viewport[0] != 0 || viewport[1] != 0 || viewport[2] != w || viewport[3] != h
                || depthRange[0] != 0 || depthRange[1] != 1 || glGetFloat(GL_DEPTH_CLEAR_VALUE) != 1
                || glGetInteger(GL_CLIP_ORIGIN) != GL_LOWER_LEFT || glGetInteger(GL_CLIP_DEPTH_MODE) != GL_NEGATIVE_ONE_TO_ONE
                || (func != GL_LESS && func != GL_LEQUAL)) {
            status = "depth-convention";
            return false;
        }
        int columns = (w + 7) / 8, rows = (h + 7) / 8;
        int bytes=columns*rows*Float.BYTES;
        var caps=GL.getCapabilities();
        pendingGpu=resident && caps.glNamedBufferData!=0 && caps.glCopyNamedBufferSubData!=0;
        int wide=(columns+3)/4,high=(rows+3)/4;
        if (pendingGpu) {
            if (deviceProgram==0) {
                try {
                    deviceProgram=compile(COMPUTE.replace("#version 430 core","#version 430 core\n#define PYRAMID 1"));
                } catch (RuntimeException | LinkageError unavailable) {
                    deviceProgram=-1;
                    System.getLogger("Sightline").log(System.Logger.Level.WARNING,
                            "No device depth pyramid. Continuing with CPU depth checks.",unavailable);
                }
            }
            if (deviceProgram<0) pendingGpu=false;
        }
        if (pendingGpu) {
            int deviceBytes=bytes+wide*high*Float.BYTES;
            if (gpuBack==0) gpuBack=glCreateBuffers();
            if (gpuBack==0) pendingGpu=false;
            else if (deviceBytes>backBytes) {
                glNamedBufferData(gpuBack,(long)deviceBytes,GL_DYNAMIC_COPY);
                backBytes=deviceBytes;
            }
        }
        pendingCpu=!pendingGpu || wantCpu;
        wantCpu=false;
        if (pendingCpu) allocate(columns*rows);
        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int oldActive = glGetInteger(GL_ACTIVE_TEXTURE);
        int oldSampler = glGetIntegeri(GL_SAMPLER_BINDING, 0);
        int generic = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        int indexed = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, SLOT);
        long offset = indexed == 0 ? 0 : glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, SLOT);
        long length = indexed == 0 ? 0 : glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, SLOT);
        glActiveTexture(GL_TEXTURE0);
        int oldTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
        try {
            glBindTexture(GL_TEXTURE_2D, expectedDepth);
            glBindSampler(0, sampler);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, SLOT, pendingGpu ? gpuBack : buffer);
            glUseProgram(pendingGpu ? deviceProgram : program);
            glDispatchCompute(pendingGpu ? wide : columns,pendingGpu ? high : rows,1);
            if (pendingGpu) {
                glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT);
                if (pendingCpu) glCopyNamedBufferSubData(gpuBack,buffer,0L,0L,bytes);
                else deviceOnly++;
                deviceCaptures++;
            }
            if (pendingCpu) glMemoryBarrier(GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT);
            fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            if (fence == 0) throw new IllegalStateException("Depth fence creation failed");
            width = w;
            height = h;
            status = "pending";
        } finally {
            glUseProgram(oldProgram);
            if (indexed != 0 && length > 0) glBindBufferRange(GL_SHADER_STORAGE_BUFFER, SLOT, indexed, offset, length);
            else glBindBufferBase(GL_SHADER_STORAGE_BUFFER, SLOT, indexed);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, generic);
            glBindSampler(0, oldSampler);
            glBindTexture(GL_TEXTURE_2D, oldTexture);
            glActiveTexture(oldActive);
        }
        return true;
    }

    boolean poll(GpuDepthGrid destination) {
        if (!pending()) return false;
        int state = glClientWaitSync(fence, 0, 0L);
        if (state == GL_TIMEOUT_EXPIRED) return false;
        glDeleteSync(fence);
        fence = 0;
        if (state != GL_ALREADY_SIGNALED && state != GL_CONDITION_SATISFIED)
            throw new IllegalStateException("Depth fence wait failed");
        if (destination != null) {
            cpuReady=pendingCpu;
            frontReady=pendingGpu;
            if (pendingGpu) {
                int t=gpuFront; gpuFront=gpuBack; gpuBack=t;
                t=frontBytes; frontBytes=backBytes; backBytes=t;
            }
            if (pendingCpu) {
                float[] data = destination.resize(width, height);
                floats.get(0, data);
                cpuBytes+=4L*data.length;
            }
            status = "ready";
        } else status = "discarded";
        return true;
    }

    private void freeBuffer() {
        if (mapping != null) glUnmapNamedBuffer(buffer);
        if (buffer != 0) glDeleteBuffers(buffer);
        buffer = capacity = 0;
        floats = null;
        mapping = null;
    }

    void close() {
        if (fence != 0) glDeleteSync(fence);
        fence = 0;
        freeBuffer();
        if (gpuFront!=0) glDeleteBuffers(gpuFront);
        if (gpuBack!=0) glDeleteBuffers(gpuBack);
        gpuFront=gpuBack=frontBytes=backBytes=0;
        frontReady=cpuReady=resident=pendingCpu=pendingGpu=false;
        width=height=0;
        status=unsupported ? "requires-GL45-or-ARB" : "idle";
        wantCpu=true;
        if (sampler != 0) glDeleteSamplers(sampler);
        if (program != 0) glDeleteProgram(program);
        if (deviceProgram>0) glDeleteProgram(deviceProgram);
        deviceProgram = program = sampler = 0;
    }
}
