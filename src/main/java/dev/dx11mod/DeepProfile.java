package dev.dx11mod;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class DeepProfile {
    public static final boolean ENABLED = "true".equals(System.getProperty("dx11mod.deepProfile"));

    private DeepProfile() {}

    private static long presentNsSum;
    private static long[] presentSamples = new long[4096];
    private static int presentSampleCount;
    private static long chunkYieldNsSum;
    private static int chunkYieldParks;
    private static long presentBlitCpuNs;
    private static long renderLevelNs;
    private static long setupRenderNs;
    private static long compileSectionsNs;
    private static long prepareChunksNs;
    private static long guiRenderNs;
    private static long runTickNs;

    public static long d3dDraws, d3dMaps, d3dUpdateSub, d3dUploadBytes;
    public static long d3dRtvBinds, d3dVsBinds, d3dPsBinds, d3dCbBinds, d3dSrvBinds, d3dVbBinds, d3dIbBinds;

    private static final class PassStat {
        int opened, bound, draws, clears;
    }
    private static final Map<String, PassStat> passStats = new HashMap<>(64);
    private static PassStat activePassStat;

    public static long tdPages, tdBands, tdSolidDraws, tdSolidInsts, tdCutoutDraws, tdCutoutInsts;
    public static long tdSortedRuns, tdSortedRunDraws, tdSortedSingleDraws, tdSortedQuads, tdSortedIbQuads, tdDirtyRuns, tdVisSections;
    public static final int MAX_BANDS = 6;
    private static final long[] tdBandSolidInsts = new long[MAX_BANDS];
    private static final long[] tdBandCutoutInsts = new long[MAX_BANDS];
    private static final long[] tdBandLodSolidInsts = new long[MAX_BANDS];
    private static final long[] tdBandLodCutoutInsts = new long[MAX_BANDS];
    public static int tdFrames;

    public static void recordBandInsts(int band, int solid, int cutout, int lodSolid, int lodCutout) {
        if (!ENABLED || band < 0 || band >= MAX_BANDS) return;
        tdBandSolidInsts[band] += solid;
        tdBandCutoutInsts[band] += cutout;
        tdBandLodSolidInsts[band] += lodSolid;
        tdBandLodCutoutInsts[band] += lodCutout;
    }

    public static final java.util.concurrent.atomic.LongAdder nbHits = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbMissEmpty = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbMissCoord = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbMissRange = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbCasFail = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbMissNs = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbTotalNs = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbInvChunk = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbInvLight = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbInvShift = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder nbInvAll = new java.util.concurrent.atomic.LongAdder();
    public static long nbThrottledSkips;

    private static boolean vigSeen, fogSeen;
    private static float vigLastB, vigLastSkipPct;
    private static float fogLastEnvStart, fogLastEnvEnd, fogLastRdStart, fogLastRdEnd, fogLastA, fogLastNoFog;

    public static void recordVignette(float brightness, float skipPct) {
        if (!ENABLED) return;
        vigSeen = true;
        vigLastB = brightness;
        vigLastSkipPct = skipPct;
    }

    public static void recordFogDiag(float envStart, float envEnd, float rdStart, float rdEnd, float fogA, float noFogMax) {
        if (!ENABLED) return;
        fogSeen = true;
        fogLastEnvStart = envStart;
        fogLastEnvEnd = envEnd;
        fogLastRdStart = rdStart;
        fogLastRdEnd = rdEnd;
        fogLastA = fogA;
        fogLastNoFog = noFogMax;
    }

    public static void recordPresent(long nanos) {
        if (!ENABLED) return;
        presentNsSum += nanos;
        if (presentSampleCount == presentSamples.length) {
            presentSamples = Arrays.copyOf(presentSamples, presentSamples.length * 2);
        }
        presentSamples[presentSampleCount++] = nanos;
    }

    public static void recordChunkYield(long nanos) {
        if (!ENABLED) return;
        chunkYieldNsSum += nanos;
        chunkYieldParks++;
    }

    public static void recordPresentBlitCpu(long nanos) {
        if (!ENABLED) return;
        presentBlitCpuNs += nanos;
    }

    public static void recordRenderLevel(long nanos) {
        if (!ENABLED) return;
        renderLevelNs += nanos;
    }

    public static void recordSetupRender(long nanos) {
        if (!ENABLED) return;
        setupRenderNs += nanos;
    }

    public static void recordCompileSections(long nanos) {
        if (!ENABLED) return;
        compileSectionsNs += nanos;
    }

    public static void recordPrepareChunks(long nanos) {
        if (!ENABLED) return;
        prepareChunksNs += nanos;
    }

    public static void recordGuiRender(long nanos) {
        if (!ENABLED) return;
        guiRenderNs += nanos;
    }

    public static void recordRunTick(long nanos) {
        if (!ENABLED) return;
        runTickNs += nanos;
    }

    public static void passCreated(String rawLabel) {
        if (!ENABLED) return;
        String label = normalizePassLabel(rawLabel);
        PassStat st = passStats.get(label);
        if (st == null) {
            st = new PassStat();
            passStats.put(label, st);
        }
        st.opened++;
        activePassStat = st;
    }

    public static void passBound() {
        if (!ENABLED || activePassStat == null) return;
        activePassStat.bound++;
    }

    public static void passCleared() {
        if (!ENABLED || activePassStat == null) return;
        activePassStat.clears++;
    }

    public static void passDraw() {
        if (!ENABLED) return;
        d3dDraws++;
        if (activePassStat != null) activePassStat.draws++;
    }

    public static void passClosed() {
        activePassStat = null;
    }

    private static final Map<String, String> LABEL_CACHE = new HashMap<>(128);

    private static String normalizePassLabel(String raw) {
        if (raw == null || raw.isEmpty()) return "<unnamed>";
        String cached = LABEL_CACHE.get(raw);
        if (cached != null) return cached;
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), 40));
        boolean inDigits = false;
        for (int i = 0; i < raw.length() && sb.length() < 40; i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                if (!inDigits) {
                    sb.append('#');
                    inDigits = true;
                }
            } else {
                sb.append(c);
                inDigits = false;
            }
        }
        String norm = sb.toString();
        if (LABEL_CACHE.size() < 256) LABEL_CACHE.put(raw, norm);
        return norm;
    }

    public static void resetWindow() {
        if (!ENABLED) return;
        presentNsSum = 0;
        presentSampleCount = 0;
        chunkYieldNsSum = 0;
        chunkYieldParks = 0;
        presentBlitCpuNs = 0;
        renderLevelNs = 0;
        setupRenderNs = 0;
        compileSectionsNs = 0;
        prepareChunksNs = 0;
        guiRenderNs = 0;
        runTickNs = 0;
        d3dDraws = d3dMaps = d3dUpdateSub = d3dUploadBytes = 0;
        d3dRtvBinds = d3dVsBinds = d3dPsBinds = d3dCbBinds = d3dSrvBinds = d3dVbBinds = d3dIbBinds = 0;
        passStats.clear();
        activePassStat = null;
        tdPages = tdBands = tdSolidDraws = tdSolidInsts = tdCutoutDraws = tdCutoutInsts = 0;
        tdSortedRuns = tdSortedRunDraws = tdSortedSingleDraws = tdSortedQuads = tdSortedIbQuads = tdDirtyRuns = tdVisSections = 0;
        tdFrames = 0;
        Arrays.fill(tdBandSolidInsts, 0L);
        Arrays.fill(tdBandCutoutInsts, 0L);
        Arrays.fill(tdBandLodSolidInsts, 0L);
        Arrays.fill(tdBandLodCutoutInsts, 0L);
        nbHits.reset(); nbMissEmpty.reset(); nbMissCoord.reset(); nbMissRange.reset(); nbCasFail.reset(); nbMissNs.reset(); nbTotalNs.reset();
        nbInvChunk.reset(); nbInvLight.reset(); nbInvShift.reset(); nbInvAll.reset();
        nbThrottledSkips = 0;
        vigSeen = false;
        fogSeen = false;
    }

    public static void logWindow(int frames, long elapsedNanos) {
        if (!ENABLED || frames <= 0) return;
        double f = frames;
        double frameUs = elapsedNanos / (1000.0 * f);
        double presentAvgUs = presentSampleCount > 0 ? (presentNsSum / (1000.0 * presentSampleCount)) : 0.0;
        double presentP99Us = 0.0;
        double presentMaxMs = 0.0;
        if (presentSampleCount > 0) {
            Arrays.sort(presentSamples, 0, presentSampleCount);
            presentP99Us = presentSamples[Math.min(presentSampleCount - 1, (int) (presentSampleCount * 0.99))] / 1000.0;
            presentMaxMs = presentSamples[presentSampleCount - 1] / 1_000_000.0;
        }
        double yieldUs = chunkYieldNsSum / (1000.0 * f);
        double blitUs = presentBlitCpuNs / (1000.0 * f);
        double levelUs = renderLevelNs / (1000.0 * f);
        double setupUs = setupRenderNs / (1000.0 * f);
        double compileUs = compileSectionsNs / (1000.0 * f);
        double prepUs = prepareChunksNs / (1000.0 * f);
        double guiUs = guiRenderNs / (1000.0 * f);
        double tickUs = runTickNs / (1000.0 * f);
        double otherUs = Math.max(0.0, frameUs - (levelUs + guiUs + blitUs + presentAvgUs + yieldUs));
        String stage = FlightBench.stageName();
        String jfrTag = jfrActiveStage != null ? " jfr=" + jfrActiveStage : "";

        DX11Mod.LOGGER.info(String.format(Locale.ROOT,
                "[prof-cpu] %sframe=%.0fus | level=%.0fus (setup=%.0f compile=%.0f prep=%.0f) gui=%.0fus blitCpu=%.0fus present=%.0fus (p99=%.0fus max=%.2fms) yield=%.0fus (%d) tick=%.0fus other=%.0fus%s",
                stage.isEmpty() ? "" : stage + " ",
                frameUs, levelUs, setupUs, compileUs, prepUs, guiUs, blitUs,
                presentAvgUs, presentP99Us, presentMaxMs, yieldUs, chunkYieldParks, tickUs, otherUs, jfrTag));

        if (d3dDraws > 0 || d3dRtvBinds > 0 || d3dMaps > 0 || d3dUpdateSub > 0) {
            DX11Mod.LOGGER.info(String.format(Locale.ROOT,
                    "[d3d-calls] draws=%.1f maps=%.1f upSub=%.1f upload=%.1fKB | rtv=%.1f vs=%.1f ps=%.1f cb=%.1f srv=%.1f vb=%.1f ib=%.1f per frame",
                    d3dDraws / f, d3dMaps / f, d3dUpdateSub / f, d3dUploadBytes / (1024.0 * f),
                    d3dRtvBinds / f, d3dVsBinds / f, d3dPsBinds / f, d3dCbBinds / f, d3dSrvBinds / f, d3dVbBinds / f, d3dIbBinds / f));
        }

        if (!passStats.isEmpty()) {
            List<Map.Entry<String, PassStat>> entries = new ArrayList<>(passStats.entrySet());
            entries.sort((a, b) -> {
                int c = Integer.compare(b.getValue().draws, a.getValue().draws);
                return c != 0 ? c : Integer.compare(b.getValue().opened, a.getValue().opened);
            });
            StringBuilder sb = new StringBuilder("[d3d-passes]");
            int shown = 0;
            for (Map.Entry<String, PassStat> e : entries) {
                if (shown++ >= 14) break;
                PassStat st = e.getValue();
                sb.append(String.format(Locale.ROOT, " %s(op=%.1f bnd=%.1f drw=%.1f clr=%.1f)",
                        e.getKey(), st.opened / f, st.bound / f, st.draws / f, st.clears / f));
            }
            DX11Mod.LOGGER.info(sb.toString());
        }

        if (tdFrames > 0) {
            double tf = tdFrames;
            DX11Mod.LOGGER.info(String.format(Locale.ROOT,
                    "[terrain-detail] visSec=%.0f pages=%.1f bands=%.1f | solid=%.1f drw (%.0f inst) cutout=%.1f drw (%.0f inst) | sortedRuns=%.1f (drw=%.1f) singleDrw=%.1f quads=%.0f (ib=%.0f) dirtyRuns=%.1f",
                    tdVisSections / tf, tdPages / tf, tdBands / tf,
                    tdSolidDraws / tf, tdSolidInsts / tf, tdCutoutDraws / tf, tdCutoutInsts / tf,
                    tdSortedRuns / tf, tdSortedRunDraws / tf, tdSortedSingleDraws / tf, tdSortedQuads / tf, tdSortedIbQuads / tf, tdDirtyRuns / tf));
            StringBuilder bb = new StringBuilder("[gpu-bands]");
            for (int b = 0; b < MAX_BANDS; b++) {
                double s = tdBandSolidInsts[b] / tf, c = tdBandCutoutInsts[b] / tf;
                double ls = tdBandLodSolidInsts[b] / tf, lc = tdBandLodCutoutInsts[b] / tf;
                if (s > 0.0 || c > 0.0 || ls > 0.0 || lc > 0.0) {
                    if (ls > 0.0 || lc > 0.0) {
                        bb.append(String.format(Locale.ROOT, " B%d(S=%.0f,C=%.0f,LS=%.0f,LC=%.0f)", b, s, c, ls, lc));
                    } else {
                        bb.append(String.format(Locale.ROOT, " B%d(S=%.0f,C=%.0f)", b, s, c));
                    }
                }
            }
            DX11Mod.LOGGER.info(bb.toString());
        }

        long hits = nbHits.sum();
        long missE = nbMissEmpty.sum();
        long missC = nbMissCoord.sum();
        long missR = nbMissRange.sum();
        long totalNb = hits + missE + missC + missR;
        long invChunk = nbInvChunk.sum();
        long invLight = nbInvLight.sum();
        long invShift = nbInvShift.sum();
        long invAll = nbInvAll.sum();
        if (totalNb > 0 || nbThrottledSkips > 0 || (invChunk + invLight + invShift + invAll) > 0) {
            double hitPct = totalNb > 0 ? (100.0 * hits / totalNb) : 100.0;
            DX11Mod.LOGGER.info(String.format(Locale.ROOT,
                    "[neighbor-cache] calls=%.1f/f hit=%.1f%% (missEmpty=%.1f missCoord=%.1f missRange=%.1f casFail=%.1f missUs=%.1f/f totalUs=%.1f/f) inv(chunk=%d light=%d shift=%d all=%d) throttleSkip=%.1f/f",
                    totalNb / f, hitPct, missE / f, missC / f, missR / f, nbCasFail.sum() / f,
                    nbMissNs.sum() / (1000.0 * f), nbTotalNs.sum() / (1000.0 * f),
                    invChunk, invLight, invShift, invAll, nbThrottledSkips / f));
        }
        if (vigSeen) {
            DX11Mod.LOGGER.info(String.format(Locale.ROOT,
                    "[gui-diag] vignette b=%.4f skip=%.1f%%", vigLastB, vigLastSkipPct));
        }
        if (fogSeen) {
            DX11Mod.LOGGER.info(String.format(Locale.ROOT,
                    "[fog-diag] env=%.1f..%.1f rd=%.1f..%.1f fogA=%.3f noFogMax=%.1f",
                    fogLastEnvStart, fogLastEnvEnd, fogLastRdStart, fogLastRdEnd, fogLastA, fogLastNoFog));
        }

        resetWindow();
    }

    private static Recording activeRecording;
    private static String jfrActiveStage;
    private static boolean orbitJfrStarted, orbitJfrDone;
    private static boolean forwardJfrStarted, forwardJfrDone;
    private static final List<String> pendingJfrStages = new ArrayList<>();
    private static final List<Path> pendingJfrFiles = new ArrayList<>();

    public static void tickFlightJfr(String stage, double t, double stageDuration) {
        if (!ENABLED) return;
        double startAt = Math.min(25.0, stageDuration * 0.55);

        if ("orbit".equals(stage)) {
            if (!orbitJfrStarted && t >= startAt) {
                orbitJfrStarted = true;
                startStageJfr("orbit");
            }
        } else if ("forward".equals(stage)) {
            if (!forwardJfrStarted && t >= startAt) {
                forwardJfrStarted = true;
                startStageJfr("forward");
            }
        }
    }

    public static void finishStageJfr(String stage) {
        if (!ENABLED) return;
        if ("orbit".equals(stage) && orbitJfrStarted && !orbitJfrDone) {
            orbitJfrDone = true;
            stopStageJfr("orbit");
        } else if ("forward".equals(stage) && forwardJfrStarted && !forwardJfrDone) {
            forwardJfrDone = true;
            stopStageJfr("forward");
        }
    }

    private static void startStageJfr(String stage) {
        if (activeRecording != null) return;
        try {
            Recording rec = new Recording();
            rec.setName("Directium-XRay-" + stage);
            rec.setToDisk(true);
            rec.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(2));
            rec.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(2));
            rec.enable("jdk.ObjectAllocationSample").with("throttle", "500/s");
            rec.enable("jdk.GarbageCollection");
            rec.enable("jdk.GCHeapSummary");
            rec.enable("jdk.ThreadPark").withThreshold(Duration.ofMillis(1));
            rec.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofMillis(1));
            rec.enable("jdk.CPULoad").withPeriod(Duration.ofSeconds(1));
            rec.start();
            activeRecording = rec;
            jfrActiveStage = stage;
            DX11Mod.LOGGER.info("[jfr] started {} steady recording (2ms sampling)", stage);
        } catch (Throwable t) {
            DX11Mod.LOGGER.warn("[jfr] failed to start {} recording: {}", stage, t.toString());
        }
    }

    private static void stopStageJfr(String stage) {
        Recording rec = activeRecording;
        if (rec == null) return;
        activeRecording = null;
        jfrActiveStage = null;
        try {
            rec.stop();
            Path dir = net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath().resolve("logs");
            Files.createDirectories(dir);
            Path out = dir.resolve("directium_xray_" + stage + ".jfr");
            rec.dump(out);
            rec.close();
            pendingJfrStages.add(stage);
            pendingJfrFiles.add(out);
            DX11Mod.LOGGER.info("[jfr] stopped {} recording -> {}", stage, out.getFileName());
        } catch (Throwable t) {
            DX11Mod.LOGGER.warn("[jfr] failed to dump {} recording: {}", stage, t.toString());
            try { rec.close(); } catch (Throwable ignored) {}
        }
    }

    public static void finishAndSummarizeAllJfr() {
        if (!ENABLED) return;
        if (activeRecording != null && jfrActiveStage != null) {
            stopStageJfr(jfrActiveStage);
        }
        for (int i = 0; i < pendingJfrStages.size(); i++) {
            summarizeJfrFile(pendingJfrStages.get(i), pendingJfrFiles.get(i));
        }
        pendingJfrStages.clear();
        pendingJfrFiles.clear();
    }

    private static void summarizeJfrFile(String stage, Path jfrPath) {
        if (!Files.exists(jfrPath)) return;
        String tag = "[jfr-" + stage + "]";
        try (RecordingFile rf = new RecordingFile(jfrPath)) {
            int renderJavaSamples = 0, renderNativeSamples = 0, totalExecSamples = 0;
            Map<String, Integer> renderSelf = new HashMap<>();
            Map<String, Integer> renderIncl = new HashMap<>();
            Map<String, Integer> renderNativeSelf = new HashMap<>();
            Map<String, Integer> renderNativeIncl = new HashMap<>();
            Map<String, Integer> threadCounts = new HashMap<>();
            Map<String, Integer> workerSelf = new HashMap<>();
            Map<String, Long> allocBytesByFrame = new HashMap<>();
            long totalAllocBytes = 0;
            int gcCount = 0;
            double gcTotalMs = 0, gcMaxMs = 0;
            int parkCount = 0;
            double parkTotalMs = 0;
            Map<String, Double> parkByMethod = new HashMap<>();
            double cpuJvmSum = 0, cpuSysSum = 0;
            int cpuLoadCount = 0;

            while (rf.hasMoreEvents()) {
                RecordedEvent ev = rf.readEvent();
                String name = ev.getEventType().getName();
                if ("jdk.ExecutionSample".equals(name)) {
                    totalExecSamples++;
                    RecordedThread th = ev.getThread("sampledThread");
                    String tName = th != null ? normalizeThreadName(th.getJavaName()) : "unknown";
                    threadCounts.merge(tName, 1, Integer::sum);
                    RecordedStackTrace st = ev.getStackTrace();
                    if (st == null) continue;
                    List<RecordedFrame> frames = st.getFrames();
                    if (frames.isEmpty()) continue;
                    if ("Render thread".equals(tName)) {
                        renderJavaSamples++;
                        String top = formatFrame(frames.get(0));
                        renderSelf.merge(top, 1, Integer::sum);
                        recordInclusive(frames, renderIncl);
                    } else {
                        String top = formatFrame(frames.get(0));
                        workerSelf.merge(tName + " :: " + top, 1, Integer::sum);
                    }
                } else if ("jdk.NativeMethodSample".equals(name)) {
                    RecordedThread th = ev.getThread("sampledThread");
                    String tName = th != null ? normalizeThreadName(th.getJavaName()) : "unknown";
                    RecordedStackTrace st = ev.getStackTrace();
                    if (st == null || st.getFrames().isEmpty()) continue;
                    if ("Render thread".equals(tName)) {
                        renderNativeSamples++;
                        List<RecordedFrame> frames = st.getFrames();
                        renderNativeSelf.merge(formatFrame(frames.get(0)), 1, Integer::sum);
                        recordInclusive(frames, renderNativeIncl);
                    }
                } else if ("jdk.ObjectAllocationSample".equals(name)) {
                    long weight = ev.getLong("weight");
                    totalAllocBytes += weight;
                    RecordedStackTrace st = ev.getStackTrace();
                    if (st != null && !st.getFrames().isEmpty()) {
                        String site = firstInterestingFrame(st.getFrames());
                        RecordedClass cls = ev.getClass("objectClass");
                        String clsName = cls != null ? shortClassName(cls.getName()) : "?";
                        allocBytesByFrame.merge(site + " [" + clsName + "]", weight, Long::sum);
                    }
                } else if ("jdk.GarbageCollection".equals(name)) {
                    gcCount++;
                    double ms = ev.getDuration().toNanos() / 1e6;
                    gcTotalMs += ms;
                    if (ms > gcMaxMs) gcMaxMs = ms;
                } else if ("jdk.ThreadPark".equals(name)) {
                    RecordedThread th = ev.getThread();
                    if (th != null && "Render thread".equals(th.getJavaName())) {
                        double ms = ev.getDuration().toNanos() / 1e6;
                        parkCount++;
                        parkTotalMs += ms;
                        RecordedStackTrace st = ev.getStackTrace();
                        if (st != null && !st.getFrames().isEmpty()) {
                            String site = firstInterestingFrame(st.getFrames());
                            parkByMethod.merge(site, ms, Double::sum);
                        }
                    }
                } else if ("jdk.CPULoad".equals(name)) {
                    cpuJvmSum += (ev.getFloat("jvmUser") + ev.getFloat("jvmSystem")) * 100.0;
                    cpuSysSum += ev.getFloat("machineTotal") * 100.0;
                    cpuLoadCount++;
                }
            }

            double jvmCpu = cpuLoadCount > 0 ? cpuJvmSum / cpuLoadCount : 0.0;
            double sysCpu = cpuLoadCount > 0 ? cpuSysSum / cpuLoadCount : 0.0;
            DX11Mod.LOGGER.info(String.format(Locale.ROOT,
                    "%s SUMMARY: execSamples=%d (renderJava=%d renderNative=%d) | cpuLoad: jvm=%.1f%% machine=%.1f%% | GC: %d runs total=%.1fms max=%.1fms | renderParks: %d total=%.1fms | allocSample=%.1fMB",
                    tag, totalExecSamples, renderJavaSamples, renderNativeSamples, jvmCpu, sysCpu,
                    gcCount, gcTotalMs, gcMaxMs, parkCount, parkTotalMs, totalAllocBytes / (1024.0 * 1024.0)));

            logTopInt(tag + " THREADS", threadCounts, totalExecSamples, 12);
            logTopInt(tag + " RENDER-SELF", renderSelf, renderJavaSamples, 25);
            logTopInt(tag + " RENDER-INCL", renderIncl, renderJavaSamples, 25);
            logTopInt(tag + " RENDER-NATIVE-SELF", renderNativeSelf, renderNativeSamples, 15);
            logTopInt(tag + " RENDER-NATIVE-INCL", renderNativeIncl, renderNativeSamples, 15);
            logTopInt(tag + " WORKERS-SELF", workerSelf, Math.max(1, totalExecSamples - renderJavaSamples), 15);

            if (!allocBytesByFrame.isEmpty()) {
                List<Map.Entry<String, Long>> list = new ArrayList<>(allocBytesByFrame.entrySet());
                list.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
                int shown = 0;
                for (Map.Entry<String, Long> e : list) {
                    if (shown++ >= 15) break;
                    double pct = totalAllocBytes > 0 ? e.getValue() * 100.0 / totalAllocBytes : 0.0;
                    DX11Mod.LOGGER.info(String.format(Locale.ROOT, "%s ALLOC #%02d: %5.1f%% (%6.1fMB) %s",
                            tag, shown, pct, e.getValue() / (1024.0 * 1024.0), e.getKey()));
                }
            }
            if (!parkByMethod.isEmpty()) {
                List<Map.Entry<String, Double>> list = new ArrayList<>(parkByMethod.entrySet());
                list.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
                int shown = 0;
                for (Map.Entry<String, Double> e : list) {
                    if (shown++ >= 8) break;
                    DX11Mod.LOGGER.info(String.format(Locale.ROOT, "%s RENDER-PARK #%02d: %6.1fms %s",
                            tag, shown, e.getValue(), e.getKey()));
                }
            }
        } catch (Throwable t) {
            DX11Mod.LOGGER.warn("{} failed to summarize {}: {}", tag, jfrPath, t.toString());
        }
    }

    private static void logTopInt(String prefix, Map<String, Integer> map, int denom, int limit) {
        if (map.isEmpty() || denom <= 0) return;
        List<Map.Entry<String, Integer>> list = new ArrayList<>(map.entrySet());
        list.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed());
        int shown = 0;
        for (Map.Entry<String, Integer> e : list) {
            if (shown++ >= limit) break;
            double pct = e.getValue() * 100.0 / denom;
            DX11Mod.LOGGER.info(String.format(Locale.ROOT, "%s #%02d: %5.1f%% (%4d) %s",
                    prefix, shown, pct, e.getValue(), e.getKey()));
        }
    }

    private static void recordInclusive(List<RecordedFrame> frames, Map<String, Integer> dest) {
        int limit = Math.min(frames.size(), 32);
        String[] seen = new String[limit];
        int seenCount = 0;
        for (int i = 0; i < limit; i++) {
            RecordedFrame rf = frames.get(i);
            if (isBoilerplateRoot(rf)) continue;
            String f = formatFrame(rf);
            boolean dup = false;
            for (int j = 0; j < seenCount; j++) {
                if (seen[j].equals(f)) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                seen[seenCount++] = f;
                dest.merge(f, 1, Integer::sum);
            }
        }
    }

    private static boolean isBoilerplateRoot(RecordedFrame rf) {
        RecordedMethod m = rf.getMethod();
        if (m == null || m.getType() == null) return true;
        String cn = m.getType().getName();
        String mn = m.getName();
        if (cn.contains("LambdaForm$") || cn.startsWith("net.fabricmc.loader.") || cn.startsWith("net.fabricmc.devlaunchinjector.")) return true;
        if (cn.endsWith(".Main") && "main".equals(mn)) return true;
        if (cn.endsWith(".Minecraft") && "run".equals(mn)) return true;
        return false;
    }

    private static String firstInterestingFrame(List<RecordedFrame> frames) {
        for (RecordedFrame f : frames) {
            RecordedMethod m = f.getMethod();
            if (m == null || m.getType() == null) continue;
            String cn = m.getType().getName();
            if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")) continue;
            return formatFrame(f);
        }
        return formatFrame(frames.get(0));
    }

    private static String formatFrame(RecordedFrame f) {
        RecordedMethod m = f.getMethod();
        if (m == null) return "<unknown>";
        String cls = m.getType() != null ? shortClassName(m.getType().getName()) : "?";
        return cls + "." + m.getName();
    }

    private static String shortClassName(String full) {
        if (full == null) return "?";
        int idx = full.lastIndexOf('.');
        if (idx > 0) {
            int prev = full.lastIndexOf('.', idx - 1);
            if (prev >= 0) return full.substring(prev + 1);
        }
        return full;
    }

    private static String normalizeThreadName(String name) {
        if (name == null || name.isBlank()) return "unnamed";
        if (name.equals("Render thread") || name.equals("Server thread")) return name;
        return name.replaceAll("#?\\d+", "#");
    }
}
