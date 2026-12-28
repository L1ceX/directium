package dev.dx11mod.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.dx11mod.VertexBatch;
import dev.dx11mod.backend.TerrainMesh;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

@Mixin(BufferBuilder.class)
public abstract class BufferBuilderMixin implements VertexBatch {
    @Shadow @Final private ByteBufferBuilder buffer;
    @Shadow private long vertexPointer;
    @Shadow private int vertices;
    @Shadow @Final private VertexFormat format;
    @Shadow @Final private VertexFormat.Mode mode;
    @Shadow @Final private boolean fastFormat;
    @Shadow @Final private boolean fullFormat;
    @Shadow @Final private int vertexSize;
    @Shadow private int elementsToFill;
    @Shadow private boolean building;

    @Unique private TerrainMesh.CompactSink dx11mod$compactSink;

    @Override
    public long dx11mod$reserveVertices(int count) {
        if (count <= 0 || !building || !fastFormat || !fullFormat || mode == VertexFormat.Mode.LINES || elementsToFill != 0
                || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN || vertices + count >= 16777215) {
            return 0;
        }
        long pointer = buffer.reserve(vertexSize * count);
        vertices += count;
        vertexPointer = pointer + (long) vertexSize * (count - 1);
        return pointer;
    }

    @Override
    public long dx11mod$reserveBlockVertices(int count) {
        if (count <= 0 || !building || !fastFormat || fullFormat || vertexSize != 32 || mode == VertexFormat.Mode.LINES || elementsToFill != 0
                || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN || vertices + count >= 16777215) {
            return 0;
        }
        long pointer = buffer.reserve(32 * count);
        vertices += count;
        vertexPointer = pointer + 32L * (count - 1);
        return pointer;
    }

    @Override
    public void dx11mod$enableCompactSink(TerrainMesh.CompactSink sink) {
        if (sink != null && building && fastFormat && !fullFormat && vertexSize == 32
                && mode == VertexFormat.Mode.QUADS && elementsToFill == 0 && vertices == 0
                && ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN) {
            dx11mod$compactSink = sink;
        }
    }

    @Override
    public boolean dx11mod$hasCompactSink() {
        return dx11mod$compactSink != null && building && elementsToFill == 0;
    }

    @Override
    public long dx11mod$reserveCompactQuad(int group) {
        TerrainMesh.CompactSink sink = dx11mod$compactSink;
        if (sink == null || !building || elementsToFill != 0 || vertices + 4 >= 16777215) {
            return 0L;
        }
        vertices += 4;
        return sink.reserveQuad(group);
    }

    @Inject(method = "storeMesh", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$storeCompactMesh(CallbackInfoReturnable<MeshData> cir) {
        TerrainMesh.CompactSink sink = dx11mod$compactSink;
        if (sink == null) return;
        dx11mod$compactSink = null;
        if (vertices == 0) {
            sink.reset();
            cir.setReturnValue(null);
            return;
        }
        int rawVerts = vertices - sink.totalVerts();
        if (rawVerts > 0) {
            ByteBufferBuilder.Result rawRes = buffer.build();
            if (rawRes != null) {
                try {
                    ByteBuffer rawBuf = rawRes.byteBuffer();
                    int actualRawVerts = rawBuf.remaining() / TerrainMesh.SOURCE_STRIDE;
                    if (actualRawVerts > 0) {
                        sink.appendRawBlock(MemoryUtil.memAddress(rawBuf), actualRawVerts);
                    }
                } finally {
                    rawRes.close();
                }
            }
        }
        int totalVerts = sink.totalVerts();
        if (totalVerts == 0) {
            sink.reset();
            cir.setReturnValue(null);
            return;
        }
        int totalBytes = totalVerts * TerrainMesh.COMPACT_STRIDE;
        long dst = buffer.reserve(totalBytes);
        int[] groups = sink.flushTo(dst);
        sink.reset();
        ByteBufferBuilder.Result result = buffer.build();
        if (result == null) {
            cir.setReturnValue(null);
            return;
        }
        long finalAddr = MemoryUtil.memAddress(result.byteBuffer());
        TerrainMesh.registerPreparedCompact(finalAddr, totalVerts, groups);
        int indexCount = mode.indexCount(totalVerts);
        VertexFormat.IndexType indexType = VertexFormat.IndexType.least(totalVerts);
        cir.setReturnValue(new MeshData(result, new MeshData.DrawState(format, totalVerts, indexCount, mode, indexType)));
    }

    @Override
    public int dx11mod$vertexSize() {
        return vertexSize;
    }

    @Override
    public int dx11mod$vertexCount() {
        return vertices;
    }

    @Override
    public long dx11mod$lastVertex() {
        return vertices == 0 ? 0 : vertexPointer;
    }
}
