package dev.dx11mod.api;

import com.mojang.blaze3d.vertex.VertexFormat;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.function.ToIntFunction;

public interface Dx11ShaderService extends AutoCloseable {
    enum CompileKind {
        FULLSCREEN,
        TERRAIN_PULLED,
        GEOMETRY,
        ENTITY_INSTANCED
    }

    Dx11CompiledProgram compileGlsl(String label, String vertexGlsl, String fragmentGlsl,
                                    VertexFormat format, ToIntFunction<String> samplerSlots,
                                    String samplerSalt, CompileKind kind) throws Exception;

    Dx11CompiledProgram compileHlslGraphics(String label, String vsHlsl, String vsEntry, String psHlsl, String psEntry,
                                            Map<String, Integer> constantBuffers, Map<String, Integer> textures,
                                            Map<String, Integer> samplers) throws Exception;

    Dx11ComputeShader compileGlslCompute(String label, String computeGlsl) throws Exception;

    Dx11ComputeShader compileHlslCompute(String label, String hlslSource, String entryPoint) throws Exception;

    ByteBuffer compileHlslStage(String label, String hlslSource, String entryPoint, String target) throws Exception;

    long createGeometryShader(ByteBuffer dxbc);

    @Override
    void close();
}
