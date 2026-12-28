package dev.dx11mod.mixin;

import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ImprovedNoise.class)
public abstract class ImprovedNoiseMixin {
    @Shadow @Final private byte[] p;

    @Unique
    private static double dx11mod$gradDot(int hash, double x, double y, double z) {
        return switch (hash & 15) {
            case 0, 12 -> x + y;
            case 1, 14 -> -x + y;
            case 2 -> x - y;
            case 3 -> -x - y;
            case 4 -> x + z;
            case 5 -> -x + z;
            case 6 -> x - z;
            case 7 -> -x - z;
            case 8 -> y + z;
            case 9, 13 -> -y + z;
            case 10 -> y - z;
            case 11, 15 -> -y - z;
            default -> 0.0;
        };
    }

    @Overwrite
    private double sampleAndLerp(int gridX, int gridY, int gridZ, double deltaX, double weirdDeltaY, double deltaZ, double deltaY) {
        byte[] perm = this.p;
        int i = perm[gridX & 255] & 255;
        int j = perm[(gridX + 1) & 255] & 255;
        int k = perm[(i + gridY) & 255] & 255;
        int l = perm[(i + gridY + 1) & 255] & 255;
        int m = perm[(j + gridY) & 255] & 255;
        int n = perm[(j + gridY + 1) & 255] & 255;

        double dx1 = deltaX - 1.0;
        double dy1 = weirdDeltaY - 1.0;
        double dz1 = deltaZ - 1.0;

        double d000 = dx11mod$gradDot(perm[(k + gridZ) & 255] & 255, deltaX, weirdDeltaY, deltaZ);
        double d100 = dx11mod$gradDot(perm[(m + gridZ) & 255] & 255, dx1, weirdDeltaY, deltaZ);
        double d010 = dx11mod$gradDot(perm[(l + gridZ) & 255] & 255, deltaX, dy1, deltaZ);
        double d110 = dx11mod$gradDot(perm[(n + gridZ) & 255] & 255, dx1, dy1, deltaZ);
        double d001 = dx11mod$gradDot(perm[(k + gridZ + 1) & 255] & 255, deltaX, weirdDeltaY, dz1);
        double d101 = dx11mod$gradDot(perm[(m + gridZ + 1) & 255] & 255, dx1, weirdDeltaY, dz1);
        double d011 = dx11mod$gradDot(perm[(l + gridZ + 1) & 255] & 255, deltaX, dy1, dz1);
        double d111 = dx11mod$gradDot(perm[(n + gridZ + 1) & 255] & 255, dx1, dy1, dz1);

        double u = deltaX * deltaX * deltaX * (deltaX * (deltaX * 6.0 - 15.0) + 10.0);
        double v = deltaY * deltaY * deltaY * (deltaY * (deltaY * 6.0 - 15.0) + 10.0);
        double w = deltaZ * deltaZ * deltaZ * (deltaZ * (deltaZ * 6.0 - 15.0) + 10.0);

        double x00 = d000 + u * (d100 - d000);
        double x10 = d010 + u * (d110 - d010);
        double x01 = d001 + u * (d101 - d001);
        double x11 = d011 + u * (d111 - d011);

        double y0 = x00 + v * (x10 - x00);
        double y1 = x01 + v * (x11 - x01);
        return y0 + w * (y1 - y0);
    }
}
