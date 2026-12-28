package dev.dx11mod;

public interface VertexBatch {
    long dx11mod$reserveVertices(int count);

    long dx11mod$reserveBlockVertices(int count);

    void dx11mod$enableCompactSink(dev.dx11mod.backend.TerrainMesh.CompactSink sink);

    boolean dx11mod$hasCompactSink();

    long dx11mod$reserveCompactQuad(int group);

    int dx11mod$vertexSize();

    int dx11mod$vertexCount();

    long dx11mod$lastVertex();
}
