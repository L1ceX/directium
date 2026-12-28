package dev.dx11mod.api;

import java.nio.ByteBuffer;

public interface Dx11TextureResource extends AutoCloseable {
    int width();
    int height();
    int depthOrArraySize();
    int mipLevels();
    int format();

    long nativeResource();

    long srv();
    long rtv();
    long rtv(int mipOrSlice);
    long dsv();
    long dsv(int format);
    long uav();
    long uav(int mipLevel);

    void generateMips();
    void update2D(int x, int y, int width, int height, ByteBuffer data, int rowPitch);
    void update3D(int x, int y, int z, int width, int height, int depth, ByteBuffer data, int rowPitch, int slicePitch);
    void copyFrom(Dx11TextureResource src);
    void copyFromNative(long srcNativeResource);

    @Override
    void close();
}
