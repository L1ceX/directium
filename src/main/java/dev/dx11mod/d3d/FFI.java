package dev.dx11mod.d3d;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;

import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentHashMap;

import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.system.libffi.LibFFI.*;

public final class FFI {
    private static final ConcurrentHashMap<String, FFICIF> CIFS = new ConcurrentHashMap<>();
    public static long callCount;

    private FFI() {}

    private static FFIType type(char c) {
        return switch (c) {
            case 'p' -> ffi_type_pointer;
            case 'i' -> ffi_type_uint32;
            case 'f' -> ffi_type_float;
            case 'v' -> ffi_type_void;
            default -> throw new IllegalArgumentException("Unknown FFI type '" + c + "'");
        };
    }

    private static FFICIF cif(String sig) {
        return CIFS.computeIfAbsent(sig, s -> {
            int argc = s.length() - 1;
            FFICIF cif = FFICIF.calloc();
            PointerBuffer argTypes = memAllocPointer(Math.max(argc, 1));
            for (int i = 0; i < argc; i++) {
                argTypes.put(i, type(s.charAt(i + 1)));
            }
            int status = ffi_prep_cif(cif, FFI_DEFAULT_ABI, type(s.charAt(0)), argc == 0 ? null : argTypes);
            if (status != FFI_OK) {
                throw new IllegalStateException("ffi_prep_cif failed for " + s + ": " + status);
            }
            return cif;
        });
    }

    public static long call(long fn, String sig, long... args) {
        callCount++;
        if (fn == NULL) throw new NullPointerException("Null function pointer for " + sig);
        if (args.length != sig.length() - 1) {
            throw new IllegalArgumentException("Signature " + sig + " expects " + (sig.length() - 1) + " args, got " + args.length);
        }
        switch (sig) {
            case "ip": return JNI.invokePI(args[0], fn);
            case "ipii": return JNI.invokePI(args[0], (int) args[1], (int) args[2], fn);
            case "ippiiip": return JNI.callPPPI(args[0], args[1], (int) args[2], (int) args[3], (int) args[4], args[5], fn);
            case "vpp": JNI.invokePJV(args[0], args[1], fn); return 0;
            case "vpi": JNI.invokeJV(args[0], (int) args[1], fn); return 0;
            case "vppi": JNI.invokePJV(args[0], args[1], (int) args[2], fn); return 0;
            case "vpip": JNI.invokePJV(args[0], (int) args[1], args[2], fn); return 0;
            case "vpii": JNI.invokePV(args[0], (int) args[1], (int) args[2], fn); return 0;
            case "vppp": JNI.invokePPPV(args[0], args[1], args[2], fn); return 0;
            case "vpiii": JNI.invokePV(args[0], (int) args[1], (int) args[2], (int) args[3], fn); return 0;
            case "vppii": JNI.invokePPV(args[0], args[1], (int) args[2], (int) args[3], fn); return 0;
            case "vpppi": JNI.invokePJPV(args[0], args[1], args[2], (int) args[3], fn); return 0;
            case "vpiip": JNI.invokePPV(args[0], (int) args[1], (int) args[2], args[3], fn); return 0;
            case "vpiippp": JNI.callPPPPV(args[0], (int) args[1], (int) args[2], args[3], args[4], args[5], fn); return 0;
            case "vpiiiii": JNI.callPV(args[0], (int) args[1], (int) args[2], (int) args[3], (int) args[4], (int) args[5], fn); return 0;
            case "vppippiii": JNI.callPPPPPV(args[0], args[1], args[2], args[3], args[4], (int) args[5], (int) args[6], (int) args[7], fn); return 0;
            case "vppiiiipip": JNI.callPPJJJJJJV(args[0], args[1], args[2], args[3], (int) args[4], args[5], args[6], args[7], args[8], fn); return 0;
            case "vppifi":
                if (args[4] == 0L) {
                    JNI.invokePPPV(args[0], args[1], args[2], Float.intBitsToFloat((int) args[3]), 0.0f, fn);
                    return 0;
                }
                break;
            default: break;
        }
        char retType = sig.charAt(0);
        if (retType != 'p' && sig.indexOf('f') < 0) {
            long[] a = args;
            if (retType == 'v') {
                switch (a.length) {
                    case 1: JNI.invokePV(a[0], fn); return 0;
                    case 2: JNI.invokePJV(a[0], a[1], fn); return 0;
                    case 3: JNI.invokePPPV(a[0], a[1], a[2], fn); return 0;
                    case 4: JNI.invokePPPPV(a[0], a[1], a[2], a[3], fn); return 0;
                    case 5: JNI.invokePPPPPV(a[0], a[1], a[2], a[3], a[4], fn); return 0;
                    case 6: JNI.invokePPPPPPV(a[0], a[1], a[2], a[3], a[4], a[5], fn); return 0;
                    case 7: JNI.invokePPPPPPPV(a[0], a[1], a[2], a[3], a[4], a[5], a[6], fn); return 0;
                    default: break;
                }
            } else {
                switch (a.length) {
                    case 1: return JNI.invokePI(a[0], fn);
                    case 2: return JNI.invokePJI(a[0], a[1], fn);
                    case 3: return JNI.invokePPJI(a[0], a[1], a[2], fn);
                    case 4: return JNI.invokePPPPI(a[0], a[1], a[2], a[3], fn);
                    case 5: return JNI.invokePPPPPI(a[0], a[1], a[2], a[3], a[4], fn);
                    case 6: return JNI.invokePPPPPPI(a[0], a[1], a[2], a[3], a[4], a[5], fn);
                    default: break;
                }
            }
        }
        FFICIF cif = cif(sig);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer slots = stack.calloc(8, Math.max(args.length, 1) * 8);
            PointerBuffer values = stack.mallocPointer(Math.max(args.length, 1));
            long base = memAddress(slots);
            for (int i = 0; i < args.length; i++) {
                memPutLong(base + i * 8L, args[i]);
                values.put(i, base + i * 8L);
            }
            ByteBuffer ret = stack.calloc(8, 8);
            ffi_call(cif, fn, ret, values);
            return sig.charAt(0) == 'i' ? (long) ret.getInt(0) : ret.getLong(0);
        }
    }

    public static long vtbl(long obj, int index) {
        return memGetAddress(memGetAddress(obj) + (long) index * Long.BYTES);
    }

    private static boolean fast(String sig, int params) {
        if (sig.length() != params + 1) {
            throw new IllegalArgumentException("Signature " + sig + " expects " + (sig.length() - 1) + " args, got " + params);
        }
        char ret = sig.charAt(0);
        return (ret == 'v' || ret == 'i') && sig.indexOf('f') < 0;
    }

    public static long com(long obj, int index, String sig) {
        long fn = vtbl(obj, index);
        if (!fast(sig, 1)) return call(fn, sig, obj);
        callCount++;
        if (sig.charAt(0) == 'v') { JNI.invokePV(obj, fn); return 0; }
        return JNI.invokePI(obj, fn);
    }

    public static long com(long obj, int index, String sig, long a) {
        long fn = vtbl(obj, index);
        if (!fast(sig, 2)) return call(fn, sig, obj, a);
        callCount++;
        if (sig.charAt(0) == 'v') { JNI.invokePJV(obj, a, fn); return 0; }
        return JNI.invokePJI(obj, a, fn);
    }

    public static long com(long obj, int index, String sig, long a, long b) {
        long fn = vtbl(obj, index);
        if (!fast(sig, 3)) return call(fn, sig, obj, a, b);
        callCount++;
        if (sig.charAt(0) == 'v') { JNI.invokePPPV(obj, a, b, fn); return 0; }
        return JNI.invokePPJI(obj, a, b, fn);
    }

    public static long com(long obj, int index, String sig, long a, long b, long c) {
        long fn = vtbl(obj, index);
        if (!fast(sig, 4)) return call(fn, sig, obj, a, b, c);
        callCount++;
        if (sig.charAt(0) == 'v') { JNI.invokePPPPV(obj, a, b, c, fn); return 0; }
        return JNI.invokePPPPI(obj, a, b, c, fn);
    }

    public static long com(long obj, int index, String sig, long a, long b, long c, long d) {
        long fn = vtbl(obj, index);
        if ("vppifi".equals(sig) && d == 0L) {
            callCount++;
            JNI.invokePPPV(obj, a, b, Float.intBitsToFloat((int) c), 0.0f, fn);
            return 0;
        }
        if (!fast(sig, 5)) return call(fn, sig, obj, a, b, c, d);
        callCount++;
        if (sig.charAt(0) == 'v') { JNI.invokePPPPPV(obj, a, b, c, d, fn); return 0; }
        return JNI.invokePPPPPI(obj, a, b, c, d, fn);
    }

    public static long com(long obj, int index, String sig, long a, long b, long c, long d, long e) {
        long fn = vtbl(obj, index);
        if (!fast(sig, 6)) return call(fn, sig, obj, a, b, c, d, e);
        callCount++;
        if (sig.charAt(0) == 'v') { JNI.invokePPPPPPV(obj, a, b, c, d, e, fn); return 0; }
        return JNI.invokePPPPPPI(obj, a, b, c, d, e, fn);
    }

    public static long com(long obj, int index, String sig, long a, long b, long c, long d, long e, long f) {
        long fn = vtbl(obj, index);
        if (!fast(sig, 7) || sig.charAt(0) != 'v') return call(fn, sig, obj, a, b, c, d, e, f);
        callCount++;
        JNI.invokePPPPPPPV(obj, a, b, c, d, e, f, fn);
        return 0;
    }

    public static long com(long obj, int index, String sig, long a, long b, long c, long d, long e, long f, long g) {
        long fn = vtbl(obj, index);
        if (!fast(sig, 8) || sig.charAt(0) != 'v' || sig.charAt(6) != 'i' || sig.charAt(7) != 'i' || sig.charAt(8) != 'i') {
            return call(fn, sig, obj, a, b, c, d, e, f, g);
        }
        callCount++;
        JNI.callPPPPPV(obj, a, b, c, d, (int) e, (int) f, (int) g, fn);
        return 0;
    }

    public static long com(long obj, int index, String sig, long a, long b, long c, long d, long e, long f, long g, long h) {
        long fn = vtbl(obj, index);
        if (!fast(sig, 9) || sig.charAt(0) != 'v' || sig.charAt(5) != 'i') {
            return call(fn, sig, obj, a, b, c, d, e, f, g, h);
        }
        callCount++;
        JNI.callPPJJJJJJV(obj, a, b, c, (int) d, e, f, g, h, fn);
        return 0;
    }

    public static void callV(long fn, long a) {
        callCount++;
        JNI.invokePV(a, fn);
    }

    public static void callV(long fn, long a, long b) {
        callCount++;
        JNI.invokePJV(a, b, fn);
    }

    public static void callV(long fn, long a, long b, long c) {
        callCount++;
        JNI.invokePPPV(a, b, c, fn);
    }

    public static void callV(long fn, long a, long b, long c, long d) {
        callCount++;
        JNI.invokePPPPV(a, b, c, d, fn);
    }

    public static void callV(long fn, long a, long b, long c, long d, long e) {
        callCount++;
        JNI.invokePPPPPV(a, b, c, d, e, fn);
    }

    public static void callV(long fn, long a, long b, long c, long d, long e, long f) {
        callCount++;
        JNI.invokePPPPPPV(a, b, c, d, e, f, fn);
    }

    public static void callV(long fn, long a, long b, long c, long d, long e, long f, long g) {
        callCount++;
        JNI.invokePPPPPPPV(a, b, c, d, e, f, g, fn);
    }

    public static int callI(long fn, long a) {
        callCount++;
        return JNI.invokePI(a, fn);
    }

    public static int callI(long fn, long a, long b, long c) {
        callCount++;
        return JNI.invokePPJI(a, b, c, fn);
    }

    public static int callI(long fn, long a, long b, long c, long d, long e) {
        callCount++;
        return JNI.invokePPPPPI(a, b, c, d, e, fn);
    }

    public static int callI(long fn, long a, long b, long c, long d, long e, long f) {
        callCount++;
        return JNI.invokePPPPPPI(a, b, c, d, e, f, fn);
    }

    public static void callClearDsv(long fn, long ctx, long dsv, int clearFlags, float depth) {
        callCount++;
        JNI.invokePPPV(ctx, dsv, clearFlags & 0xFFFFFFFFL, depth, 0.0f, fn);
    }

    public static void callUpdateSubresource1(long fn, long ctx1, long dst, int dstSub, long box, long src,
                                              int rowPitch, int depthPitch, int copyFlags) {
        callCount++;
        JNI.callPPPPPV(ctx1, dst, dstSub & 0xFFFFFFFFL, box, src, rowPitch, depthPitch, copyFlags, fn);
    }

    public static void callCopySubresourceRegion(long fn, long ctx, long dst, int dstSub, int dstX, int dstY, int dstZ,
                                                 long src, int srcSub, long box) {
        callCount++;
        JNI.callPPJJJJJJV(ctx, dst, dstSub & 0xFFFFFFFFL, dstX & 0xFFFFFFFFL, dstY, dstZ & 0xFFFFFFFFL, src, srcSub & 0xFFFFFFFFL, box, fn);
    }

    public static long com(long obj, int index, String sig, long... args) {
        long[] full = new long[args.length + 1];
        full[0] = obj;
        System.arraycopy(args, 0, full, 1, args.length);
        return call(vtbl(obj, index), sig, full);
    }

    public static long f(float v) {
        return Float.floatToRawIntBits(v) & 0xFFFFFFFFL;
    }
}
