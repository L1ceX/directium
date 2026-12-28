package dev.dx11mod.api;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;

public interface Dx11CompiledProgram {
    ByteBuffer vertexBytecode();
    ByteBuffer pixelBytecode();
    Map<String, Integer> constantBuffers();
    Map<String, Integer> textures();
    Map<String, Integer> samplers();
    List<GlslUniformBlock.Uniform> looseUniforms();
    Map<String, Integer> uniformOffsets();
    int uniformBlockSize();

    default int missingInputMask() { return 0; }
}
