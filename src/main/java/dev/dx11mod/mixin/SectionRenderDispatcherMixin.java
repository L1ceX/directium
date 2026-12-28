package dev.dx11mod.mixin;

import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Queue;

@Mixin(SectionRenderDispatcher.class)
public abstract class SectionRenderDispatcherMixin {
    @Shadow @Final private Queue<Runnable> toUpload;
    @Shadow @Final Queue<SectionMesh> toClose;
    @Shadow private volatile boolean closed;

    @Inject(method = "uploadAllPendingUploads", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$budgetedUploads(CallbackInfo ci) {
        long budget = dev.dx11mod.MeshRateControl.uploadBudgetNs();
        if (budget <= 0L || closed) return;

        Runnable task = toUpload.poll();
        if (task != null) {
            task.run();
            Runnable next = toUpload.poll();
            if (next != null) {
                long deadline = System.nanoTime() + budget;
                next.run();
                while (System.nanoTime() < deadline) {
                    next = toUpload.poll();
                    if (next == null) break;
                    next.run();
                }
            }
        }
        SectionMesh mesh;
        while ((mesh = toClose.poll()) != null) {
            mesh.close();
        }
        ci.cancel();
    }
}
