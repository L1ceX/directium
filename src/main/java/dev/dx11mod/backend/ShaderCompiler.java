package dev.dx11mod.backend;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.DhCompat;
import dev.dx11mod.d3d.FFI;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import java.nio.ByteBuffer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.util.spvc.Spvc.*;

public final class ShaderCompiler implements AutoCloseable {
    private static final int SPV_DECORATION_LOCATION = 30;
    private static final int SPV_DECORATION_BINDING = 33;
    private static final int SPV_DECORATION_DESCRIPTOR_SET = 34;
    static final int FIRST_MISSING_ATTRIBUTE_LOCATION = 15;

    private final long compiler;
    private final long options;

    public ShaderCompiler() {
        compiler = shaderc_compiler_initialize();
        options = shaderc_compile_options_initialize();
        shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
        shaderc_compile_options_set_auto_map_locations(options, true);
        shaderc_compile_options_set_auto_bind_uniforms(options, true);
    }

    public record Program(ByteBuffer vertexBytecode, ByteBuffer pixelBytecode,
                          Map<String, Integer> constantBuffers, Map<String, Integer> textures,
                          List<VertexInput> vertexInputs, boolean compactTerrain, Map<String, Integer> samplers,
                          int vsCbMask, int psCbMask, int vsSrvMask, int psSrvMask, int vsSamplerMask, int psSamplerMask,
                          @org.jspecify.annotations.Nullable ByteBuffer vertexBytecodeNative) {
        public Program(ByteBuffer vertexBytecode, ByteBuffer pixelBytecode, Map<String, Integer> constantBuffers,
                       Map<String, Integer> textures, List<VertexInput> vertexInputs, boolean compactTerrain) {
            this(vertexBytecode, pixelBytecode, constantBuffers, textures, vertexInputs, compactTerrain, Map.of(),
                    0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, null);
        }

        public Program(ByteBuffer vertexBytecode, ByteBuffer pixelBytecode, Map<String, Integer> constantBuffers,
                       Map<String, Integer> textures, List<VertexInput> vertexInputs, boolean compactTerrain,
                       Map<String, Integer> samplers) {
            this(vertexBytecode, pixelBytecode, constantBuffers, textures, vertexInputs, compactTerrain, samplers,
                    0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, null);
        }

        public Program(ByteBuffer vertexBytecode, ByteBuffer pixelBytecode, Map<String, Integer> constantBuffers,
                       Map<String, Integer> textures, List<VertexInput> vertexInputs, boolean compactTerrain,
                       Map<String, Integer> samplers,
                       int vsCbMask, int psCbMask, int vsSrvMask, int psSrvMask, int vsSamplerMask, int psSamplerMask) {
            this(vertexBytecode, pixelBytecode, constantBuffers, textures, vertexInputs, compactTerrain, samplers,
                    vsCbMask, psCbMask, vsSrvMask, psSrvMask, vsSamplerMask, psSamplerMask, null);
        }
    }

    public static final String GLOBALS_CBUFFER = "$Globals";

    private final ThreadLocal<java.util.function.ToIntFunction<String>> samplerSlots = new ThreadLocal<>();

    public enum PackKind {
        FULLSCREEN,
        TERRAIN,
        GEOMETRY,
        ENTITY
    }

    public PackProgram compilePack(String label, String vertexGlsl, String fragmentGlsl, VertexFormat format,
                                   java.util.function.ToIntFunction<String> samplerSlots, String samplerSalt, PackKind kind) throws CompileException {
        java.nio.file.Path file = null;
        if (SHADER_CACHE != null) {
            try {
                java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
                sha.update(COMPILER_CODE_HASH);
                sha.update((byte) kind.ordinal());
                for (String part : new String[] {samplerSalt, String.valueOf(format.getElementAttributeNames()), vertexGlsl, fragmentGlsl}) {
                    sha.update(part.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    sha.update((byte) 0);
                }
                file = SHADER_CACHE.resolve(java.util.HexFormat.of().formatHex(sha.digest()) + ".pack");
                if (java.nio.file.Files.isRegularFile(file)) return PackProgram.read(java.nio.file.Files.readAllBytes(file));
            } catch (Exception e) {
            }
        }
        PackProgram program = compilePackUncached(label, vertexGlsl, fragmentGlsl, format, samplerSlots, kind);
        if (file != null) {
            try {
                java.nio.file.Path temp = file.resolveSibling(file.getFileName() + ".tmp" + Thread.currentThread().threadId());
                java.nio.file.Files.write(temp, program.write(), CACHE_WRITE);
                java.nio.file.Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ignored) {
            }
        }
        return program;
    }

    private static final byte[] COMPILER_CODE_HASH = codeHash(ShaderCompiler.class, dev.dx11mod.api.GlslUniformBlock.class);

    private static byte[] codeHash(Class<?>... classes) {
        try {
            java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
            for (Class<?> c : classes) {
                try (java.io.InputStream in = c.getResourceAsStream(c.getSimpleName() + ".class")) {
                    if (in != null) sha.update(in.readAllBytes());
                }
            }
            return sha.digest();
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private PackProgram compilePackUncached(String label, String vertexGlsl, String fragmentGlsl, VertexFormat format,
                                            java.util.function.ToIntFunction<String> samplerSlots, PackKind kind) throws CompileException {
        dev.dx11mod.api.GlslUniformBlock.Result gathered = dev.dx11mod.api.GlslUniformBlock.gather(
                preprocess(label + ".vsh", vertexGlsl, shaderc_glsl_vertex_shader),
                preprocess(label + ".fsh", fragmentGlsl, shaderc_glsl_fragment_shader));
        this.samplerSlots.set(samplerSlots);
        this.uniformLayout.set(new LinkedHashMap<>());
        this.packKind.set(kind);
        try {
            Program program = compile(label, gathered.vertex(), gathered.fragment(), format, false, kind == PackKind.TERRAIN, kind == PackKind.ENTITY);
            Map<String, Integer> offsets = this.uniformLayout.get();
            int size = offsets.remove(UNIFORM_BLOCK_SIZE);
            return new PackProgram(program, gathered.uniforms(), offsets, size);
        } finally {
            this.samplerSlots.remove();
            this.uniformLayout.remove();
            this.packKind.remove();
        }
    }

    public record PackProgram(Program program, List<dev.dx11mod.api.GlslUniformBlock.Uniform> uniforms,
                              Map<String, Integer> uniformOffsets, int uniformBlockSize) {
        byte[] write() throws java.io.IOException {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
            for (ByteBuffer code : new ByteBuffer[] {program.vertexBytecode(), program.pixelBytecode()}) {
                byte[] b = new byte[code.remaining()];
                code.duplicate().get(b);
                out.writeInt(b.length);
                out.write(b);
            }
            for (Map<String, Integer> map : List.of(program.constantBuffers(), program.textures(), program.samplers(), uniformOffsets)) {
                out.writeInt(map.size());
                for (Map.Entry<String, Integer> e : map.entrySet()) {
                    out.writeUTF(e.getKey());
                    out.writeInt(e.getValue());
                }
            }
            out.writeInt(program.vertexInputs().size());
            for (VertexInput v : program.vertexInputs()) {
                out.writeUTF(v.name());
                out.writeInt(v.location());
                out.writeInt(v.formatIndex());
                out.writeBoolean(v.integer());
                out.writeInt(v.rawByte());
            }
            out.writeBoolean(program.compactTerrain());
            out.writeInt(program.vsCbMask());
            out.writeInt(program.psCbMask());
            out.writeInt(program.vsSrvMask());
            out.writeInt(program.psSrvMask());
            out.writeInt(program.vsSamplerMask());
            out.writeInt(program.psSamplerMask());
            out.writeInt(uniforms.size());
            for (dev.dx11mod.api.GlslUniformBlock.Uniform u : uniforms) {
                out.writeUTF(u.type());
                out.writeUTF(u.name());
                out.writeInt(u.arraySize());
                out.writeBoolean(u.initializer() != null);
                if (u.initializer() != null) out.writeUTF(u.initializer());
            }
            out.writeInt(uniformBlockSize);
            return bytes.toByteArray();
        }

        static PackProgram read(byte[] data) throws java.io.IOException {
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(data));
            ByteBuffer[] code = new ByteBuffer[2];
            for (int i = 0; i < 2; i++) {
                byte[] b = new byte[in.readInt()];
                in.readFully(b);
                if (!validDxbc(b)) throw new java.io.IOException("damaged cache file");
                code[i] = ByteBuffer.allocateDirect(b.length);
                code[i].put(b).flip();
            }
            List<Map<String, Integer>> maps = new ArrayList<>();
            for (int m = 0; m < 4; m++) {
                Map<String, Integer> map = new LinkedHashMap<>();
                for (int i = 0, n = in.readInt(); i < n; i++) map.put(in.readUTF(), in.readInt());
                maps.add(map);
            }
            List<VertexInput> inputs = new ArrayList<>();
            for (int i = 0, n = in.readInt(); i < n; i++) {
                inputs.add(new VertexInput(in.readUTF(), in.readInt(), in.readInt(), in.readBoolean(), in.readInt()));
            }
            boolean compact = in.readBoolean();
            int vsCb = in.readInt(), psCb = in.readInt();
            int vsSrv = in.readInt(), psSrv = in.readInt();
            int vsSampler = in.readInt(), psSampler = in.readInt();
            List<dev.dx11mod.api.GlslUniformBlock.Uniform> uniforms = new ArrayList<>();
            for (int i = 0, n = in.readInt(); i < n; i++) {
                String type = in.readUTF(), name = in.readUTF();
                int arraySize = in.readInt();
                String initializer = in.readBoolean() ? in.readUTF() : null;
                uniforms.add(new dev.dx11mod.api.GlslUniformBlock.Uniform(type, name, arraySize, initializer));
            }
            int size = in.readInt();
            Program program = new Program(code[0], code[1], maps.get(0), maps.get(1), inputs, compact, maps.get(2),
                    vsCb, psCb, vsSrv, psSrv, vsSampler, psSampler);
            return new PackProgram(program, uniforms, maps.get(3), size);
        }
    }

    private final ThreadLocal<PackKind> packKind = new ThreadLocal<>();

    private final ThreadLocal<Map<String, Integer>> uniformLayout = new ThreadLocal<>();
    private static final String UNIFORM_BLOCK_SIZE = "$size";

    public record VertexInput(String name, int location, int formatIndex, boolean integer, int rawByte) {}

    private static final String RAW_SUFFIX = "_dx11raw";

    private static final boolean BATCH_CHUNK_SECTIONS = Boolean.getBoolean("dx11mod.batchSections");

    private static final List<String> SECTION_INPUTS = List.of(
            "dx11_SectionCol0", "dx11_SectionCol1", "dx11_SectionCol2", "dx11_SectionCol3", "dx11_SectionMisc", "dx11_SectionPos");
    public static final int SECTION_BASE_FORMAT_INDEX = -2;

    private static final List<String> BLOCK_ATTRIBUTES = List.of("Position", "Color", "UV0", "UV2", "Normal");
    static final List<String> COMPACT_INPUTS = List.of("dx11_PackedPos", "Color", "UV0");
    public static final int COMPACT_FORMAT_INDEX = -3;

    private static final Pattern IN_POSITION = Pattern.compile("\\bin\\s+vec3\\s+Position\\s*;");
    private static final Pattern IN_UV2 = Pattern.compile("\\bin\\s+ivec2\\s+UV2\\s*;");
    private static final Pattern IN_NORMAL = Pattern.compile("\\bin\\s+vec3\\s+Normal\\s*;");

    private static String patchCompactTerrain(String glsl) {
        Matcher position = IN_POSITION.matcher(glsl);
        if (!position.find()) return null;
        glsl = position.replaceFirst("in uvec4 dx11_PackedPos;\nvec3 Position;");
        glsl = IN_UV2.matcher(glsl).replaceFirst("ivec2 UV2;");
        glsl = IN_NORMAL.matcher(glsl).replaceFirst("vec3 Normal;");
        return injectAtMainStart(glsl, "Position = vec3(dx11_PackedPos.xyz) * (1.0 / 2048.0) - 8.0;"
                + " UV2 = ivec2(int(dx11_PackedPos.w & 255u), int(dx11_PackedPos.w >> 8u));"
                + " Normal = vec3(0.0, 1.0, 0.0);");
    }

    private static final Pattern CHUNK_SECTION_BLOCK = Pattern.compile(
            "layout\\s*\\(\\s*std140\\s*\\)\\s*uniform\\s+ChunkSection\\s*\\{[^}]*\\}\\s*;");

    private static String patchChunkSectionVertex(String glsl) {
        String declarations = """
                in vec4 dx11_SectionCol0;
                in vec4 dx11_SectionCol1;
                in vec4 dx11_SectionCol2;
                in vec4 dx11_SectionCol3;
                in vec4 dx11_SectionMisc;
                in vec4 dx11_SectionPos;
                flat out vec4 dx11_ChunkSectionMisc;
                flat out vec4 dx11_ChunkSectionPos;
                mat4 ModelViewMat;
                float ChunkVisibility;
                ivec2 TextureSize;
                ivec3 ChunkPosition;
                void dx11_loadChunkSection() {
                    ModelViewMat = mat4(dx11_SectionCol0, dx11_SectionCol1, dx11_SectionCol2, dx11_SectionCol3);
                    dx11_ChunkSectionMisc = dx11_SectionMisc;
                    dx11_ChunkSectionPos = dx11_SectionPos;
                    ChunkVisibility = dx11_SectionMisc.x;
                    TextureSize = floatBitsToInt(dx11_SectionMisc.zw);
                    ChunkPosition = floatBitsToInt(dx11_SectionPos.xyz);
                }
                """;
        return injectAtMainStart(CHUNK_SECTION_BLOCK.matcher(glsl).replaceFirst(Matcher.quoteReplacement(declarations)),
                "dx11_loadChunkSection();");
    }

    public static final String REGION_SLOT_INPUT = "dx11_SectionSlot";
    public static final int REGION_SLOT_FORMAT_INDEX = -4;
    public static final String REGION_BLOCK = "dx11_Region";
    public static final String REGION_FRAME_BLOCK = "dx11_RegionFrame";

    private static String patchRegionVertex(String glsl) {
        String declarations = """
                layout(std140) uniform %3$s {
                    mat4 ModelViewMat;
                    ivec4 dx11_RegionMisc;
                };
                layout(std140) uniform %1$s {
                    ivec4 dx11_Sections[256];
                };
                in uint %2$s;
                flat out vec4 dx11_ChunkSectionMisc;
                flat out vec4 dx11_ChunkSectionPos;
                float ChunkVisibility;
                ivec2 TextureSize;
                ivec3 ChunkPosition;
                void dx11_loadRegionSection() {
                    ivec4 s = dx11_Sections[%2$s];
                    ChunkPosition = s.xyz;
                    ChunkVisibility = intBitsToFloat(s.w);
                    TextureSize = dx11_RegionMisc.xy;
                    dx11_ChunkSectionMisc = vec4(ChunkVisibility, 0.0, intBitsToFloat(TextureSize));
                    dx11_ChunkSectionPos = vec4(intBitsToFloat(ChunkPosition), 0.0);
                }
                """.formatted(REGION_BLOCK, REGION_SLOT_INPUT, REGION_FRAME_BLOCK);
        return injectAtMainStart(CHUNK_SECTION_BLOCK.matcher(glsl).replaceFirst(Matcher.quoteReplacement(declarations)),
                "dx11_loadRegionSection();");
    }

    public static final String PULL_INSTANCE_INPUT = "dx11_Instance";
    public static final int PULL_INSTANCE_FORMAT_INDEX = -5;
    public static final String PULL_VERTICES = "dx11_Vertices";
    public static final String PULL_SECTIONS = "dx11_Sections";

    private static final Pattern IN_PACKED_POS = Pattern.compile("\\bin\\s+uvec4\\s+dx11_PackedPos\\s*;");
    private static final Pattern IN_COLOR = Pattern.compile("\\bin\\s+vec4\\s+Color\\s*;");
    private static final Pattern IN_UV0 = Pattern.compile("\\bin\\s+vec2\\s+UV0\\s*;");
    private static final Pattern VERSION = Pattern.compile("#version\\s+\\d+(\\s+core)?");

    private static String patchPulledVertex(String glsl) throws CompileException {
        Matcher packed = IN_PACKED_POS.matcher(glsl), color = IN_COLOR.matcher(glsl), uv0 = IN_UV0.matcher(glsl);
        if (!packed.find() || !color.find() || !uv0.find()) throw new CompileException("pulled variant: terrain inputs not found");
        glsl = IN_PACKED_POS.matcher(glsl).replaceFirst("uvec4 dx11_PackedPos;");
        glsl = IN_COLOR.matcher(glsl).replaceFirst("vec4 Color;");
        glsl = IN_UV0.matcher(glsl).replaceFirst("vec2 UV0;");
        glsl = VERSION.matcher(glsl).replaceFirst("#version 430");
        String declarations = """
                layout(std140) uniform %1$s {
                    mat4 ModelViewMat;
                    ivec4 dx11_RegionMisc;
                };
                layout(std430) readonly buffer %2$s { uvec4 dx11_vertexData[]; };
                layout(std430) readonly buffer %3$s { ivec4 dx11_sectionData[]; };
                in uvec4 %4$s;
                flat out vec4 dx11_ChunkSectionMisc;
                flat out vec4 dx11_ChunkSectionPos;
                float ChunkVisibility;
                ivec2 TextureSize;
                ivec3 ChunkPosition;
                """.formatted(REGION_FRAME_BLOCK, PULL_VERTICES, PULL_SECTIONS, PULL_INSTANCE_INPUT);
        glsl = CHUNK_SECTION_BLOCK.matcher(glsl).replaceFirst(Matcher.quoteReplacement(declarations));
        return injectAtMainStart(glsl, """
                if (uint(gl_VertexID) >= dx11_Instance.w) { gl_Position = vec4(uintBitsToFloat(0x7FC00000u)); return; }
                    ivec4 dx11_s1 = dx11_sectionData[dx11_Instance.x * 2u + 1u];
                    uvec4 dx11_v = dx11_vertexData[dx11_Instance.z + uint(gl_VertexID)];
                    dx11_PackedPos = uvec4(dx11_v.x & 0xFFFFu, dx11_v.x >> 16u, dx11_v.y & 0xFFFFu, dx11_v.y >> 16u);
                    Color = unpackUnorm4x8(dx11_v.z);
                    UV0 = unpackUnorm2x16(dx11_v.w);
                    ChunkPosition = dx11_s1.xyz;
                    ChunkVisibility = uintBitsToFloat(dx11_Instance.y);
                    TextureSize = dx11_RegionMisc.xy;
                    dx11_ChunkSectionMisc = vec4(ChunkVisibility, 0.0, intBitsToFloat(TextureSize));
                    dx11_ChunkSectionPos = vec4(intBitsToFloat(ChunkPosition), 0.0);""");
    }

    private static final Pattern PACK_TERRAIN_ATTRIBUTE = Pattern.compile("\\bin\\s+(\\w+)\\s+(mc_Entity|mc_midTexCoord|at_tangent|at_midBlock)\\s*;");

    private static String patchPackTerrain(String glsl) {
        StringBuilder assignments = new StringBuilder();
        Matcher attribute = PACK_TERRAIN_ATTRIBUTE.matcher(glsl);
        StringBuilder out = new StringBuilder();
        while (attribute.find()) {
            String type = attribute.group(1), name = attribute.group(2);
            String value = switch (name) {
                case "mc_midTexCoord" -> "vec4(dx11_quadMid, 0.0, 1.0)";
                case "at_tangent" -> "dx11_quadTangent";
                case "mc_Entity" -> "vec4(float(int(dx11_blockCode) - 1), -1.0, 0.0, 0.0)";
                default -> "vec4(0.0)";
            };
            attribute.appendReplacement(out, Matcher.quoteReplacement(type + " " + name + ";"));
            assignments.append(name).append(" = ").append(type).append('(').append(value).append(");\n    ");
        }
        attribute.appendTail(out);
        glsl = out.toString().replace("Normal = vec3(0.0, 1.0, 0.0);", "Normal = dx11_quadNormal;")
                .replace("Color = unpackUnorm4x8(dx11_v.z);", "Color = vec4(unpackUnorm4x8(dx11_v.z).rgb, 1.0);");
        Matcher version = VERSION.matcher(glsl);
        if (version.find()) {
            glsl = glsl.substring(0, version.end()) + "\nvec3 dx11_quadNormal;\nvec4 dx11_quadTangent;\nvec2 dx11_quadMid;\n" + glsl.substring(version.end());
        }
        return injectAtMainStart(glsl, """
                uint dx11_q = dx11_Instance.z + (uint(gl_VertexID) & ~3u);
                    vec3 dx11_p[4];
                    vec2 dx11_t[4];
                    for (int dx11_i = 0; dx11_i < 4; dx11_i++) {
                        uvec4 dx11_w = dx11_vertexData[dx11_q + uint(dx11_i)];
                        dx11_p[dx11_i] = vec3(float(dx11_w.x & 0xFFFFu), float(dx11_w.x >> 16u), float(dx11_w.y & 0xFFFFu)) * (1.0 / 2048.0);
                        dx11_t[dx11_i] = unpackUnorm2x16(dx11_w.w);
                    }
                    uint dx11_blockCode = (dx11_vertexData[dx11_q].z >> 24u) | ((dx11_vertexData[dx11_q + 1u].z >> 24u) << 8u);
                    vec3 dx11_e1 = dx11_p[1] - dx11_p[0], dx11_e2 = dx11_p[2] - dx11_p[0];
                    vec3 dx11_n = cross(dx11_e1, dx11_e2);
                    if (dot(dx11_n, dx11_n) < 1e-12) dx11_n = cross(dx11_p[2] - dx11_p[1], dx11_p[3] - dx11_p[1]);
                    dx11_quadNormal = dot(dx11_n, dx11_n) > 0.0 ? normalize(dx11_n) : vec3(0.0, 1.0, 0.0);
                    vec2 dx11_d1 = dx11_t[1] - dx11_t[0], dx11_d2 = dx11_t[2] - dx11_t[0];
                    float dx11_det = dx11_d1.x * dx11_d2.y - dx11_d2.x * dx11_d1.y;
                    vec3 dx11_tan = abs(dx11_det) > 1e-12 ? (dx11_e1 * dx11_d2.y - dx11_e2 * dx11_d1.y) / dx11_det : vec3(1.0, 0.0, 0.0);
                    vec3 dx11_bit = abs(dx11_det) > 1e-12 ? (dx11_e2 * dx11_d1.x - dx11_e1 * dx11_d2.x) / dx11_det : vec3(0.0, 0.0, 1.0);
                    dx11_tan = dot(dx11_tan, dx11_tan) > 0.0 ? normalize(dx11_tan) : vec3(1.0, 0.0, 0.0);
                    dx11_quadTangent = vec4(dx11_tan, dot(cross(dx11_quadNormal, dx11_tan), dx11_bit) < 0.0 ? -1.0 : 1.0);
                    dx11_quadMid = (dx11_t[0] + dx11_t[1] + dx11_t[2] + dx11_t[3]) * 0.25;
                    """ + assignments);
    }

    private static String patchChunkSectionFragment(String glsl) {
        String declarations = """
                flat in vec4 dx11_ChunkSectionMisc;
                flat in vec4 dx11_ChunkSectionPos;
                mat4 ModelViewMat;
                float ChunkVisibility;
                ivec2 TextureSize;
                ivec3 ChunkPosition;
                """;
        return injectAtMainStart(CHUNK_SECTION_BLOCK.matcher(glsl).replaceFirst(Matcher.quoteReplacement(declarations)),
                "ChunkVisibility = dx11_ChunkSectionMisc.x; TextureSize = floatBitsToInt(dx11_ChunkSectionMisc.zw);"
                        + " ChunkPosition = floatBitsToInt(dx11_ChunkSectionPos.xyz);");
    }

    public static final String ENTITY_INSTANCE_INPUT = "dx11_EntityInstance";
    public static final int ENTITY_INSTANCE_FORMAT_INDEX = -6;
    public static final String ENTITY_VERTICES = "dx11_EntityVerts";
    public static final String ENTITY_PARTS = "dx11_EntityParts";
    public static final String ENTITY_INSTANCES = "dx11_EntityInsts";

    private static final Pattern ENTITY_POS_IN = Pattern.compile("\\bin\\s+vec3\\s+Position\\s*;");
    private static final Pattern ENTITY_COLOR_IN = Pattern.compile("\\bin\\s+vec4\\s+Color\\s*;");
    private static final Pattern ENTITY_UV0_IN = Pattern.compile("\\bin\\s+vec2\\s+UV0\\s*;");
    private static final Pattern ENTITY_UV1_IN = Pattern.compile("\\bin\\s+(i?vec2)\\s+UV1\\s*;");
    private static final Pattern ENTITY_UV2_IN = Pattern.compile("\\bin\\s+(i?vec2)\\s+UV2\\s*;");
    private static final Pattern ENTITY_NORMAL_IN = Pattern.compile("\\bin\\s+vec3\\s+Normal\\s*;");

    private static String patchEntityVertex(String glsl) throws CompileException {
        if (!ENTITY_POS_IN.matcher(glsl).find() || !ENTITY_NORMAL_IN.matcher(glsl).find()) {
            throw new CompileException("entity variant: Position/Normal inputs not found");
        }
        glsl = ENTITY_POS_IN.matcher(glsl).replaceFirst("vec3 Position;");
        glsl = ENTITY_NORMAL_IN.matcher(glsl).replaceFirst("vec3 Normal;");
        boolean hasColor = ENTITY_COLOR_IN.matcher(glsl).find();
        if (hasColor) glsl = ENTITY_COLOR_IN.matcher(glsl).replaceFirst("vec4 Color;");
        boolean hasUv0 = ENTITY_UV0_IN.matcher(glsl).find();
        if (hasUv0) glsl = ENTITY_UV0_IN.matcher(glsl).replaceFirst("vec2 UV0;");
        Matcher uv1m = ENTITY_UV1_IN.matcher(glsl);
        String uv1Type = uv1m.find() ? uv1m.group(1) : null;
        if (uv1Type != null) glsl = ENTITY_UV1_IN.matcher(glsl).replaceFirst(uv1Type + " UV1;");
        Matcher uv2m = ENTITY_UV2_IN.matcher(glsl);
        String uv2Type = uv2m.find() ? uv2m.group(1) : null;
        if (uv2Type != null) glsl = ENTITY_UV2_IN.matcher(glsl).replaceFirst(uv2Type + " UV2;");

        glsl = VERSION.matcher(glsl).replaceFirst("#version 430");
        String declarations = """
                layout(std430) readonly buffer %1$s { vec4 dx11_entityVerts[]; };
                layout(std430) readonly buffer %2$s { vec4 dx11_entityParts[]; };
                layout(std430) readonly buffer %4$s { ivec4 dx11_entityInsts[]; };
                in ivec4 %3$s;
                """.formatted(ENTITY_VERTICES, ENTITY_PARTS, ENTITY_INSTANCE_INPUT, ENTITY_INSTANCES);
        Matcher version = VERSION.matcher(glsl);
        if (!version.find()) throw new CompileException("entity variant: #version not found");
        glsl = glsl.substring(0, version.end()) + "\n" + declarations + glsl.substring(version.end());
        StringBuilder init = new StringBuilder("""
                int dx11_slot = (dx11_EntityInstance.x + (gl_VertexID >> 17)) * 2;
                    ivec4 dx11_i = dx11_entityInsts[dx11_slot];
                    vec4 dx11_uv = intBitsToFloat(dx11_entityInsts[dx11_slot + 1]);
                    int dx11_v = (gl_VertexID & 0x1FFFF) * 3;
                    vec4 dx11_a = dx11_entityVerts[dx11_v];
                    int dx11_p = (dx11_i.x + int(dx11_a.w)) * 7;
                    mat4 dx11_pose = mat4(dx11_entityParts[dx11_p], dx11_entityParts[dx11_p + 1], dx11_entityParts[dx11_p + 2], dx11_entityParts[dx11_p + 3]);
                    Position = (dx11_pose * vec4(dx11_a.xyz, 1.0)).xyz;
                    vec4 dx11_n0 = dx11_entityParts[dx11_p + 4];
                    vec3 dx11_n = mat3(dx11_n0.xyz, dx11_entityParts[dx11_p + 5].xyz, dx11_entityParts[dx11_p + 6].xyz) * dx11_entityVerts[dx11_v + 2].xyz;
                    if (dx11_n0.w == 0.0) dx11_n = normalize(dx11_n);
                    Normal = trunc(clamp(dx11_n, -1.0, 1.0) * 127.0) / 127.0;""");
        if (hasColor) {
            init.append("\n    int dx11_c = dx11_i.w;");
            init.append("\n    Color = vec4((dx11_c >> 16) & 255, (dx11_c >> 8) & 255, dx11_c & 255, (dx11_c >> 24) & 255) / 255.0;");
        }
        if (hasUv0) {
            init.append("\n    UV0 = dx11_uv.xy + dx11_uv.zw * dx11_entityVerts[dx11_v + 1].xy;");
        }
        if (uv1Type != null) {
            init.append("\n    UV1 = ").append(uv1Type).append("(dx11_i.z & 0xFFFF, (dx11_i.z >> 16) & 0xFFFF);");
        }
        if (uv2Type != null) {
            init.append("\n    UV2 = ").append(uv2Type).append("(dx11_i.y & 0xFFFF, (dx11_i.y >> 16) & 0xFFFF);");
        }
        return injectAtMainStart(glsl, init.toString());
    }

    private static String injectAtMainStart(String glsl, String code) {
        Matcher main = Pattern.compile("void\\s+main\\s*\\(\\s*\\)\\s*\\{").matcher(glsl);
        if (!main.find()) return glsl;
        return glsl.substring(0, main.end()) + "\n    " + code + glsl.substring(main.end());
    }

    private static String patchUnalignedFloats(String glsl, VertexFormat format) {
        List<VertexFormatElement> elements = format.getElements();
        List<String> names = format.getElementAttributeNames();
        StringBuilder init = new StringBuilder();
        for (int i = 0; i < elements.size(); i++) {
            VertexFormatElement element = elements.get(i);
            if (element.type() != VertexFormatElement.Type.FLOAT || element.count() != 1 || format.getOffset(element) % 4 == 0) continue;
            String name = names.get(i);
            Matcher declaration = Pattern.compile("\\bin\\s+float\\s+" + Pattern.quote(name) + "\\s*;").matcher(glsl);
            if (!declaration.find()) continue;
            String raw = name + RAW_SUFFIX;
            glsl = declaration.replaceFirst(Matcher.quoteReplacement(
                    "in uint " + raw + "0;\nin uint " + raw + "1;\nin uint " + raw + "2;\nin uint " + raw + "3;\nfloat " + name + ";"));
            init.append("\n    ").append(name).append(" = uintBitsToFloat(").append(raw).append("0 | (").append(raw)
                .append("1 << 8u) | (").append(raw).append("2 << 16u) | (").append(raw).append("3 << 24u));");
        }
        if (init.isEmpty()) return glsl;
        Matcher main = Pattern.compile("void\\s+main\\s*\\(\\s*\\)\\s*\\{").matcher(glsl);
        if (!main.find()) return glsl;
        return glsl.substring(0, main.end()) + init + glsl.substring(main.end());
    }

    public static final class CompileException extends Exception {
        public CompileException(String message) {
            super(message);
        }
    }

    public Program compile(String label, String vertexGlsl, String fragmentGlsl, VertexFormat format) throws CompileException {
        return compile(label, vertexGlsl, fragmentGlsl, format, false);
    }

    public Program compile(String label, String vertexGlsl, String fragmentGlsl, VertexFormat format, boolean regionVariant) throws CompileException {
        return compile(label, vertexGlsl, fragmentGlsl, format, regionVariant, false);
    }

    public Program compile(String label, String vertexGlsl, String fragmentGlsl, VertexFormat format,
                           boolean regionVariant, boolean pulledVariant) throws CompileException {
        return compile(label, vertexGlsl, fragmentGlsl, format, regionVariant, pulledVariant, false);
    }

    private static final Pattern VANILLA_RGSS_BLEND = Pattern.compile(
            "float\\s+blendFactor\\s*=\\s*smoothstep\\s*\\([^;]+\\)\\s*;");
    private static final Pattern VANILLA_RGSS_DUAL_MIP = Pattern.compile(
            "float\\s+mipLevelLow\\s*=\\s*floor\\s*\\(\\s*mipLevelExact\\s*\\)\\s*;[\\s\\S]*?return\\s+mix\\s*\\(\\s*nearestColor\\s*,\\s*rgssColor\\s*,\\s*blendFactor\\s*\\)\\s*;");

    private static String patchVanillaRgss(String glsl) {
        if (!glsl.contains("sampleRGSS") || !glsl.contains("rgssColorLow") || !glsl.contains("rgssColorHigh")) {
            return glsl;
        }
        Matcher dual = VANILLA_RGSS_DUAL_MIP.matcher(glsl);
        if (!dual.find()) return glsl;
        String patched = dual.replaceFirst(Matcher.quoteReplacement("""
                    const vec2 offsets[4] = vec2[](
                    vec2(0.125, 0.375),
                    vec2(-0.125, -0.375),
                    vec2(0.375, -0.125),
                    vec2(-0.375, 0.125)
                    );

                    vec4 rgssColor = vec4(0.0);
                    for (int i = 0; i < 4; ++i) {
                        rgssColor += textureLod(source, uv + offsets[i] * pixelSize, mipLevelExact);
                    }
                    rgssColor *= 0.25;

                    if (blendFactor >= 0.999) return rgssColor;
                    vec4 nearestColor = sampleNearest(source, uv, pixelSize, du, dv, texelScreenSize);
                    return mix(nearestColor, rgssColor, blendFactor);"""));
        Matcher blend = VANILLA_RGSS_BLEND.matcher(patched);
        if (blend.find()) {
            patched = blend.replaceFirst(Matcher.quoteReplacement(
                    blend.group() + "\n    if (blendFactor <= 0.001) return sampleNearest(source, uv, pixelSize, du, dv, texelScreenSize);"));
        }
        return patched;
    }

    private static final Pattern DH_RGBA8_DEFINE = Pattern.compile("(?m)^\\s*#define\\s+DH_RGBA8_FORMATS\\b.*$");
    private static final Pattern DH_FETCH_TEXEL = Pattern.compile(
            "vec4\\s+dh_fetchRecordTexel\\s*\\([^)]*\\)\\s*\\{[^}]*\\}", Pattern.DOTALL);
    private static final Pattern DH_READ_RECORD = Pattern.compile(
            "void\\s+dh_readRecord\\s*\\([^)]*\\)\\s*\\{[\\s\\S]*?^\\}", Pattern.MULTILINE);
    private static final Pattern DH_FRAG_MAIN = Pattern.compile(
            "void\\s+main\\s*\\(\\s*\\)\\s*\\{\\s*fragColor\\s*=\\s*vertexColor\\s*;");
    private static final Pattern DH_SSAO_SPIRAL = Pattern.compile(
            "float\\s+GetSpiralOcclusion\\s*\\([^)]*\\)\\s*\\{[\\s\\S]*?^\\}", Pattern.MULTILINE);
    private static final Pattern DH_SSAO_MAIN_DIST = Pattern.compile(
            "float\\s+distanceFromCamera\\s*=\\s*length\\(viewPos\\);\\s*float\\s+fadeDistance\\s*=\\s*uFadeDistanceInBlocks;\\s*if\\s*\\(distanceFromCamera\\s*<\\s*fadeDistance\\)");
    private static final Pattern DH_SSAO_APPLY_BLUR = Pattern.compile(
            "float\\s+BilateralGaussianBlur\\s*\\([^)]*\\)\\s*\\{[\\s\\S]*?^\\}", Pattern.MULTILINE);
    private static final Pattern DH_TAA_REPROJECT = Pattern.compile(
            "vec2\\s+reprojectDh\\s*\\([^)]*\\)\\s*\\{[\\s\\S]*?^\\}", Pattern.MULTILINE);
    private static final Pattern DH_TAA_FUNC_AND_MAIN = Pattern.compile(
            "vec4\\s+TemporalAntiAlias\\s*\\(\\s*vec4\\s+currentColor\\s*\\)\\s*\\{[\\s\\S]*?void\\s+main\\s*\\(\\s*\\)\\s*\\{[\\s\\S]*?^\\}", Pattern.MULTILINE);
    private static final Pattern DH_SHARPEN_MAIN = Pattern.compile(
            "void\\s+main\\s*\\(\\s*\\)\\s*\\{[\\s\\S]*?^\\}", Pattern.MULTILINE);
    private static final Pattern DH_VANILLA_FADE_MAIN = Pattern.compile(
            "void\\s+main\\s*\\(\\s*\\)\\s*\\{[\\s\\S]*?^\\}", Pattern.MULTILINE);
    private static final Pattern DH_FAR_FADE_MAIN = Pattern.compile(
            "void\\s+main\\s*\\(\\s*\\)\\s*\\{[\\s\\S]*?^\\}", Pattern.MULTILINE);

    private static String patchDhTerrainVertex(String glsl) {
        if (!glsl.contains("uQuadRecords") || !glsl.contains("dh_readRecord")) return glsl;
        String out = DH_RGBA8_DEFINE.matcher(glsl).replaceAll("");
        out = out.replace("uniform sampler2D uQuadRecords;", "uniform usampler2D uQuadRecords;");
        out = DH_FETCH_TEXEL.matcher(out).replaceFirst("vec4 dh_fetchRecordTexel(int texelIndex) { return vec4(0.0); }");
        out = DH_READ_RECORD.matcher(out).replaceFirst(Matcher.quoteReplacement("""
                void dh_readRecord(int recordIndex, out uvec4 firstWords, out uvec4 lastWords)
                {
                    uint r = uint(recordIndex);
                    int x = int((r & 127u) << 1u);
                    int y = int(r >> 7u);
                    firstWords = texelFetch(uQuadRecords, ivec2(x, y), 0);
                    lastWords = texelFetch(uQuadRecords, ivec2(x + 1, y), 0);
                }"""));
        out = out.replace("float(lights/16u)", "float(lights >> 4u)");
        out = out.replace("mod(float(lights), 16.0)", "float(lights & 15u)");
        return out;
    }

    private static String patchDhTerrainFragment(String glsl) {
        if (!glsl.contains("uClipDistance") || !glsl.contains("uBlockAtlas")) return glsl;
        String out = DH_FRAG_MAIN.matcher(glsl).replaceFirst(Matcher.quoteReplacement("""
                void main()
                {
                    if (uClipDistance > 0.0 && dot(vertexWorldPos, vertexWorldPos) <= uClipDistance * uClipDistance) {
                        discard;
                    }
                    fragColor = vertexColor;"""));
        out = out.replace("float(vTextureTileId % 256u), float(vTextureTileId / 256u)",
                "float(vTextureTileId & 255u), float(vTextureTileId >> 8u)");
        out = out.replace("pow(lum * 2.0 - 1.0, 2.0)", "((lum * 2.0 - 1.0) * (lum * 2.0 - 1.0))");
        return out;
    }

    private static String patchDhHalfResSsao(String glsl) {
        String out = glsl
                .replace("vec3 calcViewPosition(", "vec2 dx_uv;\nvec3 calcViewPosition(")
                .replace("vec4(texCoord.xy, fragmentDepth, 1.0)", "vec4(dx_uv, fragmentDepth, 1.0)")
                .replace("float fragmentDepth = textureLod(uDhDepthTexture, texCoord, 0).r;", """
                        vec2 dx_size = vec2(textureSize(uDhDepthTexture, 0));
                            ivec2 dx_texel = ivec2(texCoord * dx_size - 0.25);
                            dx_uv = (vec2(dx_texel) + 0.5) / dx_size;
                            float fragmentDepth = texelFetch(uDhDepthTexture, dx_texel, 0).r;""")
                .replace("fragColor = vec4(vec3(1.0 - occlusion), 1.0);", """
                        uint dx_d = uint(clamp(fragmentDepth, 0.0, 1.0) * 16777215.0);
                            fragColor = vec4(1.0 - occlusion, vec3(uvec3(dx_d >> 16u, (dx_d >> 8u) & 255u, dx_d & 255u)) / 255.0);""");
        out = out.replace("float dither = InterleavedGradientNoise(gl_FragCoord.xy);", """
                uvec2 dx_q = uvec2(gl_FragCoord.xy) & 3u;
                    uint dx_x = dx_q.x ^ dx_q.y;
                    float dither = float(((dx_x & 1u) << 3u) | ((dx_q.y & 1u) << 2u) | (dx_x & 2u) | (dx_q.y >> 1u)) / 16.0;""");
        if (!out.contains("dx_uv = ") || !out.contains("vec4(dx_uv") || !out.contains("vec3(uvec3(dx_d")) {
            DX11Mod.LOGGER.warn("[Directium] Half-res DH SSAO: unknown DH shader version, turn dx11mod.dhHalfResSsao off");
        }
        return out;
    }

    private static final String DH_HALF_SSAO_BLUR = """
            float BilateralGaussianBlur(const in vec2 texcoord, const in float linearDepth, const in float g_sigmaV)
            {
                ivec2 p = ivec2(gl_FragCoord.xy);
                ivec2 maxP = textureSize(uSourceDepthTexture, 0) - ivec2(1);
                ivec2 maxH = textureSize(uSourceColorTexture, 0) - ivec2(1);
                ivec2 h = p >> 1;
                float c = texelFetch(uSourceDepthTexture, p, 0).r;
                float l = c - texelFetch(uSourceDepthTexture, ivec2(max(p.x - 1, 0), p.y), 0).r;
                float r = texelFetch(uSourceDepthTexture, ivec2(min(p.x + 1, maxP.x), p.y), 0).r - c;
                float d = c - texelFetch(uSourceDepthTexture, ivec2(p.x, max(p.y - 1, 0)), 0).r;
                float u = texelFetch(uSourceDepthTexture, ivec2(p.x, min(p.y + 1, maxP.y)), 0).r - c;
                vec2 grad = vec2(abs(l) < abs(r) ? l : r, abs(d) < abs(u) ? d : u);
                float toBlocks = linearDepth * linearDepth * (uFarClipPlane - uNearClipPlane) / (uNearClipPlane * uFarClipPlane);
                float invS = -1.44269504 / (2.0 * (g_sigmaV * g_sigmaV));
                float accum = 0.0;
                float total = 0.0;
                for (int iy = -1; iy <= 2; iy++)
                {
                    for (int ix = -1; ix <= 2; ix++)
                    {
                        ivec2 q = clamp(h + ivec2(ix, iy), ivec2(0), maxH);
                        vec4 s = texelFetch(uSourceColorTexture, q, 0);
                        float sd = dot(s.gba, vec3(255.0 * 65536.0, 255.0 * 256.0, 255.0)) / 16777215.0;
                        float diff = (sd - c - dot(grad, vec2(q * 2 - p))) * toBlocks;
                        float weight = exp2(diff * diff * invS);
                        accum += weight * s.r;
                        total += weight;
                    }
                }
                return total <= 1.e-4 ? 1.0 : (accum / total);
            }""";

    private static String patchDhFragment(String glsl) {
        if (glsl.contains("uClipDistance") && glsl.contains("uBlockAtlas")) {
            return patchDhTerrainFragment(glsl);
        }
        if (glsl.contains("GetSpiralOcclusion") && glsl.contains("uDhDepthTexture")) {
            String out = DH_SSAO_SPIRAL.matcher(glsl).replaceFirst(Matcher.quoteReplacement("""
                    float GetSpiralOcclusion(const in vec2 uv, const in vec3 viewPos, const in vec3 viewNormal)
                    {
                        float dither = InterleavedGradientNoise(gl_FragCoord.xy);
                        float rotatePhase = dither * TAU;
                        int count = clamp(uSampleCount, 1, SAMPLE_MAX);
                        float rStep = uRadius / float(count);
                        float invRadius = 1.0 / uRadius;
                        const float C_GA = -0.73736888;
                        const float S_GA =  0.67549029;
                        vec2 dir = vec2(sin(rotatePhase), cos(rotatePhase));
                        vec4 baseClip = uProj * vec4(viewPos.x, viewPos.y, viewPos.z - 0.1, 1.0);
                        vec4 projCol0 = uProj[0];
                        vec4 projCol1 = uProj[1];
                        float ao = 0.0;
                        int sampleCount = 0;
                        float radius = rStep;
                        for (int i = 0; i < count; i++)
                        {
                            vec2 offset = dir * radius;
                            dir = vec2(dir.x * C_GA + dir.y * S_GA, dir.y * C_GA - dir.x * S_GA);
                            radius += rStep;
                            vec4 clip4 = baseClip + projCol0 * offset.x + projCol1 * offset.y;
                            vec3 sampleClipPos = saturate((clip4.xyz / clip4.w) * 0.5 + 0.5);
                            float sampleClipDepth = textureLod(uDhDepthTexture, sampleClipPos.xy, 0.0).r;
                            if (sampleClipDepth >= 1.0 - EPSILON)
                            {
                                continue;
                            }
                            vec4 ndc = uDepthIsZeroToPositiveOne
                                ? vec4(sampleClipPos.xy * 2.0 - 1.0, sampleClipDepth, 1.0)
                                : vec4(sampleClipPos * 2.0 - 1.0, 1.0);
                            vec4 sView4 = uInvProj * ndc;
                            vec3 diff = (sView4.xyz / sView4.w) - viewPos;
                            float distSq = dot(diff, diff);
                            if (distSq <= 1e-12)
                            {
                                continue;
                            }
                            float invDist = inversesqrt(distSq);
                            float sampleDist = distSq * invDist;
                            float sampleNoLm = max(dot(viewNormal, diff) * invDist - uBias, 0.0);
                            ao += sampleNoLm * (1.0 - saturate(sampleDist * invRadius));
                            sampleCount++;
                        }
                        ao /= float(max(sampleCount, 1));
                        ao = smoothstep(0.0, uStrength, ao);
                        return ao * (1.0 - uMinLight);
                    }"""));
            out = DH_SSAO_MAIN_DIST.matcher(out).replaceFirst(Matcher.quoteReplacement("""
                    float fadeDistance = uFadeDistanceInBlocks;
                    if (dot(viewPos, viewPos) < fadeDistance * fadeDistance)"""));
            if (out.contains("dot(viewPos, viewPos) < fadeDistance * fadeDistance")) {
                out = out.replace("vec3 viewNormal = cross(dFdx(viewPos.xyz), dFdy(viewPos.xyz));",
                        "float distanceFromCamera = length(viewPos);\n            vec3 viewNormal = cross(dFdx(viewPos.xyz), dFdy(viewPos.xyz));");
            }
            return DhCompat.HALF_RES_SSAO ? patchDhHalfResSsao(out) : out;
        }
        if (glsl.contains("BilateralGaussianBlur") && glsl.contains("uBlurRadius")) {
            if (DhCompat.HALF_RES_SSAO) {
                return DH_SSAO_APPLY_BLUR.matcher(glsl).replaceFirst(Matcher.quoteReplacement(DH_HALF_SSAO_BLUR));
            }
            return DH_SSAO_APPLY_BLUR.matcher(glsl).replaceFirst(Matcher.quoteReplacement("""
                    float BilateralGaussianBlur(const in vec2 texcoord, const in float linearDepth, const in float g_sigmaV)
                    {
                        ivec2 viewI = ivec2(uViewSize);
                        ivec2 maxP = viewI - ivec2(1);
                        ivec2 p = ivec2(gl_FragCoord.xy);
                        ivec2 srcSize = textureSize(uSourceColorTexture, 0);
                        bool sameRes = (srcSize.x == viewI.x && srcSize.y == viewI.y);
                        vec2 pixelSize = 1.0 / uViewSize;
                        float nf = uNearClipPlane * uFarClipPlane;
                        float nmf = uNearClipPlane - uFarClipPlane;
                        float inv2s2Log2e = -1.44269504 / (2.0 * (g_sigmaV * g_sigmaV));
                        float accum = 0.0;
                        float total = 0.0;
                        if (uBlurRadius == 2)
                        {
                            const float gw[3] = float[3](1.0, 0.82257756, 0.45783336);
                            float centerDepth = texelFetch(uSourceDepthTexture, p, 0).r;
                            if (sameRes)
                            {
                                for (int iy = -2; iy <= 2; iy++)
                                {
                                    float fy = gw[abs(iy)];
                                    int sy = clamp(p.y + iy, 0, maxP.y);
                                    for (int ix = -2; ix <= 2; ix++)
                                    {
                                        int sx = clamp(p.x + ix, 0, maxP.x);
                                        float sd = texelFetch(uSourceDepthTexture, ivec2(sx, sy), 0).r;
                                        float fv = 1.0;
                                        if (sd != centerDepth)
                                        {
                                            float sLin = nf / (sd * nmf + uFarClipPlane);
                                            float d = sLin - linearDepth;
                                            fv = exp2((d * d) * inv2s2Log2e);
                                        }
                                        float weight = (fy * gw[abs(ix)]) * fv;
                                        accum += weight * texelFetch(uSourceColorTexture, ivec2(sx, sy), 0).r;
                                        total += weight;
                                    }
                                }
                            }
                            else
                            {
                                for (int iy = -2; iy <= 2; iy++)
                                {
                                    float fy = gw[abs(iy)];
                                    int sy = clamp(p.y + iy, 0, maxP.y);
                                    float uvY = (float(sy) + 0.5) * pixelSize.y;
                                    for (int ix = -2; ix <= 2; ix++)
                                    {
                                        int sx = clamp(p.x + ix, 0, maxP.x);
                                        float sd = texelFetch(uSourceDepthTexture, ivec2(sx, sy), 0).r;
                                        float fv = 1.0;
                                        if (sd != centerDepth)
                                        {
                                            float sLin = nf / (sd * nmf + uFarClipPlane);
                                            float d = sLin - linearDepth;
                                            fv = exp2((d * d) * inv2s2Log2e);
                                        }
                                        float weight = (fy * gw[abs(ix)]) * fv;
                                        accum += weight * textureLod(uSourceColorTexture, vec2((float(sx) + 0.5) * pixelSize.x, uvY), 0.0).r;
                                        total += weight;
                                    }
                                }
                            }
                        }
                        else
                        {
                            int radius = clamp(uBlurRadius, 1, 3);
                            float invSp = -1.44269504 / (2.0 * (1.6 * 1.6));
                            for (int iy = -radius; iy <= radius; iy++)
                            {
                                float fy = exp2(float(iy * iy) * invSp);
                                int sy = clamp(p.y + iy, 0, maxP.y);
                                float uvY = (float(sy) + 0.5) * pixelSize.y;
                                for (int ix = -radius; ix <= radius; ix++)
                                {
                                    int sx = clamp(p.x + ix, 0, maxP.x);
                                    float sampleValue = sameRes
                                        ? texelFetch(uSourceColorTexture, ivec2(sx, sy), 0).r
                                        : textureLod(uSourceColorTexture, vec2((float(sx) + 0.5) * pixelSize.x, uvY), 0.0).r;
                                    float sd = texelFetch(uSourceDepthTexture, ivec2(sx, sy), 0).r;
                                    float sLin = nf / (sd * nmf + uFarClipPlane);
                                    float d = sLin - linearDepth;
                                    float weight = (fy * exp2(float(ix * ix) * invSp)) * exp2((d * d) * inv2s2Log2e);
                                    accum += weight * sampleValue;
                                    total += weight;
                                }
                            }
                        }
                        return total <= 1.e-4 ? 1.0 : (accum / total);
                    }"""));
        }
        if (glsl.contains("TemporalAntiAlias") && glsl.contains("uHistoryColorSampler")) {
            String out = DH_TAA_REPROJECT.matcher(glsl).replaceFirst(Matcher.quoteReplacement("""
                    vec2 reprojectDh(float fragmentDepth, mat4 invMvmProj)
                    {
                        vec4 ndc = calcNdc(fragmentDepth, invMvmProj);
                        vec4 viewPosPrev = invMvmProj * ndc;
                        viewPosPrev /= viewPosPrev.w;
                        vec4 previousPosition = uDhPrevProjMvm * (viewPosPrev + vec4(uCameraOffsetX, uCameraOffsetY, uCameraOffsetZ, 0.0));
                        return (previousPosition.xy / previousPosition.w) * 0.5 + 0.5;
                    }"""));
            return DH_TAA_FUNC_AND_MAIN.matcher(out).replaceFirst(Matcher.quoteReplacement("""
                    vec4 TemporalAntiAlias(vec4 currentColor, float dhDepth)
                    {
                        vec2 prvCoord = reprojectDh(dhDepth, uDhInvMvmProj);
                        vec4 historyColor = textureLod(uHistoryColorSampler, prvCoord, 0.0);
                        if (historyColor.r == 0.0 && historyColor.g == 0.0 && historyColor.b == 0.0)
                        {
                            return currentColor;
                        }
                        float blendFactor = 0.0;
                        if (prvCoord.x > 0.0 && prvCoord.x < 1.0 && prvCoord.y > 0.0 && prvCoord.y < 1.0)
                        {
                            vec2 velocity = (texCoord - prvCoord) * vec2(uViewWidth, uViewHeight);
                            blendFactor = exp(-length(velocity)) * 0.6 + 0.3;
                        }
                        vec2 viewInverse = vec2(1.0 / uViewWidth, 1.0 / uViewHeight);
                        vec4 neighborClampColor = neighborClamp(currentColor, historyColor, viewInverse);
                        vec4 resultColor = mix(currentColor, neighborClampColor, blendFactor);
                        if (!uOutputCoverage)
                        {
                            resultColor.a = currentColor.a;
                        }
                        return resultColor;
                    }
                    void main()
                    {
                        vec4 currentColor = getCurrentColor(texCoord);
                        float dhDepth = textureLod(uCurrentDepthSampler, texCoord, 0.0).r;
                        if (!uOutputCoverage && currentColor.a == 0.0)
                        {
                            bool isSky = uIsReverseZDepth ? (dhDepth == 0.0) : (dhDepth == 1.0);
                            if (isSky)
                            {
                                fragColor = currentColor;
                                return;
                            }
                        }
                        fragColor = TemporalAntiAlias(currentColor, dhDepth);
                    }"""));
        }
        if (glsl.contains("SharpenFilter") && glsl.contains("uCasAmount")) {
            String out = glsl.replace("texture(uCurrentColorSampler,", "textureLod(uCurrentColorSampler,")
                    .replace("textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(-1, -1))",
                            "textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(-1, -1), 0.0)")
                    .replace("textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(0, -1))",
                            "textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(0, -1), 0.0)")
                    .replace("textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(1, -1))",
                            "textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(1, -1), 0.0)")
                    .replace("textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(-1, 0))",
                            "textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(-1, 0), 0.0)")
                    .replace("textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(1, 0))",
                            "textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(1, 0), 0.0)")
                    .replace("textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(-1, 1))",
                            "textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(-1, 1), 0.0)")
                    .replace("textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(0, 1))",
                            "textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(0, 1), 0.0)")
                    .replace("textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(1, 1))",
                            "textureLod(uCurrentColorSampler, textureCoord + texOffset * vec2(1, 1), 0.0)")
                    .replace("textureLod(uCurrentColorSampler, texCoord)",
                            "textureLod(uCurrentColorSampler, texCoord, 0.0)")
                    .replace("vec3 rcpMxRGB = 1.0 / mxRGB;",
                            "vec3 rcpMxRGB = 1.0 / max(mxRGB, vec3(1e-5));");
            return DH_SHARPEN_MAIN.matcher(out).replaceFirst(Matcher.quoteReplacement("""
                    void main()
                    {
                        vec4 sourceColor = textureLod(uCurrentColorSampler, texCoord, 0.0);
                        if (sourceColor.a == 0.0)
                        {
                            fragColor = sourceColor;
                            return;
                        }
                        fragColor = vec4(SharpenFilter(sourceColor.rgb, texCoord), sourceColor.a);
                    }"""));
        }
        if (glsl.contains("uCombinedMcDhColorTexture") && glsl.contains("uStartFadeBlockDistance")) {
            return DH_VANILLA_FADE_MAIN.matcher(glsl).replaceFirst(Matcher.quoteReplacement("""
                    void main()
                    {
                        if (uOnlyRenderLods)
                        {
                            fragColor = textureLod(uDhColorTexture, texCoord, 0.0);
                            return;
                        }
                        vec4 combinedMcDhColor = textureLod(uCombinedMcDhColorTexture, texCoord, 0.0);
                        float mcFragmentDepth = textureLod(uMcDepthTexture, texCoord, 0.0).r;
                        bool isGround = uIsMcReverseZDepth ? (mcFragmentDepth > 0.0) : (mcFragmentDepth < 1.0);
                        if (!isGround)
                        {
                            fragColor = vec4(combinedMcDhColor.rgb, 0.0);
                            return;
                        }
                        float dhFragmentDepth = textureLod(uDhDepthTexture, texCoord, 0.0).r;
                        vec3 dhVertexWorldPos = calcViewPosition(dhFragmentDepth, uDhInvMvmProj);
                        if (dhVertexWorldPos.y > uMaxLevelHeight)
                        {
                            fragColor = vec4(combinedMcDhColor.rgb, 0.0);
                            return;
                        }
                        vec3 mcVertexWorldPos = calcViewPosition(mcFragmentDepth, uMcInvMvmProj);
                        float mcFragmentDistance = length(mcVertexWorldPos.xzy);
                        if (mcFragmentDistance <= uStartFadeBlockDistance)
                        {
                            fragColor = vec4(combinedMcDhColor.rgb, 1.0);
                            return;
                        }
                        vec4 dhColor = textureLod(uDhColorTexture, texCoord, 0.0);
                        if (dhColor.a == 0.0)
                        {
                            dhColor = combinedMcDhColor;
                        }
                        float fadeStep = smoothstep(uStartFadeBlockDistance, uEndFadeBlockDistance, mcFragmentDistance);
                        fragColor = mix(combinedMcDhColor, dhColor, fadeStep);
                        fragColor.a = 1.0;
                    }"""));
        }
        if (glsl.contains("uMcColorTexture") && glsl.contains("uDhDepthTexture") && glsl.contains("uEndFadeBlockDistance")) {
            return DH_FAR_FADE_MAIN.matcher(glsl).replaceFirst(Matcher.quoteReplacement("""
                    void main()
                    {
                        vec4 combinedMcDhColor = textureLod(uMcColorTexture, texCoord, 0.0);
                        vec4 dhColor = textureLod(uDhColorTexture, texCoord, 0.0);
                        if (dhColor.a == 0.0)
                        {
                            fragColor = vec4(combinedMcDhColor.rgb, 1.0);
                            return;
                        }
                        float dhFragmentDepth = textureLod(uDhDepthTexture, texCoord, 0.0).r;
                        vec3 dhVertexWorldPos = calcViewPosition(dhFragmentDepth, uDhInvMvmProj);
                        float dhFragmentDistance = length(dhVertexWorldPos.xzy);
                        float fadeStep = smoothstep(uEndFadeBlockDistance, uStartFadeBlockDistance, dhFragmentDistance);
                        fragColor = mix(combinedMcDhColor, dhColor, fadeStep);
                        fragColor.a = 1.0;
                    }"""));
        }
        return glsl;
    }

    public Program compile(String label, String vertexGlsl, String fragmentGlsl, VertexFormat format,
                           boolean regionVariant, boolean pulledVariant, boolean entityVariant) throws CompileException {
        if (label != null && label.startsWith("distanthorizons:")) {
            vertexGlsl = patchDhTerrainVertex(vertexGlsl);
            fragmentGlsl = patchDhFragment(fragmentGlsl);
        }
        if (entityVariant) vertexGlsl = patchEntityVertex(vertexGlsl);
        vertexGlsl = patchUnalignedFloats(vertexGlsl, format);
        boolean terrainShaders = CHUNK_SECTION_BLOCK.matcher(vertexGlsl).find() && CHUNK_SECTION_BLOCK.matcher(fragmentGlsl).find();
        if (terrainShaders && samplerSlots.get() == null) fragmentGlsl = patchVanillaRgss(fragmentGlsl);
        boolean compactTerrain = false;
        if (terrainShaders && TerrainMesh.ENABLED && format.getElementAttributeNames().equals(BLOCK_ATTRIBUTES)) {
            String patched = patchCompactTerrain(vertexGlsl);
            compactTerrain = patched != null;
            if (patched != null) vertexGlsl = patched;
            if (samplerSlots.get() == null) TerrainMesh.shadersReady = compactTerrain;
        }
        if (pulledVariant) {
            if (!terrainShaders || !compactTerrain) throw new CompileException(label + ": pulled variant needs compact terrain shaders");
            vertexGlsl = patchPulledVertex(vertexGlsl);
            if (samplerSlots.get() != null) vertexGlsl = patchPackTerrain(vertexGlsl);
            fragmentGlsl = patchChunkSectionFragment(fragmentGlsl);
        } else if (regionVariant) {
            if (!terrainShaders || !compactTerrain) throw new CompileException(label + ": region variant needs compact terrain shaders");
            vertexGlsl = patchRegionVertex(vertexGlsl);
            fragmentGlsl = patchChunkSectionFragment(fragmentGlsl);
        } else if (BATCH_CHUNK_SECTIONS && terrainShaders) {
            vertexGlsl = patchChunkSectionVertex(vertexGlsl);
            fragmentGlsl = patchChunkSectionFragment(fragmentGlsl);
        }
        ByteBuffer vsSpirv = glslToSpirv(label + ".vsh", vertexGlsl, shaderc_glsl_vertex_shader);
        ByteBuffer fsSpirv = null;
        try {
            fsSpirv = glslToSpirv(label + ".fsh", fragmentGlsl, shaderc_glsl_fragment_shader);

            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer pContext = stack.mallocPointer(1);
                checkSpvc(spvc_context_create(pContext), NULL, "spvc_context_create");
                long context = pContext.get(0);
                try {
                    long vs = createHlslCompiler(context, vsSpirv, true);
                    long fs = createHlslCompiler(context, fsSpirv, false);

                Map<String, Integer> cbuffers = new LinkedHashMap<>();
                if (samplerSlots.get() != null) cbuffers.put(GLOBALS_CBUFFER, 0);
                Map<String, Integer> textures = new LinkedHashMap<>();
                int[] stageMasks = new int[6];
                assignResources(vs, cbuffers, textures, stageMasks, 0);
                assignResources(fs, cbuffers, textures, stageMasks, 3);
                if (samplerSlots.get() != null) {
                    stageMasks[0] |= 1;
                    stageMasks[3] |= 1;
                }
                Map<String, Integer> samplers = new LinkedHashMap<>();
                java.util.function.ToIntFunction<String> sharedSamplers = samplerSlots.get();
                if (sharedSamplers != null) {
                    shareSamplers(vs, 0 , textures, sharedSamplers, samplers);
                    shareSamplers(fs, 4 , textures, sharedSamplers, samplers);
                }
                Map<String, Integer> layout = uniformLayout.get();
                if (layout != null && !reflectBlock(vs, dev.dx11mod.api.GlslUniformBlock.NAME, layout)) {
                    reflectBlock(fs, dev.dx11mod.api.GlslUniformBlock.NAME, layout);
                }
                if (layout != null) layout.putIfAbsent(UNIFORM_BLOCK_SIZE, 0);

                Map<String, Integer> varyings = new HashMap<>();
                List<SpvcReflectedResource> fsInputs = sortedByLocation(fs, resources(fs, SPVC_RESOURCE_TYPE_STAGE_INPUT));
                for (SpvcReflectedResource input : fsInputs) {
                    int location = varyings.size();
                    varyings.put(input.nameString(), location);
                    spvc_compiler_set_decoration(fs, input.id(), SPV_DECORATION_LOCATION, location);
                }
                int nextVarying = varyings.size();
                for (SpvcReflectedResource output : sortedByLocation(vs, resources(vs, SPVC_RESOURCE_TYPE_STAGE_OUTPUT))) {
                    Integer location = varyings.get(output.nameString());
                    spvc_compiler_set_decoration(vs, output.id(), SPV_DECORATION_LOCATION, location != null ? location : nextVarying++);
                }

                List<String> attributeNames = format.getElementAttributeNames();
                List<VertexInput> vertexInputs = new ArrayList<>();
                int nextMissing = FIRST_MISSING_ATTRIBUTE_LOCATION;
                int nextRaw = FIRST_MISSING_ATTRIBUTE_LOCATION + 1;
                for (SpvcReflectedResource input : resources(vs, SPVC_RESOURCE_TYPE_STAGE_INPUT)) {
                    String name = input.nameString();
                    int rawAt = name.lastIndexOf(RAW_SUFFIX);
                    int sectionRow = SECTION_INPUTS.indexOf(name);
                    int compactField = compactTerrain ? COMPACT_INPUTS.indexOf(name) : -1;
                    int rawByte = compactField >= 0 ? compactField : sectionRow >= 0 ? sectionRow : rawAt >= 0 ? name.charAt(name.length() - 1) - '0' : -1;
                    int formatIndex = name.equals(REGION_SLOT_INPUT) ? REGION_SLOT_FORMAT_INDEX
                            : name.equals(PULL_INSTANCE_INPUT) ? PULL_INSTANCE_FORMAT_INDEX
                            : name.equals(ENTITY_INSTANCE_INPUT) ? ENTITY_INSTANCE_FORMAT_INDEX
                            : compactField >= 0 ? COMPACT_FORMAT_INDEX : sectionRow >= 0 ? SECTION_BASE_FORMAT_INDEX
                            : attributeNames.indexOf(rawAt >= 0 ? name.substring(0, rawAt) : name);
                    int location = formatIndex == SECTION_BASE_FORMAT_INDEX || formatIndex == COMPACT_FORMAT_INDEX
                            || formatIndex == REGION_SLOT_FORMAT_INDEX || formatIndex == PULL_INSTANCE_FORMAT_INDEX
                            || formatIndex == ENTITY_INSTANCE_FORMAT_INDEX || rawByte >= 0 ? nextRaw++
                            : formatIndex < 0 ? nextMissing-- : formatIndex;
                    spvc_compiler_set_decoration(vs, input.id(), SPV_DECORATION_LOCATION, location);
                    int baseType = spvc_type_get_basetype(spvc_compiler_get_type_handle(vs, input.type_id()));
                    boolean integer = baseType == SPVC_BASETYPE_INT32 || baseType == SPVC_BASETYPE_UINT32
                            || baseType == SPVC_BASETYPE_INT16 || baseType == SPVC_BASETYPE_UINT16
                            || baseType == SPVC_BASETYPE_INT8 || baseType == SPVC_BASETYPE_UINT8;
                    vertexInputs.add(new VertexInput(name, location, formatIndex, integer, rawByte));
                }

                String vsHlsl = emitHlsl(context, vs);
                String psHlsl = emitHlsl(context, fs);
                ByteBuffer vsBytecodeNative = null;
                if (sharedSamplers != null) {
                    vsHlsl = mergeSharedSamplers(vsHlsl);
                    psHlsl = mergeSharedSamplers(psHlsl);
                } else {
                    long vsNative = createHlslCompiler(context, vsSpirv, true, false);
                    for (SpvcReflectedResource ubo : resources(vsNative, SPVC_RESOURCE_TYPE_UNIFORM_BUFFER)) {
                        String uName = spvc_compiler_get_name(vsNative, ubo.base_type_id());
                        if (uName == null || uName.isEmpty()) uName = ubo.nameString();
                        Integer slot = cbuffers.get(uName);
                        if (slot != null) {
                            spvc_compiler_set_decoration(vsNative, ubo.id(), SPV_DECORATION_DESCRIPTOR_SET, 0);
                            spvc_compiler_set_decoration(vsNative, ubo.id(), SPV_DECORATION_BINDING, slot);
                        }
                    }
                    for (SpvcReflectedResource img : resources(vsNative, SPVC_RESOURCE_TYPE_SAMPLED_IMAGE)) {
                        Integer slot = textures.get(img.nameString());
                        if (slot != null) {
                            spvc_compiler_set_decoration(vsNative, img.id(), SPV_DECORATION_DESCRIPTOR_SET, 0);
                            spvc_compiler_set_decoration(vsNative, img.id(), SPV_DECORATION_BINDING, slot);
                        }
                    }
                    for (SpvcReflectedResource ssbo : resources(vsNative, SPVC_RESOURCE_TYPE_STORAGE_BUFFER)) {
                        String sName = spvc_compiler_get_name(vsNative, ssbo.base_type_id());
                        if (sName == null || sName.isEmpty()) sName = ssbo.nameString();
                        Integer slot = textures.get(sName);
                        if (slot != null) {
                            spvc_compiler_set_decoration(vsNative, ssbo.id(), SPV_DECORATION_DESCRIPTOR_SET, 0);
                            spvc_compiler_set_decoration(vsNative, ssbo.id(), SPV_DECORATION_BINDING, slot);
                        }
                    }
                    int nextVaryingNative = varyings.size();
                    for (SpvcReflectedResource output : sortedByLocation(vsNative, resources(vsNative, SPVC_RESOURCE_TYPE_STAGE_OUTPUT))) {
                        Integer location = varyings.get(output.nameString());
                        spvc_compiler_set_decoration(vsNative, output.id(), SPV_DECORATION_LOCATION, location != null ? location : nextVaryingNative++);
                    }
                    for (SpvcReflectedResource input : resources(vsNative, SPVC_RESOURCE_TYPE_STAGE_INPUT)) {
                        String inName = input.nameString();
                        for (int k = 0; k < vertexInputs.size(); k++) {
                            VertexInput vi = vertexInputs.get(k);
                            if (vi.name().equals(inName)) {
                                spvc_compiler_set_decoration(vsNative, input.id(), SPV_DECORATION_LOCATION, vi.location());
                                break;
                            }
                        }
                    }
                    String vsHlslNative = emitHlsl(context, vsNative);
                    vsBytecodeNative = compileHlsl(label + ".native.vs.hlsl", vsHlslNative, "main", "vs_5_0");
                }
                if (packKind.get() == PackKind.FULLSCREEN) psHlsl = rewriteImplicitSamples(psHlsl);
                if (Boolean.getBoolean("dx11mod.dumpHlsl")) System.out.println("=== " + label + " VS\n" + vsHlsl);
                String dumpDir = System.getProperty("dx11mod.dumpHlslDir");
                if (dumpDir != null) {
                    try {
                        java.nio.file.Path dir = java.nio.file.Path.of(dumpDir);
                        java.nio.file.Files.createDirectories(dir);
                        String file = label.replaceAll("[^A-Za-z0-9_.-]", "_");
                        java.nio.file.Files.writeString(dir.resolve(file + ".vs.hlsl"), vsHlsl);
                        java.nio.file.Files.writeString(dir.resolve(file + ".ps.hlsl"), psHlsl);
                    } catch (java.io.IOException ignored) {
                    }
                }
                ByteBuffer vsBytecode = compileHlsl(label + ".vs.hlsl", vsHlsl, "main", "vs_5_0");
                ByteBuffer psBytecode = compileHlsl(label + ".ps.hlsl", psHlsl, "main", "ps_5_0");
                return new Program(vsBytecode, psBytecode, cbuffers, textures, vertexInputs, compactTerrain, samplers,
                        stageMasks[0], stageMasks[3], stageMasks[1], stageMasks[4], stageMasks[2], stageMasks[5],
                        vsBytecodeNative);
                } finally {
                    spvc_context_destroy(context);
                }
            }
        } finally {
            if (vsSpirv != null) memFree(vsSpirv);
            if (fsSpirv != null) memFree(fsSpirv);
        }
    }

    private static boolean reflectBlock(long compiler, String name, Map<String, Integer> layout) {
        for (SpvcReflectedResource ubo : resources(compiler, SPVC_RESOURCE_TYPE_UNIFORM_BUFFER)) {
            int typeId = ubo.base_type_id();
            if (!name.equals(spvc_compiler_get_name(compiler, typeId))) continue;
            long type = spvc_compiler_get_type_handle(compiler, typeId);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                java.nio.IntBuffer offset = stack.mallocInt(1);
                for (int i = 0, n = spvc_type_get_num_member_types(type); i < n; i++) {
                    spvc_compiler_type_struct_member_offset(compiler, type, i, offset);
                    layout.put(spvc_compiler_get_member_name(compiler, typeId, i), offset.get(0));
                }
                PointerBuffer size = stack.mallocPointer(1);
                spvc_compiler_get_declared_struct_size(compiler, type, size);
                layout.put(UNIFORM_BLOCK_SIZE, (int) size.get(0));
            }
            return true;
        }
        return false;
    }

    private String preprocess(String name, String source, int kind) throws CompileException {
        ByteBuffer text = memUTF8(source, false), file = memUTF8(name), entry = memUTF8("main");
        long result;
        try {
            result = shaderc_compile_into_preprocessed_text(compiler, text, kind, file, entry, options);
        } finally {
            memFree(text);
            memFree(file);
            memFree(entry);
        }
        try {
            if (result == NULL) throw new CompileException(name + ": shaderc returned no result");
            if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                throw new CompileException(name + ": " + shaderc_result_get_error_message(result));
            }
            return memUTF8(shaderc_result_get_bytes(result));
        } finally {
            if (result != NULL) shaderc_result_release(result);
        }
    }

    private static final Pattern OLD_VERSION = Pattern.compile("#version\\s+1[0-9]0\\b(\\s+core)?");
    private static final Pattern FRAG_COORD_LOCATION = Pattern.compile(
            "layout\\s*\\(\\s*location\\s*=\\s*\\d+\\s*\\)\\s*(in\\s+vec4\\s+gl_FragCoord\\s*;)");

    private ByteBuffer glslToSpirv(String name, String source, int kind) throws CompileException {
        source = OLD_VERSION.matcher(source).replaceFirst("#version 330");
        if (source.contains("gl_FragCoord")) {
            source = FRAG_COORD_LOCATION.matcher(source).replaceAll("$1");
        }
        ByteBuffer text = memUTF8(source, false), file = memUTF8(name), entry = memUTF8("main");
        long result;
        try {
            result = shaderc_compile_into_spv(compiler, text, kind, file, entry, options);
        } finally {
            memFree(text);
            memFree(file);
            memFree(entry);
        }
        try {
            if (result == NULL) throw new CompileException(name + ": shaderc returned no result");
            if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                throw new CompileException(name + ": " + shaderc_result_get_error_message(result));
            }
            ByteBuffer bytes = shaderc_result_get_bytes(result);
            ByteBuffer copy = memAlloc(bytes.remaining());
            memCopy(bytes, copy);
            return copy;
        } finally {
            if (result != NULL) shaderc_result_release(result);
        }
    }

    private static long createHlslCompiler(long context, ByteBuffer spirv, boolean vertex) throws CompileException {
        return createHlslCompiler(context, spirv, vertex, true);
    }

    private static long createHlslCompiler(long context, ByteBuffer spirv, boolean vertex, boolean flipVertexY) throws CompileException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pIr = stack.mallocPointer(1);
            checkSpvc(spvc_context_parse_spirv(context, spirv.asIntBuffer(), spirv.remaining() / 4, pIr), context, "parse SPIR-V");
            PointerBuffer pCompiler = stack.mallocPointer(1);
            checkSpvc(spvc_context_create_compiler(context, SPVC_BACKEND_HLSL, pIr.get(0), SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, pCompiler), context, "create HLSL compiler");
            long compiler = pCompiler.get(0);
            installHlslOptions(compiler, vertex, flipVertexY);
            return compiler;
        }
    }

    private static void installHlslOptions(long compiler, boolean vertex, boolean flipVertexY) throws CompileException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pOptions = stack.mallocPointer(1);
            checkSpvc(spvc_compiler_create_compiler_options(compiler, pOptions), NULL, "create options");
            long options = pOptions.get(0);
            spvc_compiler_options_set_uint(options, SPVC_COMPILER_OPTION_HLSL_SHADER_MODEL, 50);
            spvc_compiler_options_set_bool(options, SPVC_COMPILER_OPTION_HLSL_POINT_SIZE_COMPAT, true);
            if (vertex) {
                spvc_compiler_options_set_bool(options, SPVC_COMPILER_OPTION_FIXUP_DEPTH_CONVENTION, true);
                spvc_compiler_options_set_bool(options, SPVC_COMPILER_OPTION_FLIP_VERTEX_Y, flipVertexY);
            }
            checkSpvc(spvc_compiler_install_compiler_options(compiler, options), NULL, "install options");
        }
    }

    private static void assignResources(long compiler, Map<String, Integer> cbuffers, Map<String, Integer> textures) {
        assignResources(compiler, cbuffers, textures, null, 0);
    }

    private static void assignResources(long compiler, Map<String, Integer> cbuffers, Map<String, Integer> textures,
                                        int @org.jspecify.annotations.Nullable [] stageMasks, int base) {
        for (SpvcReflectedResource ubo : resources(compiler, SPVC_RESOURCE_TYPE_UNIFORM_BUFFER)) {
            String name = spvc_compiler_get_name(compiler, ubo.base_type_id());
            if (name == null || name.isEmpty()) name = ubo.nameString();
            int slot = cbuffers.computeIfAbsent(name, n -> cbuffers.size());
            if (stageMasks != null && slot >= 0 && slot < 16) stageMasks[base] |= 1 << slot;
            spvc_compiler_set_decoration(compiler, ubo.id(), SPV_DECORATION_DESCRIPTOR_SET, 0);
            spvc_compiler_set_decoration(compiler, ubo.id(), SPV_DECORATION_BINDING, slot);
        }
        for (SpvcReflectedResource image : resources(compiler, SPVC_RESOURCE_TYPE_SAMPLED_IMAGE)) {
            int slot = textures.computeIfAbsent(image.nameString(), n -> textures.size());
            if (stageMasks != null && slot >= 0 && slot < 16) {
                int bit = 1 << slot;
                stageMasks[base + 1] |= bit;
                stageMasks[base + 2] |= bit;
            }
            spvc_compiler_set_decoration(compiler, image.id(), SPV_DECORATION_DESCRIPTOR_SET, 0);
            spvc_compiler_set_decoration(compiler, image.id(), SPV_DECORATION_BINDING, slot);
        }
        for (SpvcReflectedResource ssbo : resources(compiler, SPVC_RESOURCE_TYPE_STORAGE_BUFFER)) {
            String name = spvc_compiler_get_name(compiler, ssbo.base_type_id());
            if (name == null || name.isEmpty()) name = ssbo.nameString();
            int slot = textures.computeIfAbsent(name, n -> textures.size());
            if (stageMasks != null && slot >= 0 && slot < 16) stageMasks[base + 1] |= 1 << slot;
            spvc_compiler_set_decoration(compiler, ssbo.id(), SPV_DECORATION_DESCRIPTOR_SET, 0);
            spvc_compiler_set_decoration(compiler, ssbo.id(), SPV_DECORATION_BINDING, slot);
        }
    }

    private static void shareSamplers(long compiler, int stage, Map<String, Integer> textures,
                                      java.util.function.ToIntFunction<String> slots, Map<String, Integer> samplers) throws CompileException {
        TreeMap<Integer, Integer> bindings = new TreeMap<>();
        for (SpvcReflectedResource ubo : resources(compiler, SPVC_RESOURCE_TYPE_UNIFORM_BUFFER)) {
            bindings.putIfAbsent(spvc_compiler_get_decoration(compiler, ubo.id(), SPV_DECORATION_BINDING), 0);
        }
        for (SpvcReflectedResource ssbo : resources(compiler, SPVC_RESOURCE_TYPE_STORAGE_BUFFER)) {
            bindings.putIfAbsent(spvc_compiler_get_decoration(compiler, ssbo.id(), SPV_DECORATION_BINDING), 0);
        }
        for (SpvcReflectedResource image : resources(compiler, SPVC_RESOURCE_TYPE_SAMPLED_IMAGE)) {
            String name = image.nameString();
            Integer texture = textures.get(name);
            if (texture == null) continue;
            int sampler = slots.applyAsInt(name);
            if (sampler < 0 || sampler >= 16) throw new CompileException(name + ": sampler slot " + sampler + " out of range");
            samplers.put(name, sampler);
            bindings.put(texture, sampler);
        }
        for (Map.Entry<Integer, Integer> entry : bindings.entrySet()) {
            int slot = entry.getKey();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                org.lwjgl.util.spvc.SpvcHLSLResourceBinding binding = org.lwjgl.util.spvc.SpvcHLSLResourceBinding.calloc(stack);
                spvc_hlsl_resource_binding_init(binding);
                binding.stage(stage).desc_set(0).binding(slot);
                binding.cbv().register_space(0).register_binding(slot);
                binding.srv().register_space(0).register_binding(slot);
                binding.uav().register_space(0).register_binding(slot);
                binding.sampler().register_space(0).register_binding(entry.getValue());
                if (spvc_compiler_hlsl_add_resource_binding(compiler, binding) != SPVC_SUCCESS) {
                    throw new CompileException("could not remap binding " + slot);
                }
            }
        }
    }

    private static final Pattern SAMPLER_DECLARATION = Pattern.compile(
            "^(SamplerState|SamplerComparisonState)\\s+(\\w+)\\s*:\\s*register\\(s(\\d+)\\);\\s*$", Pattern.MULTILINE);

    static String mergeSharedSamplers(String hlsl) {
        Map<String, String> renames = new HashMap<>();
        Set<String> declared = new HashSet<>();
        StringBuilder out = new StringBuilder();
        Matcher m = SAMPLER_DECLARATION.matcher(hlsl);
        while (m.find()) {
            boolean comparison = m.group(1).equals("SamplerComparisonState");
            String merged = "dx11_s" + m.group(3) + (comparison ? "c" : "");
            renames.put(m.group(2), merged);
            String declaration = declared.add(merged) ? m.group(1) + " " + merged + " : register(s" + m.group(3) + ");" : "";
            m.appendReplacement(out, Matcher.quoteReplacement(declaration));
        }
        if (renames.isEmpty()) return hlsl;
        m.appendTail(out);
        Matcher names = Pattern.compile("\\b(" + String.join("|", renames.keySet()) + ")\\b").matcher(out);
        return names.replaceAll(r -> Matcher.quoteReplacement(renames.get(r.group(1))));
    }

    private static List<SpvcReflectedResource> resources(long compiler, int type) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pResources = stack.mallocPointer(1);
            spvc_compiler_create_shader_resources(compiler, pResources);
            PointerBuffer pList = stack.mallocPointer(1);
            PointerBuffer pCount = stack.mallocPointer(1);
            spvc_resources_get_resource_list_for_type(pResources.get(0), type, pList, pCount);
            int count = (int) pCount.get(0);
            List<SpvcReflectedResource> list = new ArrayList<>(count);
            SpvcReflectedResource.Buffer buffer = SpvcReflectedResource.create(pList.get(0), count);
            for (int i = 0; i < count; i++) list.add(buffer.get(i));
            return list;
        }
    }

    private static List<SpvcReflectedResource> sortedByLocation(long compiler, List<SpvcReflectedResource> list) {
        List<SpvcReflectedResource> sorted = new ArrayList<>(list);
        sorted.sort(Comparator.comparingInt(r -> spvc_compiler_get_decoration(compiler, r.id(), SPV_DECORATION_LOCATION)));
        return sorted;
    }

    private static String emitHlsl(long context, long compiler) throws CompileException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pSource = stack.mallocPointer(1);
            checkSpvc(spvc_compiler_compile(compiler, pSource), context, "emit HLSL");
            return memUTF8(pSource.get(0));
        }
    }

    private static void checkSpvc(int result, long context, String what) throws CompileException {
        if (result != SPVC_SUCCESS) {
            String error = context != NULL ? spvc_context_get_last_error_string(context) : "";
            throw new CompileException("SPIRV-Cross " + what + " failed (" + result + "): " + error);
        }
    }

    private static final java.nio.file.@org.jspecify.annotations.Nullable Path SHADER_CACHE = shaderCacheDir();

    private static java.nio.file.@org.jspecify.annotations.Nullable Path shaderCacheDir() {
        String setting = System.getProperty("dx11mod.shaderCache", "dx11mod-shadercache");
        if (setting.equals("off")) return null;
        try {
            java.nio.file.Path dir = java.nio.file.Path.of(setting).toAbsolutePath();
            java.nio.file.Files.createDirectories(dir);
            return dir;
        } catch (Exception e) {
            return null;
        }
    }

    private static final java.nio.file.OpenOption[] CACHE_WRITE = {java.nio.file.StandardOpenOption.CREATE,
            java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.DSYNC};

    static boolean validDxbc(byte[] data) {
        if (data.length < 32 || data[0] != 'D' || data[1] != 'X' || data[2] != 'B' || data[3] != 'C') return false;
        return ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(24) == data.length;
    }

    public static ByteBuffer compileHlsl(String name, String hlsl, String entry, String target) throws CompileException {
        java.nio.file.Path file = null;
        if (SHADER_CACHE != null) {
            try {
                java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
                sha.update((target + '\0' + entry + "\0O3\0").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                sha.update(hlsl.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                file = SHADER_CACHE.resolve(java.util.HexFormat.of().formatHex(sha.digest()) + ".dxbc");
                if (java.nio.file.Files.isRegularFile(file)) {
                    byte[] cached = java.nio.file.Files.readAllBytes(file);
                    if (!validDxbc(cached)) throw new java.io.IOException("damaged cache file");
                    ByteBuffer bytecode = ByteBuffer.allocateDirect(cached.length);
                    bytecode.put(cached).flip();
                    return bytecode;
                }
            } catch (Exception e) {
            }
        }
        ByteBuffer bytecode = compileHlslUncached(name, hlsl, entry, target);
        if (file != null) {
            try {
                byte[] bytes = new byte[bytecode.remaining()];
                bytecode.duplicate().get(bytes);
                java.nio.file.Path temp = file.resolveSibling(file.getFileName() + ".tmp" + Thread.currentThread().threadId());
                java.nio.file.Files.write(temp, bytes, CACHE_WRITE);
                java.nio.file.Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ignored) {
            }
        }
        return bytecode;
    }

    private static final Pattern IMPLICIT_SAMPLE = Pattern.compile("\\.Sample\\(([^,()]+),");

    public record ComputeProgram(ByteBuffer bytecode, Map<String, Integer> constantBuffers,
                                 Map<String, Integer> textures, Map<String, Integer> samplers,
                                 Map<String, Integer> uavs) {}

    public ComputeProgram compileComputeGlsl(String label, String computeGlsl) throws CompileException {
        ByteBuffer spv = glslToSpirv(label, computeGlsl, shaderc_glsl_compute_shader);
        long context = NULL;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pContext = stack.mallocPointer(1);
            checkSpvc(spvc_context_create(pContext), NULL, "spvc_context_create");
            context = pContext.get(0);
            PointerBuffer ir = stack.mallocPointer(1);
            checkSpvc(spvc_context_parse_spirv(context, spv.asIntBuffer(), spv.remaining() / 4, ir), context, "parse compute SPIR-V");
            memFree(spv);
            spv = null;
            PointerBuffer pComp = stack.mallocPointer(1);
            checkSpvc(spvc_context_create_compiler(context, SPVC_BACKEND_HLSL, ir.get(0), SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, pComp), context, "create HLSL compute compiler");
            long cs = pComp.get(0);
            PointerBuffer pOpts = stack.mallocPointer(1);
            checkSpvc(spvc_compiler_create_compiler_options(cs, pOpts), context, "compute options");
            spvc_compiler_options_set_uint(pOpts.get(0), SPVC_COMPILER_OPTION_HLSL_SHADER_MODEL, 50);
            checkSpvc(spvc_compiler_install_compiler_options(cs, pOpts.get(0)), context, "install compute options");

            Map<String, Integer> cbuffers = new LinkedHashMap<>(), textures = new LinkedHashMap<>(),
                    samplers = new LinkedHashMap<>(), uavs = new LinkedHashMap<>();
            assignResources(cs, cbuffers, textures);
            for (SpvcReflectedResource img : resources(cs, SPVC_RESOURCE_TYPE_STORAGE_IMAGE)) {
                int slot = uavs.computeIfAbsent(img.nameString(), n -> uavs.size());
                spvc_compiler_set_decoration(cs, img.id(), SPV_DECORATION_DESCRIPTOR_SET, 0);
                spvc_compiler_set_decoration(cs, img.id(), SPV_DECORATION_BINDING, slot);
            }
            String hlsl = emitHlsl(context, cs);
            ByteBuffer dxbc = compileHlsl(label + ".cs.hlsl", hlsl, "main", "cs_5_0");
            return new ComputeProgram(dxbc, cbuffers, textures, samplers, uavs);
        } finally {
            if (spv != null) memFree(spv);
            if (context != NULL) spvc_context_destroy(context);
        }
    }

    private static ByteBuffer compileHlslUncached(String name, String hlsl, String entry, String target) throws CompileException {
        try {
            return d3dCompile(name, hlsl, entry, target);
        } catch (CompileException e) {
            String message = String.valueOf(e.getMessage());
            if (!target.startsWith("ps_") || !(message.contains("X3511") || message.contains("X3570"))) throw e;
            String retried = rewriteImplicitSamples(hlsl);
            if (retried.equals(hlsl)) throw e;
            org.slf4j.LoggerFactory.getLogger("DX11Mod").warn("{}: loop with texture sampling cannot be unrolled; using mip level 0 for implicit samples", name);
            return d3dCompile(name, retried, entry, target);
        }
    }

    static String rewriteImplicitSamples(String hlsl) {
        StringBuilder out = new StringBuilder();
        int index = 0;
        Matcher m = IMPLICIT_SAMPLE.matcher(hlsl);
        while (m.find(index)) {
            int depth = 1, i = m.end(), commas = 1;
            for (; i < hlsl.length() && depth > 0; i++) {
                char c = hlsl.charAt(i);
                if (c == '(') depth++;
                else if (c == ')') depth--;
                else if (c == ',' && depth == 1) commas++;
            }
            out.append(hlsl, index, m.start());
            if (depth == 0 && commas == 1) {
                out.append(".SampleLevel(").append(m.group(1)).append(',').append(hlsl, m.end(), i - 1).append(", 0.0)");
            } else {
                out.append(hlsl, m.start(), i);
            }
            index = i;
        }
        out.append(hlsl.substring(index));
        return out.toString().replace(".SampleCmp(", ".SampleCmpLevelZero(");
    }

    private static final int D3DCOMPILE_OPTIMIZATION_LEVEL3 = 1 << 15;

    private static ByteBuffer d3dCompile(String name, String hlsl, String entry, String target) throws CompileException {
        ByteBuffer src = memUTF8(hlsl, false);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pCode = stack.callocPointer(1);
            PointerBuffer pErrors = stack.callocPointer(1);
            long hr = FFI.call(compilerFn("D3DCompile"), "ipppppppiipp",
                    memAddress(src), src.remaining(), memAddress(stack.UTF8(name)), NULL, NULL,
                    memAddress(stack.UTF8(entry)), memAddress(stack.UTF8(target)), D3DCOMPILE_OPTIMIZATION_LEVEL3, 0,
                    memAddress(pCode), memAddress(pErrors));
            String errors = null;
            if (pErrors.get(0) != NULL) {
                errors = blobString(pErrors.get(0));
                release(pErrors.get(0));
            }
            if ((int) hr < 0 || pCode.get(0) == NULL) {
                throw new CompileException(name + ": D3DCompile failed: " + errors + "\n--- HLSL ---\n" + hlsl);
            }
            long blob = pCode.get(0);
            long data = FFI.com(blob, ID3DBlob_GetBufferPointer, "pp");
            int size = (int) FFI.com(blob, ID3DBlob_GetBufferSize, "pp");
            ByteBuffer bytecode = ByteBuffer.allocateDirect(size);
            memCopy(data, memAddress(bytecode), size);
            release(blob);
            return bytecode;
        } finally {
            memFree(src);
        }
    }

    private static String blobString(long blob) {
        long data = FFI.com(blob, ID3DBlob_GetBufferPointer, "pp");
        int size = (int) FFI.com(blob, ID3DBlob_GetBufferSize, "pp");
        return memUTF8(data, Math.max(0, size - 1));
    }

    @Override
    public void close() {
        shaderc_compile_options_release(options);
        shaderc_compiler_release(compiler);
    }
}
