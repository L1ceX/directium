package dev.dx11mod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

public final class SpriteActivity {
    public static volatile boolean ENABLED = !"false".equals(System.getProperty("dx11mod.animateVisibleOnly"));

    public static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.animateVisibleOnly"));
    }

    public interface Tracked {
        boolean dx11mod$isAnimated();

        long dx11mod$activeFrame();

        void dx11mod$setActiveFrame(long frame);
    }

    public static int atlasLoads;

    private static long markEpoch = 1;
    private static long lastMarkMs;
    private static final Map<SpriteContents.AnimationState, SpriteContents> OWNERS =
            java.util.Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<SectionTracker> BUILDING = ThreadLocal.withInitial(SectionTracker::new);
    private static final SpriteContents[] NONE = new SpriteContents[0];

    private static final class SectionTracker {
        boolean active;
        SpriteContents[] items = new SpriteContents[16];
        int count;
        @Nullable String namespace;

        void reset() {
            active = true;
            count = 0;
            namespace = null;
        }

        void add(SpriteContents contents) {
            for (int i = 0; i < count; i++) {
                if (items[i] == contents) return;
            }
            if (count == items.length) items = java.util.Arrays.copyOf(items, count << 1);
            items[count++] = contents;
        }

        SpriteContents[] finish() {
            active = false;
            if (count == 0) return NONE;
            SpriteContents[] out = java.util.Arrays.copyOf(items, count);
            java.util.Arrays.fill(items, 0, count, null);
            count = 0;
            return out;
        }
    }

    private SpriteActivity() {}

    public static void registerAnimation(SpriteContents.@Nullable AnimationState state, SpriteContents owner) {
        if (state != null) {
            OWNERS.put(state, owner);
            NAMESPACES.clear();
        }
    }

    private static final Map<String, SpriteContents[]> NAMESPACES = new java.util.concurrent.ConcurrentHashMap<>();

    private static SpriteContents[] animatedIn(String namespace) {
        java.util.LinkedHashSet<SpriteContents> found = new java.util.LinkedHashSet<>();
        synchronized (OWNERS) {
            for (SpriteContents contents : OWNERS.values()) {
                if (contents.name().getNamespace().equals(namespace)) found.add(contents);
            }
        }
        return found.toArray(NONE);
    }

    public static void usedNamespace(String namespace) {
        if (!ENABLED) return;
        SectionTracker tracker = BUILDING.get();
        if (!tracker.active || namespace.equals(tracker.namespace)) return;
        tracker.namespace = namespace;
        for (SpriteContents contents : NAMESPACES.computeIfAbsent(namespace, SpriteActivity::animatedIn)) tracker.add(contents);
    }

    public static void beginSection() {
        if (ENABLED) BUILDING.get().reset();
    }

    public static SpriteContents[] endSection() {
        SectionTracker tracker = BUILDING.get();
        if (!ENABLED) {
            if (tracker.active) tracker.finish();
            return NONE;
        }
        return tracker.finish();
    }

    public static void used(@Nullable TextureAtlasSprite sprite) {
        if (!ENABLED || sprite == null) return;
        SpriteContents contents = sprite.contents();
        if (!((Tracked) contents).dx11mod$isAnimated()) return;
        SectionTracker tracker = BUILDING.get();
        if (tracker.active) {
            tracker.add(contents);
        } else if (Minecraft.getInstance().isSameThread()) {
            ((Tracked) contents).dx11mod$setActiveFrame(markEpoch);
        }
    }

    public static boolean shouldMark(long nowMs) {
        if (!ENABLED) return false;
        if (nowMs - lastMarkMs >= 250L || lastMarkMs == 0L) {
            lastMarkMs = nowMs;
            markEpoch++;
            return true;
        }
        return false;
    }

    public static boolean shouldMark() {
        return shouldMark(net.minecraft.util.Util.getMillis());
    }

    public static void visible(SpriteContents @Nullable [] sprites) {
        if (sprites == null) return;
        long epoch = markEpoch;
        for (int i = 0, n = sprites.length; i < n; i++) {
            Tracked t = (Tracked) sprites[i];
            if (t.dx11mod$activeFrame() != epoch) t.dx11mod$setActiveFrame(epoch);
        }
    }

    public static boolean shouldDraw(SpriteContents.AnimationState state) {
        if (!ENABLED) return true;
        SpriteContents owner = OWNERS.get(state);
        return owner == null || markEpoch - ((Tracked) owner).dx11mod$activeFrame() <= 4;
    }
}
