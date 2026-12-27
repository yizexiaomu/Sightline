package dev.sightline;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.lang.ref.WeakReference;
import java.nio.file.FileSystem;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL;

/** An in-memory, opt-in execution path for a verified iterationRP 0.8.9 kernel.
 * No shader pack is copied, installed or written by this adapter. */
public final class ShaderOpt {
    private ShaderOpt() {}
    private static final String VOXEL_HASH = "705ea10e64b44f7be22e79a9d14bd8299458fec0135913f80d0edd22447fbd40";
    private static final String PACK_HASH = "2b3af2666afba812065cb1c73eda0299687887eae31dda05d87f58bf5f70925f";
    private static final String FLAG = "sightlineVoxelReduce_135";
    private static final String VERIFIED = "sightlineVoxelPersistent_135";
    private static volatile int matched;
    private static long on, off, reused, dispatched;
    private static int linked, changes, verified;

    public static String diagnostics() {
        return "shaderOptMatched=" + matched + " shaderOptLinked=" + linked
                + " shaderOptOn=" + on + " shaderOptOff=" + off + " shaderOptChanges=" + changes
                + " shaderOptVerified=" + verified + " voxelDispatch=" + dispatched + " voxelReuse=" + reused + ScreenPrograms.diagnostics();
    }

    public static String include(Path file, String original) {
        if (file == null || file.getFileName() == null || original == null
                || !"VoxelData_Copy_CS.glsl".equals(file.getFileName().toString())) return original;
        try {
            String source = original.replace("\r", "");
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            if (!VOXEL_HASH.equals(HexFormat.of().formatHex(hash))) return original;
            boolean originalPack = verifiedPack(file);
            String result = voxel(source.split("\n", -1), originalPack ? VERIFIED : FLAG);
            if (originalPack) verified++;
            matched++;
            return result;
        } catch (NoSuchAlgorithmException | RuntimeException unavailable) {
            return original;
        }
    }

    // The extra dispatch shortcut depends on more than the kernel: in this
    // exact archive the 3D image is absolute-sized, is not cleared per frame
    // and has no other writers. Unknown folders still get the local rewrite.
    private static WeakReference<FileSystem> checkedZip = new WeakReference<>(null);

    static synchronized boolean verifiedPack(Path file) {
        // All includes from this open ZipFS are immutable for the duration of
        // Iris loading. A reload opens a new filesystem and must hash it again.
        if (checkedZip.get() == file.getFileSystem()) return true;
        try {
            URI origin = file.toUri();
            if (!"jar".equals(origin.getScheme())) return false;
            String name = origin.getRawSchemeSpecificPart();
            int end = name.indexOf("!/");
            if (end < 0) return false;
            URI parent = URI.create(name.substring(0, end));
            if (!"file".equals(parent.getScheme()) || parent.getAuthority() != null) return false;
            Path archive = Path.of(parent);
            if (Files.size(archive) != 21843072L) return false;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream stream = Files.newInputStream(archive)) {
                byte[] bytes = new byte[65536];
                for (int n; (n = stream.read(bytes)) >= 0;) digest.update(bytes, 0, n);
            }
            if (!PACK_HASH.equals(HexFormat.of().formatHex(digest.digest()))) return false;
            checkedZip = new WeakReference<>(file.getFileSystem());
            return true;
        } catch (NoSuchAlgorithmException | IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private static void lines(StringBuilder result, String[] input, int start, int end) {
        for (int i = start; i <= end; i++) result.append(input[i - 1]).append('\n');
    }

    private static String voxel(String[] input, String flag) {
        StringBuilder out = new StringBuilder(4096);
        lines(out,input,1,50);
        out.append("#ifdef PT_SPARE_TRACING\nuniform bool ").append(flag)
                .append(";\nshared uint sightlineOccupied;\n#endif\n");
        lines(out,input,51,51);
        out.append("#ifdef PT_SPARE_TRACING\nif (").append(flag).append(") {\n");
        // Preserve this exact pack's fine cell mapping, texture addressing,
        // output format and markers. Its 8x8x8 group has 4x4x2 fine cells.
        lines(out,input,54,54);
        out.append("if (gl_LocalInvocationIndex == 0u) sightlineOccupied = 0u;\n");
        lines(out,input,63,66);
        out.append("""
                uint sightlineBit = 1u << uint(id_2);
                barrier();
                if (voxelData.z < 1.0) atomicOr(sightlineOccupied, sightlineBit);
                barrier();
                uint sightlineMask = sightlineOccupied;
                uint sightlineCoarse = 0x33u << (uint(id_2) & 26u);
                if (sightlineMask == 0u) {
                """);
        lines(out,input,76,76);
        out.append("} else if ((sightlineMask & sightlineCoarse) == 0u) {\n");
        lines(out,input,81,81);
        out.append("} else if ((sightlineMask & sightlineBit) == 0u) {\n");
        lines(out,input,86,86);
        out.append("}\n");
        lines(out,input,91,91);
        out.append("} else\n#endif\n{\n");
        // Retain the original execution path. An absent uniform hook defaults
        // to zero, as do programs used before their first normal binding.
        lines(out,input,52,91);
        out.append("}\n");
        lines(out,input,92,input.length);
        return out.toString();
    }

    /** One object lives on each Oculus compute program, so location and state
     * cannot accidentally survive a shader reload or a recycled GL name. */
    public static final class Binding {
        private int location = -2, previous = -1;
        private int sampler = -1, image = -1, input, output, nx, ny, nz;
        private long completed = Long.MIN_VALUE, pending = Long.MIN_VALUE;
        public void use(int program) {
            if (location == -1 || matched == 0) return;
            if (location == -2) {
                location = GL20C.glGetUniformLocation(program, VERIFIED);
                if (location >= 0 && (GL.getCapabilities().OpenGL45 || GL.getCapabilities().GL_ARB_direct_state_access)) {
                    sampler = GL20C.glGetUniformLocation(program, "shadowcolor1");
                    image = GL20C.glGetUniformLocation(program, "img_voxelData3D");
                } else if (location < 0) location = GL20C.glGetUniformLocation(program, FLAG);
                if (location < 0) return;
                linked++;
            }
            int value = Settings.enabled && Settings.pipelineBoost ? 1 : 0;
            if (previous != value) {
                GL41C.glProgramUniform1i(program, location, value);
                previous = value;
                changes++;
            }
            if (value != 0) on++; else off++;
        }

        public boolean skip(int program, int x, int y, int z) {
            long prior = completed;
            pending = completed = Long.MIN_VALUE;
            if (sampler < 0 || image < 0 || previous != 1 || !Settings.enabled || !Settings.pipelineBoost) return false;
            int textureUnit = GL20C.glGetUniformi(program, sampler);
            int imageUnit = GL20C.glGetUniformi(program, image);
            if (textureUnit < 0 || imageUnit < 0) return false;
            int src = GL30C.glGetIntegeri(GL11C.GL_TEXTURE_BINDING_2D, textureUnit);
            int dst = GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_NAME, imageUnit);
            if (src <= 0 || dst <= 0 || GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_LEVEL, imageUnit) != 0
                    || GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_LAYERED, imageUnit) == 0) return false;
            long frame = Visibility.terrainFrame();
            boolean skip = prior + 1 == frame && src == input && dst == output && x == nx && y == ny && z == nz
                    && WallShadow.replayingThisFrame();
            input = src; output = dst; nx = x; ny = y; nz = z;
            if (skip) {
                completed = frame;
                reused++;
            } else pending = frame;
            return skip;
        }

        public void submitted() {
            if (location < 0) return;
            completed = pending;
            dispatched++;
        }
    }
}
