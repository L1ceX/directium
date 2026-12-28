package dev.dx11mod;

import net.minecraft.core.IdMap;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PaletteResize;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.function.Predicate;

public final class SectionSnapshots {
    public static volatile boolean ENABLED = !"false".equals(System.getProperty("dx11mod.fastSectionCopy"));

    public static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.fastSectionCopy"));
    }

    private static final ThreadLocal<int[]> COPYING_DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    private SectionSnapshots() {}

    public interface Cacheable<T> {
        PalettedContainer<T> dx11mod$cachedCopy();
    }

    @SuppressWarnings("unchecked")
    public static <T> PalettedContainer<T> copy(PalettedContainer<T> states) {
        if (!ENABLED) return states.copy();
        int[] depth = COPYING_DEPTH.get();
        depth[0]++;
        try {
            if (states instanceof Cacheable<?> cacheable) {
                return ((Cacheable<T>) cacheable).dx11mod$cachedCopy();
            }
            return states.copy();
        } finally {
            depth[0]--;
        }
    }

    public static boolean snapshotting() {
        return COPYING_DEPTH.get()[0] > 0;
    }

    public static final class FrozenPalette<T> implements Palette<T> {
        private final Object[] values;

        public FrozenPalette(Palette<T> source) {
            values = new Object[source.getSize()];
            for (int i = 0; i < values.length; i++) values[i] = source.valueFor(i);
        }

        @Override
        @SuppressWarnings("unchecked")
        public T valueFor(int id) {
            return (T) values[id];
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean maybeHas(Predicate<T> predicate) {
            for (Object value : values) if (predicate.test((T) value)) return true;
            return false;
        }

        @Override
        public int getSize() {
            return values.length;
        }

        @Override
        public Palette<T> copy() {
            return this;
        }

        @Override
        public int idFor(T value, PaletteResize<T> resize) {
            throw new UnsupportedOperationException("Meshing snapshots are read-only");
        }

        @Override
        public void read(FriendlyByteBuf buf, IdMap<T> ids) {
            throw new UnsupportedOperationException("Meshing snapshots are read-only");
        }

        @Override
        public void write(FriendlyByteBuf buf, IdMap<T> ids) {
            throw new UnsupportedOperationException("Meshing snapshots are read-only");
        }

        @Override
        public int getSerializedSize(IdMap<T> ids) {
            throw new UnsupportedOperationException("Meshing snapshots are read-only");
        }
    }
}
