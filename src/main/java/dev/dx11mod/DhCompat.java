package dev.dx11mod;

import org.jspecify.annotations.Nullable;

public final class DhCompat {
    public static final boolean ZERO_COPY = !"false".equalsIgnoreCase(System.getProperty("dx11mod.dhZeroCopy"));
    public static final boolean HALF_RES_SSAO = Boolean.getBoolean("dx11mod.dhHalfResSsao");

    private static volatile boolean resolved;
    private static volatile @Nullable Object engineBlaze3d;
    private static volatile @Nullable Object apiUnknown;
    private static volatile java.lang.reflect.@Nullable Method tryCreateOrResizeMethod;
    private static final ThreadLocal<Integer> QUAD_RECORD_DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> DISCARDABLE_COPY_DEPTH = ThreadLocal.withInitial(() -> 0);

    private DhCompat() {}

    public static void beginQuadRecordUpload() {
        QUAD_RECORD_DEPTH.set(QUAD_RECORD_DEPTH.get() + 1);
    }

    public static void endQuadRecordUpload() {
        int d = QUAD_RECORD_DEPTH.get() - 1;
        if (d <= 0) QUAD_RECORD_DEPTH.remove();
        else QUAD_RECORD_DEPTH.set(d);
    }

    public static boolean inQuadRecordUpload() {
        return QUAD_RECORD_DEPTH.get() > 0;
    }

    public static void beginDiscardableCopy() {
        DISCARDABLE_COPY_DEPTH.set(DISCARDABLE_COPY_DEPTH.get() + 1);
    }

    public static void endDiscardableCopy() {
        int d = DISCARDABLE_COPY_DEPTH.get() - 1;
        if (d <= 0) DISCARDABLE_COPY_DEPTH.remove();
        else DISCARDABLE_COPY_DEPTH.set(d);
    }

    public static boolean inDiscardableCopy() {
        return DISCARDABLE_COPY_DEPTH.get() > 0;
    }

    public static boolean tryResizeHalfRes(Object blazeTextureWrapper) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        com.mojang.blaze3d.pipeline.RenderTarget rt = mc != null ? mc.getMainRenderTarget() : null;
        if (rt == null || rt.width <= 0 || rt.height <= 0) return false;
        int w = Math.max(1, rt.width >>> 1);
        int h = Math.max(1, rt.height >>> 1);
        try {
            java.lang.reflect.Method m = tryCreateOrResizeMethod;
            if (m == null) {
                m = blazeTextureWrapper.getClass().getMethod("tryCreateOrResize", int.class, int.class);
                tryCreateOrResizeMethod = m;
            }
            m.invoke(blazeTextureWrapper, w, h);
            return true;
        } catch (Throwable t) {
            DX11Mod.LOGGER.warn("[Directium] Half-res DH SSAO resize failed: {}", t.toString());
            return false;
        }
    }

    private static void ensureResolved() {
        if (resolved) return;
        synchronized (DhCompat.class) {
            if (resolved) return;
            try {
                Class<?> engineCls = Class.forName("com.seibel.distanthorizons.api.enums.config.EDhApiRenderingEngine");
                engineBlaze3d = engineCls.getField("BLAZE_3D").get(null);
            } catch (Throwable t) {
                DX11Mod.LOGGER.warn("[Directium] Could not resolve DH EDhApiRenderingEngine.BLAZE_3D: {}", t.toString());
            }
            try {
                Class<?> apiCls = Class.forName("com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi");
                apiUnknown = apiCls.getField("UNKNOWN").get(null);
            } catch (Throwable t) {
                DX11Mod.LOGGER.warn("[Directium] Could not resolve DH EDhApiRenderingApi.UNKNOWN: {}", t.toString());
            }
            resolved = true;
        }
    }

    public static @Nullable Object blaze3dEngine() {
        ensureResolved();
        return engineBlaze3d;
    }

    public static @Nullable Object unknownApi() {
        ensureResolved();
        return apiUnknown;
    }
}
