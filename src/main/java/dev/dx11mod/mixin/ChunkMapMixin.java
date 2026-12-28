package dev.dx11mod.mixin;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntityAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.WeakHashMap;

@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {
    @Unique
    private static final boolean DX11MOD$LOOKAHEAD = !"false".equals(System.getProperty("dx11mod.chunkLookahead"));
    @Unique
    private static final double DX11MOD$MIN_SPEED = 1.05;
    @Unique
    private static final double DX11MOD$MAX_STEP = 10.0;

    @Shadow @Final ServerLevel level;
    @Shadow abstract int getPlayerViewDistance(ServerPlayer player);
    @Shadow public abstract void move(ServerPlayer player);

    @Unique
    private final WeakHashMap<ServerPlayer, LookaheadState> dx11mod$lookahead = new WeakHashMap<>();

    @Unique
    private static final class LookaheadState {
        double lastX, lastZ;
        double vx, vz;
        int lastTick;
        int leadX, leadZ;
        boolean initialized;
    }

    @Unique
    private void dx11mod$updateLead(ServerPlayer player, boolean decayOnly) {
        if (!DX11MOD$LOOKAHEAD || level == null || level.getServer() == null || !level.getServer().isSingleplayer()) {
            return;
        }
        LookaheadState st = dx11mod$lookahead.computeIfAbsent(player, p -> new LookaheadState());
        int tick = player.tickCount;
        double px = player.getX();
        double pz = player.getZ();
        if (!st.initialized) {
            st.initialized = true;
            st.lastX = px;
            st.lastZ = pz;
            st.lastTick = tick;
            st.vx = st.vz = 0.0;
            st.leadX = st.leadZ = 0;
            return;
        }
        int dt = tick - st.lastTick;
        if (dt <= 0) {
            return;
        }
        if (decayOnly) {
            double decay = Math.pow(0.65, Math.min(dt, 10));
            st.vx *= decay;
            st.vz *= decay;
        } else {
            double dx = px - st.lastX;
            double dz = pz - st.lastZ;
            double stepX = dx / dt;
            double stepZ = dz / dt;
            double stepSq = stepX * stepX + stepZ * stepZ;
            if (stepSq > DX11MOD$MAX_STEP * DX11MOD$MAX_STEP) {
                st.vx = 0.0;
                st.vz = 0.0;
            } else {
                double alpha = dt >= 4 ? 0.65 : 0.35;
                st.vx = st.vx * (1.0 - alpha) + stepX * alpha;
                st.vz = st.vz * (1.0 - alpha) + stepZ * alpha;
            }
        }
        st.lastX = px;
        st.lastZ = pz;
        st.lastTick = tick;

        double speed = Math.hypot(st.vx, st.vz);
        int targetX = 0, targetZ = 0;
        if (speed > DX11MOD$MIN_SPEED) {
            int vd = Math.max(2, getPlayerViewDistance(player));
            int maxLead = Math.min(3, Math.max(2, vd / 4));
            double lead = Math.min(maxLead, (speed - DX11MOD$MIN_SPEED) * 5.0);
            targetX = (int) Math.round((st.vx / speed) * lead);
            targetZ = (int) Math.round((st.vz / speed) * lead);
        }
        if (st.leadX < targetX) st.leadX++;
        else if (st.leadX > targetX) st.leadX--;
        if (st.leadZ < targetZ) st.leadZ++;
        else if (st.leadZ > targetZ) st.leadZ--;
    }

    @Unique
    private SectionPos dx11mod$shiftedSection(EntityAccess entity) {
        SectionPos base = SectionPos.of(entity);
        if (!DX11MOD$LOOKAHEAD || !(entity instanceof ServerPlayer player)) return base;
        LookaheadState st = dx11mod$lookahead.get(player);
        if (st == null || (st.leadX == 0 && st.leadZ == 0)) return base;
        return SectionPos.of(base.x() + st.leadX, base.y(), base.z() + st.leadZ);
    }

    @Inject(method = "move", at = @At("HEAD"), require = 0)
    private void dx11mod$onMoveHead(ServerPlayer player, CallbackInfo ci) {
        dx11mod$updateLead(player, false);
    }

    @Redirect(method = "move", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/SectionPos;of(Lnet/minecraft/world/level/entity/EntityAccess;)Lnet/minecraft/core/SectionPos;"),
            require = 0)
    private SectionPos dx11mod$shiftMoveSection(EntityAccess entity) {
        return dx11mod$shiftedSection(entity);
    }

    @Redirect(method = "updatePlayerPos", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/SectionPos;of(Lnet/minecraft/world/level/entity/EntityAccess;)Lnet/minecraft/core/SectionPos;"),
            require = 0)
    private SectionPos dx11mod$shiftUpdatePosSection(EntityAccess entity) {
        return dx11mod$shiftedSection(entity);
    }

    @Redirect(method = "updateChunkTracking", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayer;chunkPosition()Lnet/minecraft/world/level/ChunkPos;"),
            require = 0)
    private ChunkPos dx11mod$shiftTrackingChunk(ServerPlayer player) {
        ChunkPos base = player.chunkPosition();
        if (!DX11MOD$LOOKAHEAD) return base;
        LookaheadState st = dx11mod$lookahead.get(player);
        if (st == null || (st.leadX == 0 && st.leadZ == 0)) return base;
        return new ChunkPos(base.x + st.leadX, base.z + st.leadZ);
    }

    @Inject(method = "tick()V", at = @At("TAIL"), require = 0)
    private void dx11mod$decayStoppedPlayers(CallbackInfo ci) {
        if (!DX11MOD$LOOKAHEAD || dx11mod$lookahead.isEmpty() || level == null) return;
        for (ServerPlayer player : level.players()) {
            LookaheadState st = dx11mod$lookahead.get(player);
            if (st != null && (st.leadX != 0 || st.leadZ != 0) && (player.tickCount - st.lastTick) >= 4) {
                int prevLx = st.leadX, prevLz = st.leadZ;
                dx11mod$updateLead(player, true);
                if (st.leadX != prevLx || st.leadZ != prevLz) {
                    move(player);
                }
            }
        }
    }

    @Inject(method = "updatePlayerStatus", at = @At("RETURN"), require = 0)
    private void dx11mod$clearOnUntrack(ServerPlayer player, boolean track, CallbackInfo ci) {
        if (!track) {
            dx11mod$lookahead.remove(player);
        }
    }
}
