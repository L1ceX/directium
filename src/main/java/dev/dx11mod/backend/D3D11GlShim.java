package dev.dx11mod.backend;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.TextureFormat;
import dev.dx11mod.DX11Mod;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11GlShim {
    public static final int GL_NO_ERROR = 0;
    public static final int GL_TEXTURE_2D = 0x0DE1;
    public static final int GL_TEXTURE_CUBE_MAP = 0x8513;
    public static final int GL_TEXTURE0 = 0x84C0;
    public static final int GL_RED = 0x1903;
    public static final int GL_RGB = 0x1907;
    public static final int GL_RGBA = 0x1908;
    public static final int GL_BGRA = 0x80E1;
    public static final int GL_RGBA8 = 0x8058;
    public static final int GL_R8 = 0x8229;
    public static final int GL_DEPTH_COMPONENT = 0x1902;
    public static final int GL_DEPTH_COMPONENT32F = 0x8CAC;
    public static final int GL_UNSIGNED_BYTE = 0x1401;
    public static final int GL_UNSIGNED_INT_8_8_8_8_REV = 0x8367;
    public static final int GL_UNSIGNED_INT_8_8_8_8 = 0x8035;

    public static final int GL_UNPACK_ROW_LENGTH = 0x0CF2;
    public static final int GL_UNPACK_SKIP_ROWS = 0x0CF3;
    public static final int GL_UNPACK_SKIP_PIXELS = 0x0CF4;
    public static final int GL_UNPACK_ALIGNMENT = 0x0CF5;
    public static final int GL_PACK_ROW_LENGTH = 0x0D02;
    public static final int GL_PACK_SKIP_ROWS = 0x0D03;
    public static final int GL_PACK_SKIP_PIXELS = 0x0D04;
    public static final int GL_PACK_ALIGNMENT = 0x0D05;

    public static final int GL_ARRAY_BUFFER = 0x8892;
    public static final int GL_ELEMENT_ARRAY_BUFFER = 0x8893;
    public static final int GL_PIXEL_PACK_BUFFER = 0x88EB;
    public static final int GL_PIXEL_UNPACK_BUFFER = 0x88EC;
    public static final int GL_UNIFORM_BUFFER = 0x8A11;
    public static final int GL_COPY_READ_BUFFER = 0x8F36;
    public static final int GL_COPY_WRITE_BUFFER = 0x8F37;

    public static final int GL_TEXTURE_WIDTH = 0x1000;
    public static final int GL_TEXTURE_HEIGHT = 0x1001;
    public static final int GL_TEXTURE_INTERNAL_FORMAT = 0x1003;
    public static final int GL_TEXTURE_MAX_LEVEL = 0x813D;

    public static final int GL_BLEND = 0x0BE2;
    public static final int GL_DEPTH_TEST = 0x0B71;
    public static final int GL_CULL_FACE = 0x0B44;
    public static final int GL_SCISSOR_TEST = 0x0C11;
    public static final int GL_POLYGON_OFFSET_FILL = 0x8037;
    public static final int GL_COLOR_LOGIC_OP = 0x0BF2;

    public static final int GL_VIEWPORT = 0x0BA2;
    public static final int GL_SCISSOR_BOX = 0x0C10;
    public static final int GL_LINE_WIDTH = 0x0B21;
    public static final int GL_MAX_TEXTURE_SIZE = 0x0D33;
    public static final int GL_ACTIVE_TEXTURE = 0x84E0;
    public static final int GL_TEXTURE_BINDING_2D = 0x8069;
    public static final int GL_FRAMEBUFFER_BINDING = 0x8CA6;
    public static final int GL_READ_FRAMEBUFFER_BINDING = 0x8CAA;
    public static final int GL_DRAW_FRAMEBUFFER_BINDING = 0x8CA6;
    public static final int GL_CURRENT_PROGRAM = 0x8B8D;
    public static final int GL_VERTEX_ARRAY_BINDING = 0x85B5;
    public static final int GL_ARRAY_BUFFER_BINDING = 0x8894;
    public static final int GL_ELEMENT_ARRAY_BUFFER_BINDING = 0x8895;
    public static final int GL_PIXEL_UNPACK_BUFFER_BINDING = 0x88EF;
    public static final int GL_PIXEL_PACK_BUFFER_BINDING = 0x88ED;
    public static final int GL_DEPTH_WRITEMASK = 0x0B72;
    public static final int GL_DEPTH_FUNC = 0x0B74;
    public static final int GL_BLEND_SRC_RGB = 0x80C9;
    public static final int GL_BLEND_DST_RGB = 0x80C8;
    public static final int GL_BLEND_SRC_ALPHA = 0x80CB;
    public static final int GL_BLEND_DST_ALPHA = 0x80CA;
    public static final int GL_COLOR_WRITEMASK = 0x0C23;
    public static final int GL_VENDOR = 0x1F00;
    public static final int GL_RENDERER = 0x1F01;
    public static final int GL_VERSION = 0x1F02;
    public static final int GL_EXTENSIONS = 0x1F03;
    public static final int GL_SHADING_LANGUAGE_VERSION = 0x8B8C;

    private static final AtomicInteger NEXT_TEX_ID = new AtomicInteger(1000);
    private static final AtomicInteger NEXT_BUF_ID = new AtomicInteger(1000);
    private static final AtomicInteger NEXT_FBO_ID = new AtomicInteger(1000);
    private static final AtomicInteger NEXT_VAO_ID = new AtomicInteger(1000);
    private static final AtomicInteger NEXT_SHADER_ID = new AtomicInteger(1000);

    private static final class ShimTex {
        final int id;
        @Nullable D3D11Texture texture;
        boolean shimOwned;
        int maxLevel = 0;
        int width;
        int height;
        int internalFormat = GL_RGBA8;
        long shadowAddr;
        int shadowW;
        int shadowH;

        ShimTex(int id, @Nullable D3D11Texture texture, boolean shimOwned) {
            this.id = id;
            this.texture = texture;
            this.shimOwned = shimOwned;
            if (texture != null) {
                this.width = texture.getWidth(0);
                this.height = texture.getHeight(0);
                this.maxLevel = Math.max(0, texture.getMipLevels() - 1);
            }
        }

        void ensureShadow(int w, int h) {
            if (w <= 0 || h <= 0) return;
            if (shadowAddr != NULL && shadowW == w && shadowH == h) return;
            freeShadow();
            shadowAddr = nmemCalloc((long) w * h, 4L);
            shadowW = w;
            shadowH = h;
        }

        void freeShadow() {
            if (shadowAddr != NULL) {
                nmemFree(shadowAddr);
                shadowAddr = NULL;
                shadowW = 0;
                shadowH = 0;
            }
        }
    }

    private static final class ShimBuf {
        long address;
        long size;
        @Nullable D3D11Buffer gpuBuffer;

        long baseAddress() {
            if (gpuBuffer != null && !gpuBuffer.isClosed() && gpuBuffer.cpu != null) {
                return memAddress(gpuBuffer.cpu);
            }
            return address;
        }

        long byteSize() {
            if (gpuBuffer != null && !gpuBuffer.isClosed() && gpuBuffer.cpu != null) {
                return gpuBuffer.cpu.remaining();
            }
            return size;
        }

        void alloc(long newSize) {
            free();
            if (newSize > 0) {
                address = nmemCalloc(1L, newSize);
                size = newSize;
            }
        }

        void free() {
            if (address != NULL) {
                nmemFree(address);
                address = NULL;
                size = 0;
            }
        }
    }

    private static final Map<Integer, ShimTex> TEXTURES = new ConcurrentHashMap<>();
    private static final Map<Integer, ShimBuf> BUFFERS = new ConcurrentHashMap<>();
    private static final Map<Integer, int[]> FBOS = new ConcurrentHashMap<>();

    private static int activeTexUnit = 0;
    private static final int[] boundTex2d = new int[32];
    private static final int[] boundTexCube = new int[32];
    private static int textureBindGeneration = 0;
    private static @Nullable D3D11Sampler defaultLinearSampler;
    private static final Map<Integer, Integer> boundBuffers = new ConcurrentHashMap<>();
    private static int boundDrawFbo = 0;
    private static int boundReadFbo = 0;
    private static int boundVao = 0;
    private static int boundProgram = 0;

    private static int unpackRowLength = 0;
    private static int unpackSkipRows = 0;
    private static int unpackSkipPixels = 0;
    private static int unpackAlignment = 4;
    private static int packRowLength = 0;
    private static int packSkipRows = 0;
    private static int packSkipPixels = 0;
    private static int packAlignment = 4;

    private static boolean blendEnabled = false;
    private static int blendSrcRgb = 1, blendDstRgb = 0, blendSrcAlpha = 1, blendDstAlpha = 0;
    private static boolean depthTestEnabled = false;
    private static boolean depthMask = true;
    private static int depthFunc = 0x0203;
    private static boolean cullEnabled = false;
    private static boolean scissorEnabled = false;
    private static boolean polyOffsetEnabled = false;
    private static boolean logicOpEnabled = false;
    private static boolean colorMaskR = true, colorMaskG = true, colorMaskB = true, colorMaskA = true;
    private static int vpX = 0, vpY = 0, vpW = 854, vpH = 480;
    private static int scX = 0, scY = 0, scW = 854, scH = 480;
    private static float lineWidth = 1.0f;
    private static float clearR = 0f, clearG = 0f, clearB = 0f, clearA = 1f;
    private static double clearDepth = 1.0;

    private D3D11GlShim() {}

    public static int allocTextureId() {
        return NEXT_TEX_ID.getAndIncrement();
    }

    public static int allocBufferId() {
        return NEXT_BUF_ID.getAndIncrement();
    }

    static void attachBuffer(int id, D3D11Buffer buf) {
        ShimBuf sb = new ShimBuf();
        sb.gpuBuffer = buf;
        BUFFERS.put(id, sb);
    }

    static void detachBuffer(int id, D3D11Buffer buf) {
        BUFFERS.computeIfPresent(id, (k, sb) -> sb.gpuBuffer == buf ? null : sb);
    }

    static void attachTexture(int glId, D3D11Texture tex, boolean shimOwned) {
        ShimTex prev = TEXTURES.get(glId);
        if (prev != null) {
            prev.texture = tex;
            prev.shimOwned = shimOwned;
            prev.width = tex.getWidth(0);
            prev.height = tex.getHeight(0);
            prev.maxLevel = Math.max(prev.maxLevel, tex.getMipLevels() - 1);
        } else {
            TEXTURES.put(glId, new ShimTex(glId, tex, shimOwned));
        }
    }

    static void detachTexture(int glId, D3D11Texture tex) {
        ShimTex entry = TEXTURES.get(glId);
        if (entry != null && entry.texture == tex) {
            entry.freeShadow();
            TEXTURES.remove(glId, entry);
        }
    }

    public static int genTexture() {
        int id = allocTextureId();
        TEXTURES.put(id, new ShimTex(id, null, true));
        return id;
    }

    public static void deleteTexture(int id) {
        if (id <= 0) return;
        for (int i = 0; i < boundTex2d.length; i++) {
            if (boundTex2d[i] == id) boundTex2d[i] = 0;
            if (boundTexCube[i] == id) boundTexCube[i] = 0;
        }
        ShimTex entry = TEXTURES.remove(id);
        if (entry != null) {
            entry.freeShadow();
            if (entry.shimOwned && entry.texture != null && !entry.texture.isClosed()) {
                entry.texture.close();
            }
        }
    }

    static D3D11Texture resolveOrCreateForGlTexture(D3D11Device device, GlTexture glt) {
        int id = glt.glId();
        ShimTex entry = TEXTURES.get(id);
        if (entry != null && entry.texture != null && !entry.texture.isClosed()) {
            return entry.texture;
        }
        int w = Math.max(1, glt.getWidth(0));
        int h = Math.max(1, glt.getHeight(0));
        int layers = Math.max(1, glt.getDepthOrLayers());
        int mips = Math.max(1, glt.getMipLevels());
        int usage = glt.usage() | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST;
        D3D11Texture backing = new D3D11Texture(device, usage, glt.getLabel(), glt.getFormat(), w, h, layers, mips, id, true);
        if (entry != null && entry.shadowAddr != NULL && entry.shadowW == w && entry.shadowH == h) {
            device.encoder.uploadRaw(backing, 0, 0, 0, 0, w, h, entry.shadowAddr, w * 4, 4);
        }
        return backing;
    }

    public static void activeTexture(int textureUnit) {
        int idx = textureUnit - GL_TEXTURE0;
        if (idx >= 0 && idx < boundTex2d.length) activeTexUnit = idx;
    }

    public static void bindTexture(int target, int id) {
        if (target == GL_TEXTURE_CUBE_MAP) {
            boundTexCube[activeTexUnit] = id;
        } else {
            boundTex2d[activeTexUnit] = id;
            if (activeTexUnit == 0) textureBindGeneration++;
        }
    }

    public static void bindTexture2D(int id) {
        boundTex2d[activeTexUnit] = id;
        if (activeTexUnit == 0) textureBindGeneration++;
    }

    public static void bindGpuTexture(int unit, @Nullable GpuTexture texture) {
        if (unit >= 0 && unit < boundTex2d.length) activeTexUnit = unit;
        if (texture == null) {
            bindTexture2D(0);
            return;
        }
        int id = 0;
        if (texture instanceof D3D11Texture dt) {
            id = dt.glId();
        } else if (texture instanceof GlTexture gt) {
            D3D11Device dev = D3D11Device.active();
            if (dev != null) resolveOrCreateForGlTexture(dev, gt);
            id = gt.glId();
        }
        bindTexture2D(id);
    }

    static int textureBindGeneration() {
        return textureBindGeneration;
    }

    static @Nullable D3D11Texture getBoundTexture2D(int unit) {
        if (unit < 0 || unit >= boundTex2d.length) return null;
        int id = boundTex2d[unit];
        if (id <= 0) return null;
        ShimTex st = TEXTURES.get(id);
        return (st != null && st.texture != null && !st.texture.isClosed()) ? st.texture : null;
    }

    static @Nullable D3D11Sampler defaultSampler(D3D11Device device) {
        if (defaultLinearSampler == null) {
            defaultLinearSampler = (D3D11Sampler) device.createSampler(
                    AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                    FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
        }
        return defaultLinearSampler;
    }

    private static @Nullable ShimTex currentTex(int target) {
        int id = (target == GL_TEXTURE_CUBE_MAP) ? boundTexCube[activeTexUnit] : boundTex2d[activeTexUnit];
        return id > 0 ? TEXTURES.get(id) : null;
    }

    public static void texParameter(int target, int pname, int param) {
        ShimTex st = currentTex(target);
        if (st == null) return;
        if (pname == GL_TEXTURE_MAX_LEVEL && param >= 0 && param <= 16) {
            st.maxLevel = param;
        }
    }

    public static void texParameterf(int target, int pname, float param) {
    }

    public static int getTexLevelParameter(int target, int level, int pname) {
        ShimTex st = currentTex(target);
        if (st == null) return 0;
        int w = st.texture != null ? st.texture.getWidth(level) : Math.max(1, st.width >> level);
        int h = st.texture != null ? st.texture.getHeight(level) : Math.max(1, st.height >> level);
        return switch (pname) {
            case GL_TEXTURE_WIDTH -> w;
            case GL_TEXTURE_HEIGHT -> h;
            case GL_TEXTURE_INTERNAL_FORMAT -> st.internalFormat;
            default -> 0;
        };
    }

    public static void texImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, @Nullable ByteBuffer pixels) {
        long ptr = pixels != null ? memAddress(pixels) : NULL;
        texImage2DAddr(target, level, internalFormat, width, height, format, type, ptr, false);
    }

    public static void texImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, long pixelsOrOffset) {
        texImage2DAddr(target, level, internalFormat, width, height, format, type, pixelsOrOffset, true);
    }

    private static void texImage2DAddr(int target, int level, int internalFormat, int width, int height, int format, int type, long ptrOrOffset, boolean allowPbo) {
        if (width <= 0 || height <= 0) return;
        ShimTex st = currentTex(target);
        if (st == null) return;
        D3D11Device dev = D3D11Device.active();
        if (dev == null) return;

        st.internalFormat = internalFormat;
        if (level == 0) {
            st.width = width;
            st.height = height;
            TextureFormat tf = mapTextureFormat(internalFormat, format);
            int mips = Math.max(1, st.maxLevel + 1);
            int maxPossible = 32 - Integer.numberOfLeadingZeros(Math.max(width, height));
            mips = Math.min(mips, maxPossible);
            boolean needCreate = st.texture == null || st.texture.isClosed()
                    || (st.shimOwned && (st.texture.getWidth(0) != width || st.texture.getHeight(0) != height || st.texture.getFormat() != tf));
            if (needCreate) {
                if (st.shimOwned && st.texture != null && !st.texture.isClosed()) {
                    D3D11Texture old = st.texture;
                    st.texture = null;
                    old.close();
                }
                int usage = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC;
                if (target == GL_TEXTURE_CUBE_MAP) usage |= GpuTexture.USAGE_CUBEMAP_COMPATIBLE;
                if (tf != TextureFormat.DEPTH32) usage |= GpuTexture.USAGE_RENDER_ATTACHMENT;
                new D3D11Texture(dev, usage, "gl_shim_" + st.id, tf, width, height, target == GL_TEXTURE_CUBE_MAP ? 6 : 1, mips, st.id, true);
            }
        }
        long srcAddr = resolveUnpackAddress(ptrOrOffset, allowPbo);
        if (srcAddr != NULL && st.texture != null && !st.texture.isClosed()) {
            uploadGlPixels(dev, st, level, 0, 0, width, height, format, type, srcAddr);
        }
    }

    public static void texSubImage2D(int target, int level, int x, int y, int width, int height, int format, int type, @Nullable ByteBuffer pixels) {
        long ptr = pixels != null ? memAddress(pixels) : NULL;
        texSubImage2DAddr(target, level, x, y, width, height, format, type, ptr, false);
    }

    public static void texSubImage2D(int target, int level, int x, int y, int width, int height, int format, int type, long pixelsOrOffset) {
        texSubImage2DAddr(target, level, x, y, width, height, format, type, pixelsOrOffset, true);
    }

    private static void texSubImage2DAddr(int target, int level, int x, int y, int width, int height, int format, int type, long ptrOrOffset, boolean allowPbo) {
        if (width <= 0 || height <= 0) return;
        ShimTex st = currentTex(target);
        if (st == null || st.texture == null || st.texture.isClosed()) return;
        D3D11Device dev = D3D11Device.active();
        if (dev == null) return;
        long srcAddr = resolveUnpackAddress(ptrOrOffset, allowPbo);
        if (srcAddr != NULL) {
            uploadGlPixels(dev, st, level, x, y, width, height, format, type, srcAddr);
        }
    }

    private static long resolveUnpackAddress(long ptrOrOffset, boolean allowPbo) {
        if (allowPbo) {
            int pboId = boundBuffers.getOrDefault(GL_PIXEL_UNPACK_BUFFER, 0);
            if (pboId > 0) {
                ShimBuf pbo = BUFFERS.get(pboId);
                if (pbo != null) {
                    long base = pbo.baseAddress();
                    long sz = pbo.byteSize();
                    if (base != NULL && ptrOrOffset >= 0 && ptrOrOffset < sz) {
                        return base + ptrOrOffset;
                    }
                }
                return NULL;
            }
        }
        return ptrOrOffset;
    }

    private static void uploadGlPixels(D3D11Device dev, ShimTex st, int level, int dstX, int dstY, int w, int h, int format, int type, long srcAddr) {
        D3D11Texture tex = st.texture;
        if (tex == null || !tex.hasMip(level)) return;
        int texW = tex.getWidth(level);
        int texH = tex.getHeight(level);
        if (dstX < 0 || dstY < 0 || w <= 0 || h <= 0 || dstX >= texW || dstY >= texH) return;
        if (dstX + w > texW) w = texW - dstX;
        if (dstY + h > texH) h = texH - dstY;
        int srcBpp = switch (format) {
            case GL_RED -> 1;
            case GL_RGB -> 3;
            default -> 4;
        };
        int rowPixels = unpackRowLength > 0 ? unpackRowLength : w;
        int unalignedPitch = rowPixels * srcBpp;
        int align = Math.max(1, unpackAlignment);
        int srcPitch = (unalignedPitch + align - 1) & ~(align - 1);
        long startAddr = srcAddr + (long) unpackSkipRows * srcPitch + (long) unpackSkipPixels * srcBpp;

        boolean bgra = (format == GL_BGRA);
        boolean bgra8888 = (format == GL_BGRA && type == GL_UNSIGNED_INT_8_8_8_8);
        boolean argbBigEndian = (type == GL_UNSIGNED_INT_8_8_8_8 && format == GL_RGBA);
        boolean needsConvert = bgra || argbBigEndian || srcBpp != 4 || (tex.getFormat() == TextureFormat.RGBA8 && srcPitch != w * 4 && level == 0);

        boolean keepShadow = (level == 0 && tex.getFormat() == TextureFormat.RGBA8);
        if (keepShadow) {
            st.ensureShadow(texW, texH);
        }

        if (tex.getFormat() == TextureFormat.RGBA8 && (needsConvert || keepShadow)) {
            ByteBuffer tmp = memAlloc(w * h * 4);
            try {
                long dstBase = memAddress(tmp);
                for (int row = 0; row < h; row++) {
                    long sRow = startAddr + (long) row * srcPitch;
                    long dRow = dstBase + (long) row * w * 4L;
                    if (!bgra && !argbBigEndian && srcBpp == 4) {
                        memCopy(sRow, dRow, (long) w * 4L);
                    } else if (bgra8888 && srcBpp == 4) {
                        for (int col = 0; col < w; col++) {
                            int px = memGetInt(sRow + (long) col * 4L);
                            long d = dRow + (long) col * 4L;
                            memPutByte(d, (byte) ((px >>> 8) & 0xFF));
                            memPutByte(d + 1, (byte) ((px >>> 16) & 0xFF));
                            memPutByte(d + 2, (byte) ((px >>> 24) & 0xFF));
                            memPutByte(d + 3, (byte) (px & 0xFF));
                        }
                    } else if (bgra && srcBpp == 4) {
                        for (int col = 0; col < w; col++) {
                            long s = sRow + (long) col * 4L;
                            long d = dRow + (long) col * 4L;
                            byte b = memGetByte(s);
                            byte g = memGetByte(s + 1);
                            byte r = memGetByte(s + 2);
                            byte a = memGetByte(s + 3);
                            memPutByte(d, r);
                            memPutByte(d + 1, g);
                            memPutByte(d + 2, b);
                            memPutByte(d + 3, a);
                        }
                    } else if (srcBpp == 3) {
                        for (int col = 0; col < w; col++) {
                            long s = sRow + (long) col * 3L;
                            long d = dRow + (long) col * 4L;
                            memPutByte(d, memGetByte(s));
                            memPutByte(d + 1, memGetByte(s + 1));
                            memPutByte(d + 2, memGetByte(s + 2));
                            memPutByte(d + 3, (byte) 255);
                        }
                    } else if (srcBpp == 1) {
                        for (int col = 0; col < w; col++) {
                            byte v = memGetByte(sRow + col);
                            long d = dRow + (long) col * 4L;
                            memPutByte(d, v);
                            memPutByte(d + 1, v);
                            memPutByte(d + 2, v);
                            memPutByte(d + 3, (byte) 255);
                        }
                    } else {
                        for (int col = 0; col < w; col++) {
                            int px = memGetInt(sRow + (long) col * 4L);
                            long d = dRow + (long) col * 4L;
                            memPutByte(d, (byte) ((px >>> 24) & 0xFF));
                            memPutByte(d + 1, (byte) ((px >>> 16) & 0xFF));
                            memPutByte(d + 2, (byte) ((px >>> 8) & 0xFF));
                            memPutByte(d + 3, (byte) (px & 0xFF));
                        }
                    }
                    if (keepShadow && st.shadowAddr != NULL) {
                        memCopy(dRow, st.shadowAddr + ((long) (dstY + row) * texW + dstX) * 4L, (long) w * 4L);
                    }
                }
                dev.encoder.uploadRaw(tex, level, 0, dstX, dstY, w, h, dstBase, w * 4, 4);
            } finally {
                memFree(tmp);
            }
        } else {
            dev.encoder.uploadRaw(tex, level, 0, dstX, dstY, w, h, startAddr, srcPitch, srcBpp);
        }
    }

    public static void generateMipmap(int target) {
        ShimTex st = currentTex(target);
        if (st == null || st.texture == null || st.texture.isClosed()) return;
        D3D11Device dev = D3D11Device.active();
        if (dev == null) return;
        D3D11Texture tex = st.texture;
        if (tex.d3dMips <= 1) return;
        if (tex.canGenerateMips) {
            tex.generateMips();
            return;
        }
        if (st.shadowAddr == NULL || tex.getFormat() != TextureFormat.RGBA8) return;

        int prevW = st.shadowW;
        int prevH = st.shadowH;
        long prevAddr = st.shadowAddr;
        boolean freePrev = false;
        try {
            for (int mip = 1; mip < tex.d3dMips; mip++) {
                int mw = Math.max(1, prevW >> 1);
                int mh = Math.max(1, prevH >> 1);
                long curAddr = nmemAlloc((long) mw * mh * 4L);
                for (int y = 0; y < mh; y++) {
                    int sy0 = Math.min(prevH - 1, y * 2);
                    int sy1 = Math.min(prevH - 1, sy0 + 1);
                    for (int x = 0; x < mw; x++) {
                        int sx0 = Math.min(prevW - 1, x * 2);
                        int sx1 = Math.min(prevW - 1, sx0 + 1);
                        long p00 = prevAddr + ((long) sy0 * prevW + sx0) * 4L;
                        long p10 = prevAddr + ((long) sy0 * prevW + sx1) * 4L;
                        long p01 = prevAddr + ((long) sy1 * prevW + sx0) * 4L;
                        long p11 = prevAddr + ((long) sy1 * prevW + sx1) * 4L;
                        long dst = curAddr + ((long) y * mw + x) * 4L;
                        for (int c = 0; c < 4; c++) {
                            int sum = (memGetByte(p00 + c) & 0xFF) + (memGetByte(p10 + c) & 0xFF)
                                    + (memGetByte(p01 + c) & 0xFF) + (memGetByte(p11 + c) & 0xFF);
                            memPutByte(dst + c, (byte) ((sum + 2) >> 2));
                        }
                    }
                }
                dev.encoder.uploadRaw(tex, mip, 0, 0, 0, mw, mh, curAddr, mw * 4, 4);
                if (freePrev) nmemFree(prevAddr);
                prevAddr = curAddr;
                prevW = mw;
                prevH = mh;
                freePrev = true;
            }
        } finally {
            if (freePrev && prevAddr != NULL) nmemFree(prevAddr);
        }
    }

    public static void getTexImage(int target, int level, int format, int type, long dstAddrOrOffset, boolean allowPbo) {
        ShimTex st = currentTex(target);
        if (st == null || level < 0) return;
        D3D11Texture tex = st.texture;
        boolean fromGpu = tex != null && !tex.isClosed() && tex.getFormat() == TextureFormat.RGBA8 && tex.hasMip(level)
                && (st.shadowAddr == NULL || level > 0 || (tex.usage() & GpuTexture.USAGE_RENDER_ATTACHMENT) != 0);
        D3D11Device dev = D3D11Device.active();
        if (fromGpu ? dev == null : st.shadowAddr == NULL || level != 0) return;
        int count = fromGpu ? tex.getWidth(level) * tex.getHeight(level) : st.shadowW * st.shadowH;
        long bytes = count * 4L;
        long dst = dstAddrOrOffset;
        if (allowPbo) {
            int pboId = boundBuffers.getOrDefault(GL_PIXEL_PACK_BUFFER, 0);
            if (pboId > 0) {
                ShimBuf pbo = BUFFERS.get(pboId);
                long base = pbo != null ? pbo.baseAddress() : NULL;
                if (base == NULL || dstAddrOrOffset < 0 || dstAddrOrOffset + bytes > pbo.byteSize()) return;
                dst = base + dstAddrOrOffset;
            }
        }
        if (dst == NULL) return;
        long src = st.shadowAddr;
        if (fromGpu) {
            dev.encoder.readPixels(tex, level, dst);
            src = dst;
        }
        if (format == GL_BGRA && type == GL_UNSIGNED_INT_8_8_8_8) {
            for (int i = 0; i < count; i++) {
                long s = src + (long) i * 4L;
                int r = memGetByte(s) & 0xFF;
                int g = memGetByte(s + 1) & 0xFF;
                int b = memGetByte(s + 2) & 0xFF;
                int a = memGetByte(s + 3) & 0xFF;
                memPutInt(dst + (long) i * 4L, (b << 24) | (g << 16) | (r << 8) | a);
            }
        } else if (format == GL_BGRA) {
            for (int i = 0; i < count; i++) {
                long s = src + (long) i * 4L;
                long d = dst + (long) i * 4L;
                int rgba = memGetInt(s);
                memPutInt(d, (rgba & 0xFF00FF00) | ((rgba & 0xFF) << 16) | ((rgba >>> 16) & 0xFF));
            }
        } else if (src != dst) {
            memCopy(src, dst, bytes);
        }
    }

    private static TextureFormat mapTextureFormat(int internalFormat, int format) {
        if (internalFormat == GL_DEPTH_COMPONENT || internalFormat == GL_DEPTH_COMPONENT32F || format == GL_DEPTH_COMPONENT) {
            return TextureFormat.DEPTH32;
        }
        if (internalFormat == GL_R8 || format == GL_RED) {
            return TextureFormat.RED8;
        }
        return TextureFormat.RGBA8;
    }

    public static int genBuffer() {
        int id = NEXT_BUF_ID.getAndIncrement();
        BUFFERS.put(id, new ShimBuf());
        return id;
    }

    public static void genBuffers(IntBuffer buffers) {
        for (int i = buffers.position(); i < buffers.limit(); i++) {
            buffers.put(i, genBuffer());
        }
    }

    public static void deleteBuffer(int id) {
        if (id <= 0) return;
        boundBuffers.entrySet().removeIf(e -> e.getValue() == id);
        ShimBuf b = BUFFERS.remove(id);
        if (b != null) b.free();
    }

    public static void deleteBuffers(IntBuffer buffers) {
        for (int i = buffers.position(); i < buffers.limit(); i++) {
            deleteBuffer(buffers.get(i));
        }
    }

    public static void bindBuffer(int target, int id) {
        if (id <= 0) boundBuffers.remove(target);
        else boundBuffers.put(target, id);
    }

    private static @Nullable ShimBuf currentBuf(int target) {
        int id = boundBuffers.getOrDefault(target, 0);
        return id > 0 ? BUFFERS.get(id) : null;
    }

    public static void bufferData(int target, long size, int usage) {
        ShimBuf b = currentBuf(target);
        if (b != null) b.alloc(size);
    }

    public static void bufferData(int target, @Nullable ByteBuffer data, int usage) {
        ShimBuf b = currentBuf(target);
        if (b == null) return;
        if (data == null) {
            b.alloc(0);
            return;
        }
        int len = data.remaining();
        b.alloc(len);
        if (len > 0 && b.address != NULL) {
            memCopy(memAddress(data), b.address, len);
        }
    }

    public static void bufferSubData(int target, long offset, ByteBuffer data) {
        ShimBuf b = currentBuf(target);
        if (b == null || b.address == NULL || data == null) return;
        int len = data.remaining();
        if (offset >= 0 && offset + len <= b.size) {
            memCopy(memAddress(data), b.address + offset, len);
        }
    }

    public static @Nullable ByteBuffer mapBuffer(int target, int access, long length, @Nullable ByteBuffer oldBuffer) {
        ShimBuf b = currentBuf(target);
        if (b == null || b.address == NULL || b.size <= 0) return null;
        long len = (length > 0 && length <= b.size) ? length : b.size;
        return memByteBuffer(b.address, (int) Math.min(len, Integer.MAX_VALUE));
    }

    public static @Nullable ByteBuffer mapBufferRange(int target, long offset, long length, int access) {
        ShimBuf b = currentBuf(target);
        if (b == null || b.address == NULL || offset < 0 || length <= 0 || offset + length > b.size) return null;
        return memByteBuffer(b.address + offset, (int) Math.min(length, Integer.MAX_VALUE));
    }

    public static boolean unmapBuffer(int target) {
        return true;
    }

    public static int genFramebuffer() {
        int id = NEXT_FBO_ID.getAndIncrement();
        FBOS.put(id, new int[2]);
        return id;
    }

    public static void bindFramebuffer(int target, int fbo) {
        if (target == 0x8CA8) {
            boundReadFbo = fbo;
        } else if (target == 0x8CA9) {
            boundDrawFbo = fbo;
        } else {
            boundReadFbo = fbo;
            boundDrawFbo = fbo;
        }
    }

    public static int getFramebuffer(int target) {
        return target == 0x8CA8 ? boundReadFbo : boundDrawFbo;
    }

    public static void deleteFramebuffer(int fbo) {
        if (boundDrawFbo == fbo) boundDrawFbo = 0;
        if (boundReadFbo == fbo) boundReadFbo = 0;
        FBOS.remove(fbo);
    }

    public static void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
        int fbo = getFramebuffer(target);
        int[] att = FBOS.get(fbo);
        if (att != null) {
            if (attachment == 0x8D00 || attachment == 0x821A) att[1] = texture;
            else att[0] = texture;
        }
    }

    public static int genVertexArray() {
        return NEXT_VAO_ID.getAndIncrement();
    }

    public static void bindVertexArray(int vao) {
        boundVao = vao;
    }

    public static int createShader(int type) {
        return NEXT_SHADER_ID.getAndIncrement();
    }

    public static int createProgram() {
        return NEXT_SHADER_ID.getAndIncrement();
    }

    public static void useProgram(int program) {
        boundProgram = program;
    }

    public static void pixelStore(int pname, int param) {
        switch (pname) {
            case GL_UNPACK_ROW_LENGTH -> unpackRowLength = param;
            case GL_UNPACK_SKIP_ROWS -> unpackSkipRows = param;
            case GL_UNPACK_SKIP_PIXELS -> unpackSkipPixels = param;
            case GL_UNPACK_ALIGNMENT -> unpackAlignment = param;
            case GL_PACK_ROW_LENGTH -> packRowLength = param;
            case GL_PACK_SKIP_ROWS -> packSkipRows = param;
            case GL_PACK_SKIP_PIXELS -> packSkipPixels = param;
            case GL_PACK_ALIGNMENT -> packAlignment = param;
        }
    }

    public static void setBlend(boolean enabled) { blendEnabled = enabled; }
    public static void setBlendFuncSeparate(int sRgb, int dRgb, int sA, int dA) {
        blendSrcRgb = sRgb; blendDstRgb = dRgb; blendSrcAlpha = sA; blendDstAlpha = dA;
    }
    public static void setDepthTest(boolean enabled) { depthTestEnabled = enabled; }
    public static void setDepthFunc(int func) { depthFunc = func; }
    public static void setDepthMask(boolean mask) { depthMask = mask; }
    public static void setCull(boolean enabled) { cullEnabled = enabled; }
    public static void setScissorTest(boolean enabled) { scissorEnabled = enabled; }
    public static void setScissorBox(int x, int y, int w, int h) { scX = x; scY = y; scW = w; scH = h; }
    public static void setViewport(int x, int y, int w, int h) { vpX = x; vpY = y; vpW = w; vpH = h; }
    public static void setColorMask(boolean r, boolean g, boolean b, boolean a) {
        colorMaskR = r; colorMaskG = g; colorMaskB = b; colorMaskA = a;
    }
    public static void setPolyOffset(boolean enabled) { polyOffsetEnabled = enabled; }
    public static void setLogicOp(boolean enabled) { logicOpEnabled = enabled; }
    public static void setLineWidth(float w) { lineWidth = w; }
    public static void setClearColor(float r, float g, float b, float a) { clearR = r; clearG = g; clearB = b; clearA = a; }
    public static void setClearDepth(double d) { clearDepth = d; }

    public static boolean isEnabled(int cap) {
        return switch (cap) {
            case GL_BLEND -> blendEnabled;
            case GL_DEPTH_TEST -> depthTestEnabled;
            case GL_CULL_FACE -> cullEnabled;
            case GL_SCISSOR_TEST -> scissorEnabled;
            case GL_POLYGON_OFFSET_FILL -> polyOffsetEnabled;
            case GL_COLOR_LOGIC_OP -> logicOpEnabled;
            default -> false;
        };
    }

    public static boolean getBoolean(int pname) {
        return switch (pname) {
            case GL_DEPTH_WRITEMASK -> depthMask;
            default -> isEnabled(pname);
        };
    }

    public static void getBooleanv(int pname, ByteBuffer dst) {
        if (dst == null || !dst.hasRemaining()) return;
        int p = dst.position();
        if (pname == GL_COLOR_WRITEMASK && dst.remaining() >= 4) {
            dst.put(p, (byte) (colorMaskR ? 1 : 0));
            dst.put(p + 1, (byte) (colorMaskG ? 1 : 0));
            dst.put(p + 2, (byte) (colorMaskB ? 1 : 0));
            dst.put(p + 3, (byte) (colorMaskA ? 1 : 0));
        } else {
            dst.put(p, (byte) (getBoolean(pname) ? 1 : 0));
        }
    }

    public static float getFloat(int pname) {
        return pname == GL_LINE_WIDTH ? lineWidth : 0.0f;
    }

    public static void getFloatv(int pname, FloatBuffer dst) {
        if (dst != null && dst.hasRemaining()) {
            dst.put(dst.position(), getFloat(pname));
        }
    }

    public static void getFloatv(int pname, float[] dst) {
        if (dst != null && dst.length > 0) dst[0] = getFloat(pname);
    }

    public static int getInteger(int pname) {
        return switch (pname) {
            case GL_MAX_TEXTURE_SIZE -> D3D11Device.MAX_TEXTURE_SIZE;
            case GL_ACTIVE_TEXTURE -> GL_TEXTURE0 + activeTexUnit;
            case GL_TEXTURE_BINDING_2D -> boundTex2d[activeTexUnit];
            case GL_FRAMEBUFFER_BINDING -> boundDrawFbo;
            case GL_READ_FRAMEBUFFER_BINDING -> boundReadFbo;
            case GL_CURRENT_PROGRAM -> boundProgram;
            case GL_VERTEX_ARRAY_BINDING -> boundVao;
            case GL_ARRAY_BUFFER_BINDING -> boundBuffers.getOrDefault(GL_ARRAY_BUFFER, 0);
            case GL_ELEMENT_ARRAY_BUFFER_BINDING -> boundBuffers.getOrDefault(GL_ELEMENT_ARRAY_BUFFER, 0);
            case GL_PIXEL_UNPACK_BUFFER_BINDING -> boundBuffers.getOrDefault(GL_PIXEL_UNPACK_BUFFER, 0);
            case GL_PIXEL_PACK_BUFFER_BINDING -> boundBuffers.getOrDefault(GL_PIXEL_PACK_BUFFER, 0);
            case GL_DEPTH_FUNC -> depthFunc;
            case GL_BLEND_SRC_RGB -> blendSrcRgb;
            case GL_BLEND_DST_RGB -> blendDstRgb;
            case GL_BLEND_SRC_ALPHA -> blendSrcAlpha;
            case GL_BLEND_DST_ALPHA -> blendDstAlpha;
            case GL_UNPACK_ROW_LENGTH -> unpackRowLength;
            case GL_UNPACK_SKIP_ROWS -> unpackSkipRows;
            case GL_UNPACK_SKIP_PIXELS -> unpackSkipPixels;
            case GL_UNPACK_ALIGNMENT -> unpackAlignment;
            case GL_PACK_ROW_LENGTH -> packRowLength;
            case GL_PACK_SKIP_ROWS -> packSkipRows;
            case GL_PACK_SKIP_PIXELS -> packSkipPixels;
            case GL_PACK_ALIGNMENT -> packAlignment;
            default -> 0;
        };
    }

    public static void getIntegerv(int pname, IntBuffer dst) {
        if (dst == null || !dst.hasRemaining()) return;
        int p = dst.position();
        if (pname == GL_VIEWPORT && dst.remaining() >= 4) {
            dst.put(p, vpX); dst.put(p + 1, vpY); dst.put(p + 2, vpW); dst.put(p + 3, vpH);
        } else if (pname == GL_SCISSOR_BOX && dst.remaining() >= 4) {
            dst.put(p, scX); dst.put(p + 1, scY); dst.put(p + 2, scW); dst.put(p + 3, scH);
        } else {
            dst.put(p, getInteger(pname));
        }
    }

    public static void getIntegerv(int pname, int[] dst) {
        if (dst == null || dst.length == 0) return;
        if (pname == GL_VIEWPORT && dst.length >= 4) {
            dst[0] = vpX; dst[1] = vpY; dst[2] = vpW; dst[3] = vpH;
        } else if (pname == GL_SCISSOR_BOX && dst.length >= 4) {
            dst[0] = scX; dst[1] = scY; dst[2] = scW; dst[3] = scH;
        } else {
            dst[0] = getInteger(pname);
        }
    }

    public static String getString(int pname) {
        D3D11Device dev = D3D11Device.active();
        return switch (pname) {
            case GL_VENDOR -> dev != null ? dev.getVendor() : "Direct3D 11";
            case GL_RENDERER -> dev != null ? dev.getRenderer() : "Directium";
            case GL_VERSION -> "3.3.0 Directium-Shim";
            case GL_SHADING_LANGUAGE_VERSION -> "3.30";
            case GL_EXTENSIONS -> "";
            default -> "";
        };
    }

    public static int getError() {
        return GL_NO_ERROR;
    }

    static void reset() {
        for (ShimTex st : TEXTURES.values()) {
            st.freeShadow();
            if (st.shimOwned && st.texture != null && !st.texture.isClosed()) {
                try { st.texture.close(); } catch (Throwable ignored) {}
            }
        }
        TEXTURES.clear();
        for (ShimBuf b : BUFFERS.values()) b.free();
        BUFFERS.clear();
        FBOS.clear();
        boundBuffers.clear();
        if (defaultLinearSampler != null) {
            try { defaultLinearSampler.close(); } catch (Throwable ignored) {}
            defaultLinearSampler = null;
        }
        DX11Mod.LOGGER.debug("D3D11GlShim reset");
    }
}
