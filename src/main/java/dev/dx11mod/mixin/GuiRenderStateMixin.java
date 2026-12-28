package dev.dx11mod.mixin;

import dev.dx11mod.GuiNodeBounds;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.state.GuiRenderState;
import net.minecraft.client.gui.render.state.ScreenArea;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(GuiRenderState.class)
public abstract class GuiRenderStateMixin {
    @Shadow @Final private List<GuiRenderState.Node> strata;
    @Shadow private GuiRenderState.Node current;

    @Shadow public abstract void up();

    @Inject(method = "navigateToAboveHighestElementWithIntersectingBounds", at = @At("HEAD"), cancellable = true)
    private void dx11mod$fastNavigate(ScreenRectangle bounds, CallbackInfo ci) {
        GuiRenderState.Node node = strata.getLast();
        while (node.up != null) {
            node = node.up;
        }
        int left = bounds.left();
        int right = bounds.right();
        int top = bounds.top();
        int bottom = bounds.bottom();
        boolean found = false;
        while (!found) {
            int fast = ((GuiNodeBounds) (Object) node).dx11mod$checkIntersect(left, right, top, bottom);
            if (fast >= 0) {
                found = fast != 0;
            } else {
                found = dx11mod$listIntersects(left, right, top, bottom, node.elementStates)
                        || dx11mod$listIntersects(left, right, top, bottom, node.itemStates)
                        || dx11mod$listIntersects(left, right, top, bottom, node.textStates)
                        || dx11mod$listIntersects(left, right, top, bottom, node.picturesInPictureStates);
            }
            if (node.parent == null) {
                break;
            }
            if (!found) {
                node = node.parent;
            }
        }
        this.current = node;
        if (found) {
            this.up();
        }
        ci.cancel();
    }

    @Unique
    private static boolean dx11mod$listIntersects(int left, int right, int top, int bottom,
                                                  @Nullable List<? extends ScreenArea> list) {
        if (list == null) return false;
        for (int i = 0, n = list.size(); i < n; i++) {
            ScreenRectangle b = list.get(i).bounds();
            if (b != null && b.left() < right && b.right() > left && b.top() < bottom && b.bottom() > top) {
                return true;
            }
        }
        return false;
    }
}
