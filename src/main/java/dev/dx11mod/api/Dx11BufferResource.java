package dev.dx11mod.api;

import java.nio.ByteBuffer;

public interface Dx11BufferResource extends AutoCloseable {
    int byteSize();
    long nativeBuffer();
    long srv();
    long uav();

    void writeDiscard(ByteBuffer data, int size);

    void updateSubresource(ByteBuffer data, int offsetBytes, int sizeBytes);

    @Override
    void close();
}
