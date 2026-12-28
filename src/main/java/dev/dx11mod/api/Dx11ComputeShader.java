package dev.dx11mod.api;

import java.nio.ByteBuffer;
import java.util.Map;

public interface Dx11ComputeShader extends AutoCloseable {
    long nativeShader();
    ByteBuffer bytecode();
    Map<String, Integer> constantBuffers();
    Map<String, Integer> textures();
    Map<String, Integer> samplers();
    Map<String, Integer> uavs();

    @Override
    void close();
}
