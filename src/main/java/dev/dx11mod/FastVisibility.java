package dev.dx11mod;

public interface FastVisibility {
    long ALL_BITS = (1L << 36) - 1L;

    void dx11mod$addFaceMask(int faceMask);

    long dx11mod$mask();

    void dx11mod$setOccluderBox(int packedBox);

    int dx11mod$occluderBox();

    interface MeshVisibility {
        long dx11mod$visibilityMask();

        int dx11mod$occluderBox();
    }
}
