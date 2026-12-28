package dev.dx11mod.backend;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.platform.DestFactor;
import com.mojang.blaze3d.platform.PolygonMode;
import com.mojang.blaze3d.platform.SourceFactor;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.dx11mod.d3d.FFI;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11Pipeline implements CompiledRenderPipeline, dev.dx11mod.api.Dx11PipelineHandle {
    private static final long SEMANTIC_TEXCOORD = memAddress(memUTF8("TEXCOORD"));

    final RenderPipeline info;
    final ShaderCompiler.@Nullable Program program;
    dev.dx11mod.api.@Nullable Dx11CompiledProgram compiledApi;
    long vertexShader, vertexShaderNative, pixelShader, inputLayout, blendState, depthState, rasterState, rasterStateNative;
    int topology;
    final boolean usesDepth;
    final boolean hasTexelBuffers;
    final boolean isDhCopy;
    boolean usesMissingAttributes;
    int vertexStride;
    boolean batchedChunkSections;
    boolean regionVariant;
    boolean pulledVariant;
    boolean entityVariant;
    dev.dx11mod.api.@Nullable Dx11PipelineBinder pack;
    final Map<String, TextureFormat> texelBuffers = new HashMap<>();

    private static final String[] EMPTY_STRINGS = new String[0];
    private static final int[] EMPTY_INTS = new int[0];
    private static final TextureFormat[] EMPTY_FORMATS = new TextureFormat[0];

    final int vsCbMask, psCbMask, vsSrvMask, psSrvMask, vsSamplerMask, psSamplerMask;
    final String[] cbNames;
    final int[] cbSlots;
    final int[] cbBindingIds;
    final int cbCount;
    final String[] texNames;
    final int[] texSlots;
    final int[] texBindingIds;
    final int[] texelUniformIds;
    final int texCount;
    final @Nullable TextureFormat[] texelFormats;
    final int[] texelViewFormats;
    final int[] texelPixelSizes;
    final int regionBlockSlot, packUniformSlot;
    final int pulledVerticesSlot, pulledSectionsSlot;
    final int entityVerticesSlot, entityPartsSlot, entityInstancesSlot;

    D3D11Pipeline(RenderPipeline info) {
        this.info = info;
        this.program = null;
        this.usesDepth = false;
        this.hasTexelBuffers = false;
        this.isDhCopy = false;
        this.vsCbMask = this.psCbMask = this.vsSrvMask = this.psSrvMask = this.vsSamplerMask = this.psSamplerMask = 0;
        this.cbNames = EMPTY_STRINGS;
        this.cbSlots = EMPTY_INTS;
        this.cbBindingIds = EMPTY_INTS;
        this.cbCount = 0;
        this.texNames = EMPTY_STRINGS;
        this.texSlots = EMPTY_INTS;
        this.texBindingIds = EMPTY_INTS;
        this.texelUniformIds = EMPTY_INTS;
        this.texCount = 0;
        this.texelFormats = EMPTY_FORMATS;
        this.texelViewFormats = EMPTY_INTS;
        this.texelPixelSizes = EMPTY_INTS;
        this.regionBlockSlot = this.packUniformSlot = -1;
        this.pulledVerticesSlot = this.pulledSectionsSlot = -1;
        this.entityVerticesSlot = this.entityPartsSlot = this.entityInstancesSlot = -1;
    }

    D3D11Pipeline(D3D11Device device, RenderPipeline info, ShaderCompiler.Program program) {
        this.info = info;
        this.program = program;
        this.usesDepth = info.getDepthTestFunction() != DepthTestFunction.NO_DEPTH_TEST || info.isWriteDepth();
        this.isDhCopy = "distanthorizons".equals(info.getLocation().getNamespace())
                && "copy".equals(info.getLocation().getPath())
                && info.getBlendFunction().isEmpty()
                && !this.usesDepth;
        this.vsCbMask = program.vsCbMask();
        this.psCbMask = program.psCbMask();
        this.vsSrvMask = program.vsSrvMask();
        this.psSrvMask = program.psSrvMask();
        this.vsSamplerMask = program.vsSamplerMask();
        this.psSamplerMask = program.psSamplerMask();

        long d3dDevice = device.device();
        for (RenderPipeline.UniformDescription uniform : info.getUniforms()) {
            if (uniform.type() == UniformType.TEXEL_BUFFER) texelBuffers.put(uniform.name(), uniform.textureFormat());
        }
        this.hasTexelBuffers = !texelBuffers.isEmpty();

        Map<String, Integer> cbs = program.constantBuffers();
        int cbN = 0, maxCbSlot = 0;
        for (int slot : cbs.values()) {
            if (slot >= 0 && slot < 16) {
                cbN++;
                if (slot + 1 > maxCbSlot) maxCbSlot = slot + 1;
            }
        }
        this.cbNames = cbN == 0 ? EMPTY_STRINGS : new String[cbN];
        this.cbSlots = cbN == 0 ? EMPTY_INTS : new int[cbN];
        this.cbBindingIds = cbN == 0 ? EMPTY_INTS : new int[cbN];
        this.cbCount = maxCbSlot;
        int idx = 0;
        for (Map.Entry<String, Integer> e : cbs.entrySet()) {
            int slot = e.getValue();
            if (slot >= 0 && slot < 16) {
                String name = e.getKey();
                this.cbNames[idx] = name;
                this.cbSlots[idx] = slot;
                this.cbBindingIds[idx++] = D3D11RenderPass.uniformId(name);
            }
        }
        this.regionBlockSlot = cbs.getOrDefault(ShaderCompiler.REGION_BLOCK, -1);
        this.packUniformSlot = cbs.getOrDefault(dev.dx11mod.api.GlslUniformBlock.NAME, -1);

        Map<String, Integer> texs = program.textures();
        int texN = 0, maxTexSlot = 0;
        for (int slot : texs.values()) {
            if (slot >= 0 && slot < 16) {
                texN++;
                if (slot + 1 > maxTexSlot) maxTexSlot = slot + 1;
            }
        }
        this.texNames = texN == 0 ? EMPTY_STRINGS : new String[texN];
        this.texSlots = texN == 0 ? EMPTY_INTS : new int[texN];
        this.texBindingIds = texN == 0 ? EMPTY_INTS : new int[texN];
        this.texelUniformIds = texN == 0 ? EMPTY_INTS : new int[texN];
        this.texCount = maxTexSlot;
        this.texelFormats = texN == 0 ? EMPTY_FORMATS : new TextureFormat[texN];
        this.texelViewFormats = texN == 0 ? EMPTY_INTS : new int[texN];
        this.texelPixelSizes = texN == 0 ? EMPTY_INTS : new int[texN];
        idx = 0;
        for (Map.Entry<String, Integer> e : texs.entrySet()) {
            int slot = e.getValue();
            if (slot >= 0 && slot < 16) {
                String name = e.getKey();
                this.texNames[idx] = name;
                this.texSlots[idx] = slot;
                this.texBindingIds[idx] = D3D11RenderPass.textureId(name);
                TextureFormat fmt = texelBuffers.get(name);
                if (fmt != null) {
                    this.texelFormats[idx] = fmt;
                    this.texelUniformIds[idx] = D3D11RenderPass.uniformId(name);
                    if ("uModelQuadTable".equals(name) && "distanthorizons".equals(info.getLocation().getNamespace())) {
                        this.texelViewFormats[idx] = 3;
                        this.texelPixelSizes[idx] = 16;
                    } else {
                        this.texelViewFormats[idx] = D3D11Texture.viewFormat(fmt);
                        this.texelPixelSizes[idx] = fmt.pixelSize();
                    }
                } else {
                    this.texelUniformIds[idx] = -1;
                }
                idx++;
            }
        }
        this.pulledVerticesSlot = texs.getOrDefault(ShaderCompiler.PULL_VERTICES, -1);
        this.pulledSectionsSlot = texs.getOrDefault(ShaderCompiler.PULL_SECTIONS, -1);
        this.entityVerticesSlot = texs.getOrDefault(ShaderCompiler.ENTITY_VERTICES, -1);
        this.entityPartsSlot = texs.getOrDefault(ShaderCompiler.ENTITY_PARTS, -1);
        this.entityInstancesSlot = texs.getOrDefault(ShaderCompiler.ENTITY_INSTANCES, -1);
        try {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer p = stack.callocPointer(1);
                ByteBuffer vs = program.vertexBytecode(), ps = program.pixelBytecode();
                check(FFI.com(d3dDevice, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vs), vs.remaining(), NULL, memAddress(p)), "CreateVertexShader(" + info + ")");
                vertexShader = p.get(0);
                ByteBuffer vsNative = program.vertexBytecodeNative();
                if (vsNative != null) {
                    check(FFI.com(d3dDevice, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsNative), vsNative.remaining(), NULL, memAddress(p)), "CreateVertexShaderNative(" + info + ")");
                    vertexShaderNative = p.get(0);
                } else {
                    vertexShaderNative = vertexShader;
                }
                check(FFI.com(d3dDevice, ID3D11Device_CreatePixelShader, "ippppp", memAddress(ps), ps.remaining(), NULL, memAddress(p)), "CreatePixelShader(" + info + ")");
                pixelShader = p.get(0);

                inputLayout = createInputLayout(d3dDevice, info.getVertexFormat(), program, vs, stack);
                vertexStride = program.compactTerrain() ? TerrainMesh.COMPACT_STRIDE : info.getVertexFormat().getVertexSize();
                blendState = createBlendState(d3dDevice, info, stack);
                depthState = createDepthState(d3dDevice, info, stack);
                rasterState = createRasterState(d3dDevice, info, stack, false);
                rasterStateNative = createRasterState(d3dDevice, info, stack, true);
            }
        } catch (Throwable t) {
            close();
            throw t;
        }
        topology = switch (info.getVertexFormatMode()) {
            case POINTS -> D3D11_PRIMITIVE_TOPOLOGY_POINTLIST;
            case DEBUG_LINES -> D3D11_PRIMITIVE_TOPOLOGY_LINELIST;
            case DEBUG_LINE_STRIP -> D3D11_PRIMITIVE_TOPOLOGY_LINESTRIP;
            case TRIANGLE_STRIP -> D3D11_PRIMITIVE_TOPOLOGY_TRIANGLESTRIP;
            case TRIANGLES, TRIANGLE_FAN, QUADS, LINES -> D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST;
        };
    }

    int constantBufferSlot(String name) {
        for (int i = 0; i < cbNames.length; i++) {
            String n = cbNames[i];
            if (n == name || n.equals(name)) return cbSlots[i];
        }
        return -1;
    }

    private long createInputLayout(long dev, VertexFormat format, ShaderCompiler.Program program, ByteBuffer vs, MemoryStack stack) {
        List<ShaderCompiler.VertexInput> inputs = program.vertexInputs();
        if (inputs.isEmpty()) return NULL;
        ByteBuffer elements = stack.calloc(8, 32 * inputs.size());
        List<VertexFormatElement> formatElements = format.getElements();
        for (int i = 0; i < inputs.size(); i++) {
            ShaderCompiler.VertexInput input = inputs.get(i);
            int base = i * 32;
            elements.putLong(base, SEMANTIC_TEXCOORD);
            elements.putInt(base + 8, input.location());
            if (input.formatIndex() == ShaderCompiler.ENTITY_INSTANCE_FORMAT_INDEX) {
                entityVariant = true;
                elements.putInt(base + 12, 4 );
                elements.putInt(base + 16, 0);
                elements.putInt(base + 20, 0);
                elements.putInt(base + 24, 1);
                elements.putInt(base + 28, 1);
                continue;
            } else if (input.formatIndex() == ShaderCompiler.PULL_INSTANCE_FORMAT_INDEX) {
                pulledVariant = true;
                elements.putInt(base + 12, 3 );
                elements.putInt(base + 16, 0);
                elements.putInt(base + 20, 0);
                elements.putInt(base + 24, 1);
                elements.putInt(base + 28, 1);
                continue;
            } else if (input.formatIndex() == ShaderCompiler.REGION_SLOT_FORMAT_INDEX) {
                regionVariant = true;
                elements.putInt(base + 12, 62 );
                elements.putInt(base + 16, 1);
                elements.putInt(base + 20, 0);
            } else if (input.formatIndex() == ShaderCompiler.COMPACT_FORMAT_INDEX) {
                int[] formats = {12 , DXGI_FORMAT_R8G8B8A8_UNORM, 35 };
                int[] offsets = {0, 8, 12};
                elements.putInt(base + 12, formats[input.rawByte()]);
                elements.putInt(base + 16, 0);
                elements.putInt(base + 20, offsets[input.rawByte()]);
            } else if (input.formatIndex() == ShaderCompiler.SECTION_BASE_FORMAT_INDEX) {
                batchedChunkSections = true;
                elements.putInt(base + 12, DXGI_FORMAT_R32G32B32A32_FLOAT);
                elements.putInt(base + 16, 2);
                elements.putInt(base + 20, input.rawByte() * 16);
                elements.putInt(base + 24, 1);
                elements.putInt(base + 28, 1);
                continue;
            } else if (input.formatIndex() >= 0) {
                VertexFormatElement element = formatElements.get(input.formatIndex());
                boolean raw = input.rawByte() >= 0;
                elements.putInt(base + 12, raw ? 62  : dxgiFormat(element));
                elements.putInt(base + 16, 0);
                elements.putInt(base + 20, format.getOffset(element) + (raw ? input.rawByte() : 0));
            } else {
                usesMissingAttributes = true;
                elements.putInt(base + 12, input.integer() ? 4  : DXGI_FORMAT_R32G32B32A32_FLOAT);
                elements.putInt(base + 16, 1);
                elements.putInt(base + 20, 0);
            }
            elements.putInt(base + 24, 0);
            elements.putInt(base + 28, 0);
        }
        PointerBuffer p = stack.callocPointer(1);
        long hr = FFI.com(dev, ID3D11Device_CreateInputLayout, "ippippp", memAddress(elements), inputs.size(), memAddress(vs), vs.remaining(), memAddress(p));
        if ((int) hr < 0) {
            StringBuilder layout = new StringBuilder();
            for (int i = 0; i < inputs.size(); i++) {
                int base = i * 32;
                layout.append(String.format(" [%s TEXCOORD%d fmt=%d slot=%d off=%d]", inputs.get(i).name(),
                        elements.getInt(base + 8), elements.getInt(base + 12), elements.getInt(base + 16), elements.getInt(base + 20)));
            }
            check(hr, "CreateInputLayout(" + info + ", " + format + ", stride " + format.getVertexSize() + ":" + layout + ")");
        }
        return p.get(0);
    }

    static int dxgiFormat(VertexFormatElement element) {
        int count = element.count();
        boolean normalized = element.usage() == VertexFormatElement.Usage.NORMAL || element.usage() == VertexFormatElement.Usage.COLOR;
        return switch (element.type()) {
            case FLOAT -> pick(count, 41, 16, 6, 2);
            case UBYTE -> normalized ? pick4(count, 61, 49, 28) : pick4(count, 62, 50, 30);
            case BYTE -> normalized ? pick4(count, 63, 51, 31) : pick4(count, 64, 52, 32);
            case USHORT -> normalized ? pick4(count, 56, 35, 11) : pick4(count, 57, 36, 12);
            case SHORT -> normalized ? pick4(count, 58, 37, 13) : pick4(count, 59, 38, 14);
            case UINT -> pick(count, 42, 17, 7, 3);
            case INT -> pick(count, 43, 18, 8, 4);
        };
    }

    private static int pick(int count, int one, int two, int three, int four) {
        return switch (count) { case 1 -> one; case 2 -> two; case 3 -> three; default -> four; };
    }

    private static int pick4(int count, int one, int two, int four) {
        return switch (count) { case 1 -> one; case 2 -> two; default -> four; };
    }

    private static long createBlendState(long dev, RenderPipeline info, MemoryStack stack) {
        ByteBuffer desc = stack.calloc(4, 264);
        int writeMask = (info.isWriteColor() ? 0x7 : 0) | (info.isWriteAlpha() ? 0x8 : 0);
        BlendFunction blend = info.getBlendFunction().orElse(null);
        if (blend != null) {
            desc.putInt(8, 1);
            desc.putInt(12, factor(blend.sourceColor().name(), false));
            desc.putInt(16, factor(blend.destColor().name(), false));
            desc.putInt(20, D3D11_BLEND_OP_ADD);
            desc.putInt(24, factor(blend.sourceAlpha().name(), true));
            desc.putInt(28, factor(blend.destAlpha().name(), true));
            desc.putInt(32, D3D11_BLEND_OP_ADD);
        } else {
            desc.putInt(12, D3D11_BLEND_ONE).putInt(16, D3D11_BLEND_ZERO).putInt(20, D3D11_BLEND_OP_ADD)
                .putInt(24, D3D11_BLEND_ONE).putInt(28, D3D11_BLEND_ZERO).putInt(32, D3D11_BLEND_OP_ADD);
        }
        desc.put(36, (byte) writeMask);
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(dev, ID3D11Device_CreateBlendState, "ippp", memAddress(desc), memAddress(p)), "CreateBlendState(" + info + ")");
        return p.get(0);
    }

    private static int factor(String name, boolean alpha) {
        return switch (name) {
            case "ZERO" -> D3D11_BLEND_ZERO;
            case "ONE" -> D3D11_BLEND_ONE;
            case "SRC_COLOR" -> alpha ? D3D11_BLEND_SRC_ALPHA : D3D11_BLEND_SRC_COLOR;
            case "ONE_MINUS_SRC_COLOR" -> alpha ? D3D11_BLEND_INV_SRC_ALPHA : D3D11_BLEND_INV_SRC_COLOR;
            case "SRC_ALPHA" -> D3D11_BLEND_SRC_ALPHA;
            case "ONE_MINUS_SRC_ALPHA" -> D3D11_BLEND_INV_SRC_ALPHA;
            case "DST_ALPHA" -> D3D11_BLEND_DEST_ALPHA;
            case "ONE_MINUS_DST_ALPHA" -> D3D11_BLEND_INV_DEST_ALPHA;
            case "DST_COLOR" -> alpha ? D3D11_BLEND_DEST_ALPHA : D3D11_BLEND_DEST_COLOR;
            case "ONE_MINUS_DST_COLOR" -> alpha ? D3D11_BLEND_INV_DEST_ALPHA : D3D11_BLEND_INV_DEST_COLOR;
            case "SRC_ALPHA_SATURATE" -> D3D11_BLEND_SRC_ALPHA_SAT;
            case "CONSTANT_COLOR", "CONSTANT_ALPHA" -> D3D11_BLEND_BLEND_FACTOR;
            case "ONE_MINUS_CONSTANT_COLOR", "ONE_MINUS_CONSTANT_ALPHA" -> D3D11_BLEND_INV_BLEND_FACTOR;
            default -> throw new IllegalArgumentException("Unknown blend factor " + name);
        };
    }

    private static long createDepthState(long dev, RenderPipeline info, MemoryStack stack) {
        ByteBuffer desc = stack.calloc(4, 52);
        DepthTestFunction test = info.getDepthTestFunction();
        boolean enabled = test != DepthTestFunction.NO_DEPTH_TEST;
        desc.putInt(0, enabled ? 1 : 0);
        desc.putInt(4, info.isWriteDepth() ? 1 : 0);
        desc.putInt(8, switch (test) {
            case EQUAL_DEPTH_TEST -> D3D11_COMPARISON_EQUAL;
            case LESS_DEPTH_TEST -> D3D11_COMPARISON_LESS;
            case GREATER_DEPTH_TEST -> D3D11_COMPARISON_GREATER;
            case LEQUAL_DEPTH_TEST -> D3D11_COMPARISON_LESS_EQUAL;
            case NO_DEPTH_TEST -> D3D11_COMPARISON_ALWAYS;
        });
        desc.put(16, (byte) 0xFF).put(17, (byte) 0xFF);
        for (int face = 20; face <= 36; face += 16) {
            desc.putInt(face, D3D11_STENCIL_OP_KEEP).putInt(face + 4, D3D11_STENCIL_OP_KEEP)
                .putInt(face + 8, D3D11_STENCIL_OP_KEEP).putInt(face + 12, D3D11_COMPARISON_ALWAYS);
        }
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(dev, ID3D11Device_CreateDepthStencilState, "ippp", memAddress(desc), memAddress(p)), "CreateDepthStencilState(" + info + ")");
        return p.get(0);
    }

    private static long createRasterState(long dev, RenderPipeline info, MemoryStack stack, boolean frontCCW) {
        ByteBuffer desc = stack.calloc(4, 40);
        desc.putInt(0, info.getPolygonMode() == PolygonMode.WIREFRAME ? D3D11_FILL_WIREFRAME : D3D11_FILL_SOLID);
        desc.putInt(4, info.isCull() ? D3D11_CULL_BACK : D3D11_CULL_NONE);
        desc.putInt(8, frontCCW ? 1 : 0);
        desc.putInt(12, (int) info.getDepthBiasConstant());
        desc.putFloat(16, 0f);
        desc.putFloat(20, info.getDepthBiasScaleFactor());
        desc.putInt(24, 1);
        desc.putInt(28, 1);
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(dev, ID3D11Device_CreateRasterizerState, "ippp", memAddress(desc), memAddress(p)), "CreateRasterizerState(" + info + ")");
        return p.get(0);
    }

    @Override
    public RenderPipeline vanillaPipeline() { return info; }

    @Override
    public dev.dx11mod.api.Dx11CompiledProgram compiledProgram() {
        if (compiledApi == null) compiledApi = D3D11GpuBridge.wrapProgram(program);
        return compiledApi;
    }

    @Override
    public long vertexShader() { return vertexShader; }

    @Override
    public long pixelShader() { return pixelShader; }

    @Override
    public long inputLayout() { return inputLayout; }

    @Override
    public long blendState() { return blendState; }

    @Override
    public long depthState() { return depthState; }

    @Override
    public long rasterState() { return rasterState; }

    @Override
    public boolean isValid() {
        return program != null;
    }

    @Override
    public void close() {
        if (vertexShaderNative != vertexShader) release(vertexShaderNative);
        release(vertexShader);
        release(pixelShader);
        release(inputLayout);
        release(blendState);
        release(depthState);
        release(rasterState);
        release(rasterStateNative);
        vertexShader = vertexShaderNative = pixelShader = inputLayout = blendState = depthState = rasterState = rasterStateNative = NULL;
    }
}
