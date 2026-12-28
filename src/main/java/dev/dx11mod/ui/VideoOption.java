package dev.dx11mod.ui;

import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public final class VideoOption<T> {
    public enum Impact {
        NONE("directium.impact.none", 0xFFAAAAAA),
        LOW("directium.impact.low", 0xFF55FF55),
        MEDIUM("directium.impact.medium", 0xFFFFFF55),
        HIGH("directium.impact.high", 0xFFFF5555),
        VARIES("directium.impact.varies", 0xFFCCCCCC);

        public final String key;
        public final int color;

        Impact(String key, int color) {
            this.key = key;
            this.color = color;
        }
    }

    public enum ApplyMode {
        LIVE("directium.apply.live", 0xFFAAAAAA),
        REBUILD("directium.apply.rebuild", 0xFFCCCCCC),
        TEXTURE_RELOAD("directium.apply.textures", 0xFFCCCCCC),
        RESTART("directium.apply.restart", 0xFFFFAA00);

        public final String key;
        public final int color;

        ApplyMode(String key, int color) {
            this.key = key;
            this.color = color;
        }
    }

    public enum Kind { TOGGLE, INT_SLIDER, BIPOLAR_SLIDER, CYCLER }

    public final String id;
    public final String nameKey;
    public final String descKey;
    public final String searchKeywords;
    public final Kind kind;
    public final Impact impact;
    public final ApplyMode applyMode;

    private final Supplier<T> reader;
    private final Consumer<T> writer;
    private final BooleanSupplier enabledCheck;
    private final Function<T, Component> formatter;

    public final int min;
    public int max;
    public final int step;
    public final List<T> cycleValues;

    private boolean caution;
    private T original;
    private T pending;

    private VideoOption(String id, String nameKey, String descKey, String searchKeywords,
                        Kind kind, Impact impact, ApplyMode applyMode,
                        Supplier<T> reader, Consumer<T> writer, BooleanSupplier enabledCheck,
                        Function<T, Component> formatter,
                        int min, int max, int step, List<T> cycleValues) {
        this.id = id;
        this.nameKey = nameKey;
        this.descKey = descKey;
        this.searchKeywords = searchKeywords;
        this.kind = kind;
        this.impact = impact;
        this.applyMode = applyMode;
        this.reader = reader;
        this.writer = writer;
        this.enabledCheck = enabledCheck;
        this.formatter = formatter;
        this.min = min;
        this.max = max;
        this.step = Math.max(1, step);
        this.cycleValues = cycleValues;
        syncFromLive();
    }

    public static VideoOption<Boolean> toggle(String id, String nameKey, String descKey, String keywords,
                                              Impact impact, ApplyMode applyMode,
                                              Supplier<Boolean> reader, Consumer<Boolean> writer) {
        return toggle(id, nameKey, descKey, keywords, impact, applyMode, reader, writer, () -> true);
    }

    public static VideoOption<Boolean> toggle(String id, String nameKey, String descKey, String keywords,
                                              Impact impact, ApplyMode applyMode,
                                              Supplier<Boolean> reader, Consumer<Boolean> writer,
                                              BooleanSupplier enabledCheck) {
        return new VideoOption<>(id, nameKey, descKey, keywords, Kind.TOGGLE, impact, applyMode,
                reader, writer, enabledCheck,
                v -> Component.translatable(Boolean.TRUE.equals(v) ? "options.on" : "options.off"),
                0, 1, 1, List.of());
    }

    public static VideoOption<Integer> slider(String id, String nameKey, String descKey, String keywords,
                                              Impact impact, ApplyMode applyMode,
                                              int min, int max, int step,
                                              Supplier<Integer> reader, Consumer<Integer> writer,
                                              Function<Integer, Component> formatter) {
        return slider(id, nameKey, descKey, keywords, impact, applyMode, min, max, step, reader, writer, () -> true, formatter);
    }

    public static VideoOption<Integer> slider(String id, String nameKey, String descKey, String keywords,
                                              Impact impact, ApplyMode applyMode,
                                              int min, int max, int step,
                                              Supplier<Integer> reader, Consumer<Integer> writer,
                                              BooleanSupplier enabledCheck,
                                              Function<Integer, Component> formatter) {
        return new VideoOption<>(id, nameKey, descKey, keywords, Kind.INT_SLIDER, impact, applyMode,
                reader, writer, enabledCheck, formatter, min, max, step, List.of());
    }

    public static VideoOption<Integer> bipolarSlider(String id, String nameKey, String descKey, String keywords,
                                                     Impact impact, ApplyMode applyMode,
                                                     int min, int max, int step,
                                                     Supplier<Integer> reader, Consumer<Integer> writer,
                                                     Function<Integer, Component> formatter) {
        return new VideoOption<>(id, nameKey, descKey, keywords, Kind.BIPOLAR_SLIDER, impact, applyMode,
                reader, writer, () -> true, formatter, min, max, step, List.of());
    }

    public static <E> VideoOption<E> cycler(String id, String nameKey, String descKey, String keywords,
                                            Impact impact, ApplyMode applyMode,
                                            List<E> values,
                                            Supplier<E> reader, Consumer<E> writer,
                                            Function<E, Component> formatter) {
        return cycler(id, nameKey, descKey, keywords, impact, applyMode, values, reader, writer, () -> true, formatter);
    }

    public static <E> VideoOption<E> cycler(String id, String nameKey, String descKey, String keywords,
                                            Impact impact, ApplyMode applyMode,
                                            List<E> values,
                                            Supplier<E> reader, Consumer<E> writer,
                                            BooleanSupplier enabledCheck,
                                            Function<E, Component> formatter) {
        return new VideoOption<>(id, nameKey, descKey, keywords, Kind.CYCLER, impact, applyMode,
                reader, writer, enabledCheck, formatter, 0, Math.max(0, values.size() - 1), 1, List.copyOf(values));
    }

    public VideoOption<T> withCaution() {
        this.caution = true;
        return this;
    }

    public boolean isCaution() {
        return caution;
    }

    public boolean isSlider() {
        return kind == Kind.INT_SLIDER || kind == Kind.BIPOLAR_SLIDER;
    }

    public void syncFromLive() {
        T live = reader.get();
        this.original = live;
        this.pending = live;
    }

    public void refresh() {
        if (!isDirty()) syncFromLive();
    }

    public T pending() { return pending; }
    public T original() { return original; }
    public void setPending(T value) { this.pending = value; }
    public boolean isDirty() { return !Objects.equals(original, pending); }
    public void undo() { this.pending = this.original; }
    public boolean isEnabled() { return enabledCheck.getAsBoolean(); }

    public void commit() {
        if (!isDirty()) return;
        writer.accept(pending);
        this.original = this.pending;
    }

    public Component name() { return Component.translatable(nameKey); }
    public Component description() { return Component.translatable(descKey); }
    public Component formattedValue() { return formatter.apply(pending); }

    @SuppressWarnings("unchecked")
    public void toggleValue() {
        if (kind == Kind.TOGGLE) {
            setPending((T) Boolean.valueOf(!Boolean.TRUE.equals(pending)));
        }
    }

    public void cycle(int delta) {
        if (kind != Kind.CYCLER || cycleValues.isEmpty()) return;
        int idx = cycleValues.indexOf(pending);
        if (idx < 0) idx = 0;
        int next = Math.floorMod(idx + delta, cycleValues.size());
        setPending(cycleValues.get(next));
    }

    @SuppressWarnings("unchecked")
    public void setSliderFraction(double fraction) {
        if (!isSlider()) return;
        double clamped = Math.max(0.0, Math.min(1.0, fraction));
        int span = Math.max(1, max - min);
        int raw = min + (int) Math.round(clamped * span);
        int snapped = min + ((raw - min + step / 2) / step) * step;
        snapped = Math.max(min, Math.min(max, snapped));
        setPending((T) Integer.valueOf(snapped));
    }

    @SuppressWarnings("unchecked")
    public void nudgeSlider(int steps) {
        if (!isSlider()) return;
        int cur = pending instanceof Integer i ? i : min;
        int next = Math.max(min, Math.min(max, cur + steps * step));
        setPending((T) Integer.valueOf(next));
    }

    public double sliderFraction() {
        if (!isSlider() || max <= min) return 0.0;
        int cur = pending instanceof Integer i ? i : min;
        return Math.max(0.0, Math.min(1.0, (double) (cur - min) / (double) (max - min)));
    }

    public record Group(List<VideoOption<?>> options) {}

    public record Page(String id, String titleKey, List<Group> groups) {}
}
