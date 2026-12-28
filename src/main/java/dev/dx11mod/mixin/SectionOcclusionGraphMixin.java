package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.dx11mod.CullStats;
import dev.dx11mod.FastVisibility;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.function.Consumer;

@Mixin(SectionOcclusionGraph.class)
public abstract class SectionOcclusionGraphMixin {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final boolean ANGLE_CULL = !"false".equals(System.getProperty("dx11mod.angleCull"));
    private static final int BIT_DOWN = 1 << Direction.DOWN.ordinal();
    private static final int BIT_UP = 1 << Direction.UP.ordinal();
    private static final int BIT_NORTH = 1 << Direction.NORTH.ordinal();
    private static final int BIT_SOUTH = 1 << Direction.SOUTH.ordinal();
    private static final int BIT_WEST = 1 << Direction.WEST.ordinal();
    private static final int BIT_EAST = 1 << Direction.EAST.ordinal();
    private static final int ADVANCED_CULLING_SECTION_DISTANCE = 3;
    private static final double SECTION_DIAGONAL = Math.ceil(Math.sqrt(3.0) * 16.0);
    private static final double INV_SECTION_DIAGONAL = 1.0 / SECTION_DIAGONAL;
    private static final LongOpenHashSet DX11MOD$EMPTY_SENTINEL = new LongOpenHashSet(0);

    @Shadow private ViewArea viewArea;
    @Shadow private boolean needsFullUpdate;

    private static final int[] OPPOSITE_ORD = new int[DIRECTIONS.length];
    private static final int[] AXIS_BY_DIR = new int[DIRECTIONS.length];
    private static final int[] DIR_STEP_X = new int[DIRECTIONS.length];
    private static final int[] DIR_STEP_Y = new int[DIRECTIONS.length];
    private static final int[] DIR_STEP_Z = new int[DIRECTIONS.length];
    private static final int[] OPPOSITE_MASK_LUT = new int[64];
    static {
        for (int i = 0; i < DIRECTIONS.length; i++) {
            Direction d = DIRECTIONS[i];
            OPPOSITE_ORD[i] = d.getOpposite().ordinal();
            AXIS_BY_DIR[i] = d.getAxis().ordinal();
            DIR_STEP_X[i] = d.getStepX();
            DIR_STEP_Y[i] = d.getStepY();
            DIR_STEP_Z[i] = d.getStepZ();
        }
        for (int m = 0; m < 64; m++) {
            int opp = 0;
            for (int d = 0; d < 6; d++) {
                if ((m & (1 << OPPOSITE_ORD[d])) != 0) opp |= 1 << d;
            }
            OPPOSITE_MASK_LUT[m] = opp;
        }
    }

    private static final class EmptyBitSnapshot {
        long[] bits = new long[0];
        int minX, minY, minZ;
        int gx, gy, gz;
        final LongOpenHashSet overflow = new LongOpenHashSet(16);
        boolean hasOverflow;
    }

    private static final class SoaSlot {
        SectionOcclusionGraph.GraphStorage storage;
        SectionOcclusionGraph.SectionToNodeMap nodeMap;
        int sectionCount;
        long[] bits = new long[0];
        byte[] dirs = new byte[0];
        byte[] srcDirs = new byte[0];
        short[] steps = new short[0];
        long[] sectionNodes = new long[0];

        void resetFor(SectionOcclusionGraph.GraphStorage storage, int count) {
            this.storage = storage;
            this.nodeMap = storage.sectionToNodeMap;
            int bitWords = (count + 63) >>> 6;
            if (bits.length < bitWords) {
                bits = new long[bitWords];
            } else {
                Arrays.fill(bits, 0, bitWords, 0L);
            }
            if (dirs.length < count) {
                dirs = new byte[count];
                srcDirs = new byte[count];
                steps = new short[count];
                sectionNodes = new long[count];
            }
            this.sectionCount = count;
        }

        void detach() {
            storage = null;
            nodeMap = null;
        }
    }

    private static final ThreadLocal<byte[]> NEIGHBORS_KNOWN = ThreadLocal.withInitial(() -> new byte[0]);
    private static final ThreadLocal<int[]> LUT_SCRATCH = ThreadLocal.withInitial(() -> new int[0]);
    private static final ThreadLocal<int[]> BFS_QUEUE = ThreadLocal.withInitial(() -> new int[4096]);
    private static final ThreadLocal<Boolean> DX11MOD$IN_PARTIAL = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Unique private SoaSlot dx11mod$soa0;
    @Unique private SoaSlot dx11mod$soa1;
    @Unique private SoaSlot dx11mod$soa2;
    @Unique private volatile SoaSlot dx11mod$activeSoa;
    @Unique private volatile SoaSlot dx11mod$pendingSoa;

    @Unique private EmptyBitSnapshot dx11mod$emptySnap0;
    @Unique private EmptyBitSnapshot dx11mod$emptySnap1;
    @Unique private volatile EmptyBitSnapshot dx11mod$fullEmptySnap;
    @Unique private int dx11mod$emptyIdx;
    @Unique private final ArrayDeque<SectionOcclusionGraph.Node> dx11mod$partialQueue = new ArrayDeque<>(64);
    @Unique private int[] dx11mod$partialSeeds = new int[64];
    @Unique private int dx11mod$partialSeedCount;

    private static final double ANGLE_SLACK = 22.0;

    @Unique private boolean dx11mod$hasFullUpdate;
    @Unique private boolean dx11mod$lastSmartCull;
    @Unique private SectionPos dx11mod$lastAreaCam;
    @Unique private SectionPos dx11mod$lastCamSection;
    @Unique private double dx11mod$lastCamX, dx11mod$lastCamY, dx11mod$lastCamZ;

    @Unique private boolean dx11mod$grewPartially;
    @Unique private boolean dx11mod$forceFull;
    @Unique private long dx11mod$lastFullNanos;
    private static final long REBUILD_AFTER_GROWTH_NANOS = 500_000_000L;

    private long dx11mod$started;

    @Inject(method = "update", at = @At("HEAD"), require = 0)
    private void dx11mod$rebuildAfterGrowth(CallbackInfo ci) {
        if (dx11mod$grewPartially && CullStats.FAST
                && System.nanoTime() - dx11mod$lastFullNanos >= REBUILD_AFTER_GROWTH_NANOS) {
            needsFullUpdate = true;
            dx11mod$forceFull = true;
        }
    }

    @Inject(method = "waitAndReset", at = @At("RETURN"), require = 0)
    private void dx11mod$onReset(ViewArea area, CallbackInfo ci) {
        dx11mod$hasFullUpdate = false;
        dx11mod$grewPartially = false;
        dx11mod$forceFull = false;
        dx11mod$lastAreaCam = null;
        dx11mod$lastCamSection = null;
        dx11mod$activeSoa = null;
        dx11mod$pendingSoa = null;
        if (dx11mod$soa0 != null) dx11mod$soa0.detach();
        if (dx11mod$soa1 != null) dx11mod$soa1.detach();
        if (dx11mod$soa2 != null) dx11mod$soa2.detach();
        dx11mod$fullEmptySnap = null;
        dx11mod$partialSeedCount = 0;
    }

    @Inject(method = "scheduleFullUpdate", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$cameraHysteresis(boolean smartCull, Camera camera, Vec3 cameraPos,
                                          LongOpenHashSet emptySections, CallbackInfo ci) {
        if (!CullStats.FAST) return;
        ViewArea area = viewArea;
        if (area == null) return;
        SectionPos areaCam = area.getCameraSectionPos();
        SectionPos camSec = SectionPos.of(cameraPos);
        if (dx11mod$hasFullUpdate
                && !dx11mod$forceFull
                && smartCull == dx11mod$lastSmartCull
                && areaCam.equals(dx11mod$lastAreaCam)
                && camSec.equals(dx11mod$lastCamSection)) {
            double dx = cameraPos.x - dx11mod$lastCamX;
            double dy = cameraPos.y - dx11mod$lastCamY;
            double dz = cameraPos.z - dx11mod$lastCamZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > 1e-6 && distSq < 49.0) {
                needsFullUpdate = false;
                ci.cancel();
                return;
            }
        }
        dx11mod$forceFull = false;
        dx11mod$grewPartially = false;
        dx11mod$lastFullNanos = System.nanoTime();
        dx11mod$hasFullUpdate = true;
        dx11mod$lastSmartCull = smartCull;
        dx11mod$lastAreaCam = areaCam;
        dx11mod$lastCamSection = camSec;
        dx11mod$lastCamX = cameraPos.x;
        dx11mod$lastCamY = cameraPos.y;
        dx11mod$lastCamZ = cameraPos.z;
    }

    @Redirect(method = "scheduleFullUpdate", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;clone()Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;"),
            require = 0)
    private LongOpenHashSet dx11mod$reuseEmptySectionsClone(LongOpenHashSet original) {
        ViewArea area = viewArea;
        if (!CullStats.FAST || area == null) return original.clone();
        int idx = dx11mod$emptyIdx;
        dx11mod$emptyIdx = idx ^ 1;
        EmptyBitSnapshot snap = idx == 0 ? dx11mod$emptySnap0 : dx11mod$emptySnap1;
        if (snap == null) {
            snap = new EmptyBitSnapshot();
            if (idx == 0) dx11mod$emptySnap0 = snap;
            else dx11mod$emptySnap1 = snap;
        }
        LevelHeightAccessor height = area.getLevelHeightAccessor();
        int vd = area.getViewDistance();
        SectionPos areaCam = area.getCameraSectionPos();
        int gx = vd * 2 + 1;
        int gy = height.getSectionsCount();
        int gz = gx;
        int minX = areaCam.x() - vd;
        int minY = height.getMinSectionY();
        int minZ = areaCam.z() - vd;
        int totalBits = gx * gy * gz;
        int words = (totalBits + 63) >>> 6;
        if (snap.bits.length < words) {
            snap.bits = new long[words];
        } else {
            Arrays.fill(snap.bits, 0, words, 0L);
        }
        snap.minX = minX;
        snap.minY = minY;
        snap.minZ = minZ;
        snap.gx = gx;
        snap.gy = gy;
        snap.gz = gz;
        if (snap.hasOverflow) {
            snap.overflow.clear();
            snap.hasOverflow = false;
        }
        long[] eBits = snap.bits;
        int gxM1 = gx - 1, gyM1 = gy - 1, gzM1 = gz - 1;
        LongIterator it = original.iterator();
        while (it.hasNext()) {
            long sn = it.nextLong();
            int ex = SectionPos.x(sn) - minX;
            int ey = SectionPos.y(sn) - minY;
            int ez = SectionPos.z(sn) - minZ;
            if ((ex | (gxM1 - ex) | ey | (gyM1 - ey) | ez | (gzM1 - ez)) >= 0) {
                int bitIdx = (ez * gy + ey) * gx + ex;
                eBits[bitIdx >>> 6] |= 1L << bitIdx;
            } else {
                snap.overflow.add(sn);
                snap.hasOverflow = true;
            }
        }
        dx11mod$fullEmptySnap = snap;
        return DX11MOD$EMPTY_SENTINEL;
    }

    @Inject(method = "runPartialUpdate", at = @At("HEAD"), require = 0)
    private void dx11mod$enterPartial(CallbackInfo ci) {
        DX11MOD$IN_PARTIAL.set(Boolean.TRUE);
        dx11mod$partialSeedCount = 0;
    }

    @Inject(method = "runPartialUpdate", at = @At("RETURN"), require = 0)
    private void dx11mod$exitPartial(CallbackInfo ci) {
        dx11mod$partialSeedCount = 0;
        DX11MOD$IN_PARTIAL.set(Boolean.FALSE);
    }

    @Redirect(method = "runPartialUpdate", at = @At(value = "INVOKE",
            target = "Lcom/google/common/collect/Queues;newArrayDeque()Ljava/util/ArrayDeque;"),
            require = 0)
    private ArrayDeque<SectionOcclusionGraph.Node> dx11mod$reusePartialQueue() {
        dx11mod$partialQueue.clear();
        return dx11mod$partialQueue;
    }

    @WrapOperation(method = "runPartialUpdate", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph$SectionToNodeMap;get(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;)Lnet/minecraft/client/renderer/SectionOcclusionGraph$Node;"),
            require = 0)
    private SectionOcclusionGraph.Node dx11mod$partialLookupFromSoa(SectionOcclusionGraph.SectionToNodeMap map,
                                                                    SectionRenderDispatcher.RenderSection section,
                                                                    Operation<SectionOcclusionGraph.Node> original) {
        if (!CullStats.FAST || section == null) return original.call(map, section);
        SoaSlot soa = dx11mod$soaForMap(map);
        if (soa == null) return original.call(map, section);
        int idx = section.index;
        if (idx >= 0 && idx < soa.sectionCount
                && (soa.bits[idx >>> 6] & (1L << idx)) != 0L
                && soa.sectionNodes[idx] == section.getSectionNode()) {
            int count = dx11mod$partialSeedCount;
            if (count == dx11mod$partialSeeds.length) {
                dx11mod$partialSeeds = Arrays.copyOf(dx11mod$partialSeeds, count * 2);
            }
            dx11mod$partialSeeds[count] = idx;
            dx11mod$partialSeedCount = count + 1;
        }
        return null;
    }

    @WrapOperation(method = "getNode", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph$SectionToNodeMap;get(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;)Lnet/minecraft/client/renderer/SectionOcclusionGraph$Node;"),
            require = 0)
    private SectionOcclusionGraph.Node dx11mod$getNodeFromSoa(SectionOcclusionGraph.SectionToNodeMap map,
                                                              SectionRenderDispatcher.RenderSection section,
                                                              Operation<SectionOcclusionGraph.Node> original) {
        if (section == null) return null;
        SoaSlot soa = dx11mod$soaForMap(map);
        if (soa == null) return original.call(map, section);
        int idx = section.index;
        if (idx >= 0 && idx < soa.sectionCount
                && (soa.bits[idx >>> 6] & (1L << idx)) != 0L
                && soa.sectionNodes[idx] == section.getSectionNode()) {
            return dx11mod$materializeNode(section, soa, idx);
        }
        return null;
    }

    @Unique
    private static SectionOcclusionGraph.Node dx11mod$materializeNode(SectionRenderDispatcher.RenderSection section,
                                                                      SoaSlot soa, int idx) {
        SectionOcclusionGraph.Node node = new SectionOcclusionGraph.Node(section, null, soa.steps[idx] & 0xFFFF);
        node.directions = soa.dirs[idx];
        int src = soa.srcDirs[idx] & 0x3F;
        while (src != 0) {
            int d = Integer.numberOfTrailingZeros(src);
            src &= src - 1;
            node.addSourceDirection(DIRECTIONS[d]);
        }
        return node;
    }

    @Unique
    private SoaSlot dx11mod$soaForMap(SectionOcclusionGraph.SectionToNodeMap map) {
        SoaSlot active = dx11mod$activeSoa;
        if (active != null && active.nodeMap == map) return active;
        SoaSlot pending = dx11mod$pendingSoa;
        if (pending != null && pending.nodeMap == map) {
            dx11mod$activeSoa = pending;
            dx11mod$pendingSoa = null;
            return pending;
        }
        return null;
    }

    @Unique
    private SoaSlot dx11mod$soaForStorage(SectionOcclusionGraph.GraphStorage storage) {
        SoaSlot active = dx11mod$activeSoa;
        if (active != null && active.storage == storage) return active;
        SoaSlot pending = dx11mod$pendingSoa;
        if (pending != null && pending.storage == storage) {
            dx11mod$activeSoa = pending;
            dx11mod$pendingSoa = null;
            return pending;
        }
        return null;
    }

    @Unique
    private SoaSlot dx11mod$acquireFullSoa(SectionOcclusionGraph.GraphStorage storage, int sectionCount) {
        SoaSlot active = dx11mod$activeSoa;
        SoaSlot pending = dx11mod$pendingSoa;
        SoaSlot slot;
        if (dx11mod$soa0 != active && dx11mod$soa0 != pending) {
            if (dx11mod$soa0 == null) dx11mod$soa0 = new SoaSlot();
            slot = dx11mod$soa0;
        } else if (dx11mod$soa1 != active && dx11mod$soa1 != pending) {
            if (dx11mod$soa1 == null) dx11mod$soa1 = new SoaSlot();
            slot = dx11mod$soa1;
        } else {
            if (dx11mod$soa2 == null) dx11mod$soa2 = new SoaSlot();
            slot = dx11mod$soa2;
        }
        slot.resetFor(storage, sectionCount);
        return slot;
    }

    @Inject(method = "runUpdates", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$runUpdates(SectionOcclusionGraph.GraphStorage storage, Vec3 camera, Queue<SectionOcclusionGraph.Node> queue,
                                    boolean smartCull, Consumer<SectionRenderDispatcher.RenderSection> consumer,
                                    LongOpenHashSet emptySections, CallbackInfo ci) {
        boolean stats = dev.dx11mod.FrameStats.isEnabled();
        long start = stats ? System.nanoTime() : 0L;
        if (!CullStats.FAST && emptySections != DX11MOD$EMPTY_SENTINEL) {
            dx11mod$started = start;
            return;
        }
        boolean partial = Boolean.TRUE.equals(DX11MOD$IN_PARTIAL.get());
        SoaSlot soa = partial ? dx11mod$soaForStorage(storage) : null;
        if (partial && soa == null) {
            dx11mod$started = start;
            return;
        }
        int nodes = dx11mod$fastRunUpdates(storage, soa, partial, camera, queue, smartCull, consumer, emptySections);
        if (stats) CullStats.record(nodes, System.nanoTime() - start);
        ci.cancel();
    }

    @Inject(method = "runUpdates", at = @At("RETURN"), require = 0)
    private void dx11mod$runUpdatesEnd(SectionOcclusionGraph.GraphStorage storage, Vec3 camera, Queue<SectionOcclusionGraph.Node> queue,
                                       boolean smartCull, Consumer<SectionRenderDispatcher.RenderSection> consumer,
                                       LongOpenHashSet emptySections, CallbackInfo ci) {
        long start = dx11mod$started;
        if (start != 0L) {
            dx11mod$started = 0L;
            if (dev.dx11mod.FrameStats.isEnabled()) {
                CullStats.end(System.nanoTime() - start);
            }
        }
    }

    private int dx11mod$fastRunUpdates(SectionOcclusionGraph.GraphStorage storage, SoaSlot soa, boolean partial,
                                       Vec3 camera, Queue<SectionOcclusionGraph.Node> queue,
                                       boolean smartCull, Consumer<SectionRenderDispatcher.RenderSection> consumer,
                                       LongOpenHashSet emptySections) {
        ViewArea area = viewArea;
        ViewAreaAccessor areaAcc = (ViewAreaAccessor) area;
        SectionRenderDispatcher.RenderSection[] sections = areaAcc.dx11mod$sections();
        int sectionCount = sections.length;
        if (sectionCount == 0) {
            dx11mod$partialSeedCount = 0;
            queue.clear();
            return 0;
        }

        if (!partial) {
            soa = dx11mod$acquireFullSoa(storage, sectionCount);
        } else if (soa.sectionCount != sectionCount) {
            dx11mod$partialSeedCount = 0;
            queue.clear();
            return 0;
        }

        long[] bits = soa.bits;
        byte[] dirs = soa.dirs;
        byte[] srcDirs = soa.srcDirs;
        short[] steps = soa.steps;
        long[] sectionNodes = soa.sectionNodes;

        int[] bfs = BFS_QUEUE.get();
        int head = 0, tail = 0;
        if (partial) {
            int seedCount = dx11mod$partialSeedCount;
            dx11mod$partialSeedCount = 0;
            if (seedCount > 0) {
                if (bfs.length < seedCount) {
                    bfs = new int[Math.max(seedCount, bfs.length * 2)];
                    BFS_QUEUE.set(bfs);
                }
                System.arraycopy(dx11mod$partialSeeds, 0, bfs, 0, seedCount);
                tail = seedCount;
            }
        }
        while (!queue.isEmpty()) {
            SectionOcclusionGraph.Node qn = queue.poll();
            int idx = qn.section.index;
            if (idx < 0 || idx >= sectionCount) continue;
            long mask = 1L << idx;
            if ((bits[idx >>> 6] & mask) == 0L) {
                bits[idx >>> 6] |= mask;
                dirs[idx] = qn.directions;
                srcDirs[idx] = ((SectionOcclusionNodeAccessor) (Object) qn).dx11mod$sourceDirections();
                steps[idx] = (short) qn.step;
                sectionNodes[idx] = qn.section.getSectionNode();
            }
            if (tail == bfs.length) {
                bfs = Arrays.copyOf(bfs, bfs.length * 2);
                BFS_QUEUE.set(bfs);
            }
            bfs[tail++] = idx;
        }
        if (tail == 0) {
            if (!partial) dx11mod$pendingSoa = soa;
            return 0;
        }

        double camX = camera.x, camY = camera.y, camZ = camera.z;
        SectionPos cameraSection = SectionPos.of(camera);
        int csx = cameraSection.x(), csy = cameraSection.y(), csz = cameraSection.z();
        int loX = csx, hiX = csx, loY = csy, hiY = csy, loZ = csz, hiZ = csz;
        if (!partial) {
            long seed = sectionNodes[bfs[0]];
            int seedX = SectionPos.x(seed), seedY = SectionPos.y(seed), seedZ = SectionPos.z(seed);
            loX = Math.min(csx, seedX); hiX = Math.max(csx, seedX);
            loY = Math.min(csy, seedY); hiY = Math.max(csy, seedY);
            loZ = Math.min(csz, seedZ); hiZ = Math.max(csz, seedZ);
        }
        int centerX = (csx << 4) + 8, centerY = (csy << 4) + 8, centerZ = (csz << 4) + 8;
        LevelHeightAccessor height = area.getLevelHeightAccessor();
        int vd = area.getViewDistance();
        int vdSq = vd * vd;
        int gx = areaAcc.dx11mod$gridX(), gy = areaAcc.dx11mod$gridY(), gz = areaAcc.dx11mod$gridZ();
        int gxM1 = gx - 1, gyM1 = gy - 1, gzM1 = gz - 1;
        int minSecY = height.getMinSectionY(), maxSecY = height.getMaxSectionY();
        SectionPos areaCam = area.getCameraSectionPos();
        int minAreaX = areaCam.x() - vd, maxAreaX = areaCam.x() + vd;
        int minAreaZ = areaCam.z() - vd, maxAreaZ = areaCam.z() + vd;
        double relCamX = camX - (minAreaX << 4);
        double relCamY = camY - (minSecY << 4);
        double relCamZ = camZ - (minAreaZ << 4);
        int maxRelFy = gy << 20;

        int zColBase = gx;
        int zStrideBase = gx + gz;
        int lutNeeded = zStrideBase + gz;
        int[] lut = LUT_SCRATCH.get();
        if (lut.length < lutNeeded) {
            lut = new int[lutNeeded];
            LUT_SCRATCH.set(lut);
        }
        for (int i = 0; i < gx; i++) {
            int nlx = (minAreaX + i) % gx;
            lut[i] = nlx < 0 ? nlx + gx : nlx;
        }
        int yxStride = gy * gx;
        for (int i = 0; i < gz; i++) {
            int nlz = (minAreaZ + i) % gz;
            if (nlz < 0) nlz += gz;
            lut[zColBase + i] = nlz * gx;
            lut[zStrideBase + i] = nlz * yxStride;
        }

        EmptyBitSnapshot emptySnap = (!partial && emptySections == DX11MOD$EMPTY_SENTINEL) ? dx11mod$fullEmptySnap : null;
        long[] esBits = emptySnap != null ? emptySnap.bits : null;
        int esMinX = emptySnap != null ? emptySnap.minX : 0;
        int esMinY = emptySnap != null ? emptySnap.minY : 0;
        int esMinZ = emptySnap != null ? emptySnap.minZ : 0;
        int esGx = emptySnap != null ? emptySnap.gx : 0;
        int esGy = emptySnap != null ? emptySnap.gy : 0;
        int esGxM1 = esGx - 1, esGyM1 = esGy - 1, esGzM1 = emptySnap != null ? emptySnap.gz - 1 : -1;
        boolean esHasOverflow = emptySnap != null && emptySnap.hasOverflow;

        int colCount = yxStride == 0 ? 0 : gx * gz;
        byte[] colKnown = NEIGHBORS_KNOWN.get();
        if (colKnown.length < colCount) {
            colKnown = new byte[colCount];
            NEIGHBORS_KNOWN.set(colKnown);
        } else {
            Arrays.fill(colKnown, 0, colCount, (byte) 0);
        }

        int processed = 0;
        while (head < tail) {
            int idx = bfs[head++];
            SectionRenderDispatcher.RenderSection section = sections[idx];
            processed++;
            long sectionNode = sectionNodes[idx];
            int sx = SectionPos.x(sectionNode), sy = SectionPos.y(sectionNode), sz = SectionPos.z(sectionNode);

            boolean isEmpty;
            if (esBits != null) {
                int ex = sx - esMinX, ey = sy - esMinY, ez = sz - esMinZ;
                if ((ex | (esGxM1 - ex) | ey | (esGyM1 - ey) | ez | (esGzM1 - ez)) >= 0) {
                    int eIdx = (ez * esGy + ey) * esGx + ex;
                    isEmpty = (esBits[eIdx >>> 6] & (1L << eIdx)) != 0L;
                } else {
                    isEmpty = esHasOverflow && emptySnap.overflow.contains(sectionNode);
                }
            } else {
                isEmpty = emptySections.contains(sectionNode);
            }
            if (!isEmpty) {
                if (storage.sectionTree.add(section)) consumer.accept(section);
            } else {
                section.sectionMesh.compareAndSet(CompiledSectionMesh.UNCOMPILED, CompiledSectionMesh.EMPTY);
            }

            int nodeDirs = dirs[idx] & 0x3F;
            int outwardMask = 0x3F;
            if (smartCull) {
                outwardMask = 0;
                if (sy <= hiY) outwardMask |= BIT_DOWN;
                if (sy >= loY) outwardMask |= BIT_UP;
                if (sz <= hiZ) outwardMask |= BIT_NORTH;
                if (sz >= loZ) outwardMask |= BIT_SOUTH;
                if (sx <= hiX) outwardMask |= BIT_WEST;
                if (sx >= loX) outwardMask |= BIT_EAST;
                outwardMask &= ~OPPOSITE_MASK_LUT[nodeDirs];
                if (outwardMask == 0) continue;

                int srcMask = srcDirs[idx] & 0x3F;
                if (srcMask != 0) {
                    SectionMesh mesh = section.getSectionMesh();
                    if (mesh == CompiledSectionMesh.UNCOMPILED) continue;
                    long visMask = (mesh instanceof FastVisibility.MeshVisibility mv)
                            ? mv.dx11mod$visibilityMask() : FastVisibility.ALL_BITS;
                    if (visMask == 0L) continue;
                    int blockedStraightMask = 0;
                    if (ANGLE_CULL) {
                        double adx = Math.abs(camX - ((sx << 4) + 8));
                        double ady = Math.abs(camY - ((sy << 4) + 8));
                        double adz = Math.abs(camZ - ((sz << 4) + 8));
                        if (adx > ady + ANGLE_SLACK || adz > ady + ANGLE_SLACK) blockedStraightMask |= BIT_DOWN | BIT_UP;
                        if (adx > adz + ANGLE_SLACK || ady > adz + ANGLE_SLACK) blockedStraightMask |= BIT_NORTH | BIT_SOUTH;
                        if (ady > adx + ANGLE_SLACK || adz > adx + ANGLE_SLACK) blockedStraightMask |= BIT_WEST | BIT_EAST;
                    }
                    if (visMask != FastVisibility.ALL_BITS) {
                        int allowed = 0;
                        int m = srcMask;
                        while (m != 0) {
                            int i = Integer.numberOfTrailingZeros(m);
                            m &= m - 1;
                            int outBits = (int) ((visMask >>> (OPPOSITE_ORD[i] * 6)) & 0x3FL);
                            if ((blockedStraightMask & (1 << i)) != 0) outBits &= ~(1 << i);
                            allowed |= outBits;
                        }
                        outwardMask &= allowed;
                        if (outwardMask == 0) continue;
                    } else if (blockedStraightMask != 0 && (srcMask & (srcMask - 1)) == 0 && (blockedStraightMask & srcMask) != 0) {
                        outwardMask &= ~srcMask;
                        if (outwardMask == 0) continue;
                    }
                }
            }

            boolean far = smartCull && (Math.abs(sx - csx) > ADVANCED_CULLING_SECTION_DISTANCE
                    || Math.abs(sy - csy) > ADVANCED_CULLING_SECTION_DISTANCE
                    || Math.abs(sz - csz) > ADVANCED_CULLING_SECTION_DISTANCE);
            int axisRayState = 0;
            int nextStep = (steps[idx] & 0xFFFF) + 1;

            while (outwardMask != 0) {
                int dirOrd = Integer.numberOfTrailingZeros(outwardMask);
                outwardMask &= outwardMask - 1;
                int nx = sx + DIR_STEP_X[dirOrd], ny = sy + DIR_STEP_Y[dirOrd], nz = sz + DIR_STEP_Z[dirOrd];
                if (Math.abs(csy - ny) > vd || ny < minSecY || ny > maxSecY
                        || nx < minAreaX || nx > maxAreaX || nz < minAreaZ || nz > maxAreaZ) {
                    continue;
                }
                int dxVd = Math.max(0, Math.abs(nx - csx) - 1);
                int dzVd = Math.max(0, Math.abs(nz - csz) - 1);
                if (dxVd * dxVd + dzVd * dzVd >= vdSq) continue;

                int xOff = nx - minAreaX;
                int zOff = nz - minAreaZ;
                int nlx = lut[xOff];
                int nIdx = lut[zStrideBase + zOff] + (ny - minSecY) * gx + nlx;
                SectionRenderDispatcher.RenderSection neighbor = sections[nIdx];
                long expectedNode = SectionPos.asLong(nx, ny, nz);
                if (neighbor == null || neighbor.getSectionNode() != expectedNode) continue;

                int dirBit = 1 << dirOrd;
                long nMask = 1L << nIdx;
                boolean visited = (bits[nIdx >>> 6] & nMask) != 0L;
                if (visited && (srcDirs[nIdx] & dirBit) != 0) {
                    continue;
                }

                if (far) {
                    int axis = AXIS_BY_DIR[dirOrd];
                    int shift = axis << 1;
                    int rayCached = (axisRayState >>> shift) & 3;
                    if (rayCached == 1) continue;
                    if (rayCached == 0) {
                        int bx = sx << 4, by = sy << 4, bz = sz << 4;
                        int px = (axis == 0 ? centerX > bx : centerX < bx) ? 16 : 0;
                        int py = (axis == 1 ? centerY > by : centerY < by) ? 16 : 0;
                        int pz = (axis == 2 ? centerZ > bz : centerZ < bz) ? 16 : 0;
                        int startX = ((sx - minAreaX) << 4) + px;
                        int startY = ((sy - minSecY) << 4) + py;
                        int startZ = ((sz - minAreaZ) << 4) + pz;
                        double dx = relCamX - startX, dy = relCamY - startY, dz = relCamZ - startZ;
                        double distSq = dx * dx + dy * dy + dz * dz;
                        boolean clear = true;
                        if (distSq > 3600.0) {
                            double dist = Math.sqrt(distSq);
                            double scaleFp = (SECTION_DIAGONAL / dist) * 65536.0;
                            int stepFx = (int) Math.round(dx * scaleFp);
                            int stepFy = (int) Math.round(dy * scaleFp);
                            int stepFz = (int) Math.round(dz * scaleFp);
                            int fx = startX << 16;
                            int fy = startY << 16;
                            int fz = startZ << 16;
                            int raySteps = (int) Math.ceil((dist - 60.0) * INV_SECTION_DIAGONAL);
                            for (int s = 0; s < raySteps; s++) {
                                fx += stepFx;
                                fy += stepFy;
                                fz += stepFz;
                                if (fy < 0 || fy >= maxRelFy) break;
                                int xSec = fx >> 20;
                                int ySec = fy >> 20;
                                int zSec = fz >> 20;
                                if ((xSec | (gxM1 - xSec) | ySec | (gyM1 - ySec) | zSec | (gzM1 - zSec)) < 0) {
                                    clear = false;
                                    break;
                                }
                                int rIdx = lut[zStrideBase + zSec] + ySec * gx + lut[xSec];
                                if ((bits[rIdx >>> 6] & (1L << rIdx)) == 0L) {
                                    clear = false;
                                    break;
                                }
                            }
                        }
                        if (!clear) {
                            axisRayState |= 1 << shift;
                            continue;
                        }
                        axisRayState |= 2 << shift;
                    }
                }

                if (visited) {
                    if (partial) dx11mod$grewPartially = true;
                    srcDirs[nIdx] = (byte) (srcDirs[nIdx] | dirBit);
                    continue;
                }

                int colIdx = lut[zColBase + zOff] + nlx;
                byte known = colKnown[colIdx];
                if (known == 0) {
                    known = neighbor.hasAllNeighbors() ? (byte) 1 : (byte) 2;
                    colKnown[colIdx] = known;
                }
                bits[nIdx >>> 6] |= nMask;
                if (partial) dx11mod$grewPartially = true;
                dirs[nIdx] = (byte) (nodeDirs | dirBit);
                srcDirs[nIdx] = (byte) dirBit;
                steps[nIdx] = (short) nextStep;
                sectionNodes[nIdx] = expectedNode;
                if (known == 1) {
                    if (tail == bfs.length) {
                        bfs = Arrays.copyOf(bfs, bfs.length * 2);
                        BFS_QUEUE.set(bfs);
                    }
                    bfs[tail++] = nIdx;
                } else {
                    long column = SectionPos.sectionToChunk(expectedNode);
                    List<SectionRenderDispatcher.RenderSection> waiting = storage.chunksWaitingForNeighbors.computeIfAbsent(column, c -> new ArrayList<>());
                    waiting.add(neighbor);
                }
            }
        }
        if (!partial) {
            dx11mod$pendingSoa = soa;
        }
        return processed;
    }
}
