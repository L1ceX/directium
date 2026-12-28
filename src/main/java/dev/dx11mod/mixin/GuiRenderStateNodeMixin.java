package dev.dx11mod.mixin;

import dev.dx11mod.GuiNodeBounds;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import net.minecraft.client.gui.render.state.GuiItemRenderState;
import net.minecraft.client.gui.render.state.GuiRenderState;
import net.minecraft.client.gui.render.state.GuiTextRenderState;
import net.minecraft.client.gui.render.state.pip.PictureInPictureRenderState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;
import java.util.List;

@Mixin(GuiRenderState.Node.class)
public abstract class GuiRenderStateNodeMixin implements GuiNodeBounds {
    @Shadow @Nullable public List<GuiElementRenderState> elementStates;
    @Shadow @Nullable public List<GuiItemRenderState> itemStates;
    @Shadow @Nullable public List<GuiTextRenderState> textStates;
    @Shadow @Nullable public List<PictureInPictureRenderState> picturesInPictureStates;

    @Unique private int dx11mod$minL = Integer.MAX_VALUE;
    @Unique private int dx11mod$maxR = Integer.MIN_VALUE;
    @Unique private int dx11mod$minT = Integer.MAX_VALUE;
    @Unique private int dx11mod$maxB = Integer.MIN_VALUE;
    @Unique private int @Nullable [] dx11mod$rects;
    @Unique private int dx11mod$rectInts;
    @Unique private int dx11mod$submitted;

    @Unique
    private void dx11mod$record(@Nullable ScreenRectangle b) {
        dx11mod$submitted++;
        if (b == null) return;
        int l = b.left();
        int r = b.right();
        int t = b.top();
        int bot = b.bottom();
        if (l < dx11mod$minL) dx11mod$minL = l;
        if (r > dx11mod$maxR) dx11mod$maxR = r;
        if (t < dx11mod$minT) dx11mod$minT = t;
        if (bot > dx11mod$maxB) dx11mod$maxB = bot;
        int n = dx11mod$rectInts;
        int[] arr = dx11mod$rects;
        if (arr == null) {
            arr = new int[32];
            dx11mod$rects = arr;
        } else if (n + 4 > arr.length) {
            arr = Arrays.copyOf(arr, arr.length << 1);
            dx11mod$rects = arr;
        }
        arr[n] = l;
        arr[n + 1] = r;
        arr[n + 2] = t;
        arr[n + 3] = bot;
        dx11mod$rectInts = n + 4;
    }

    @Inject(method = "submitGuiElement", at = @At("RETURN"))
    private void dx11mod$onSubmitElement(GuiElementRenderState state, CallbackInfo ci) {
        dx11mod$record(state.bounds());
    }

    @Inject(method = "submitItem", at = @At("RETURN"))
    private void dx11mod$onSubmitItem(GuiItemRenderState state, CallbackInfo ci) {
        dx11mod$record(state.bounds());
    }

    @Inject(method = "submitText", at = @At("RETURN"))
    private void dx11mod$onSubmitText(GuiTextRenderState state, CallbackInfo ci) {
        dx11mod$record(state.bounds());
    }

    @Inject(method = "submitPicturesInPictureState", at = @At("RETURN"))
    private void dx11mod$onSubmitPip(PictureInPictureRenderState state, CallbackInfo ci) {
        dx11mod$record(state.bounds());
    }

    @Override
    public int dx11mod$checkIntersect(int left, int right, int top, int bottom) {
        int listTotal = (elementStates != null ? elementStates.size() : 0)
                + (itemStates != null ? itemStates.size() : 0)
                + (textStates != null ? textStates.size() : 0)
                + (picturesInPictureStates != null ? picturesInPictureStates.size() : 0);
        if (listTotal != dx11mod$submitted) return -1;
        int n = dx11mod$rectInts;
        if (n == 0) return 0;
        if (dx11mod$maxR <= left || dx11mod$minL >= right || dx11mod$maxB <= top || dx11mod$minT >= bottom) {
            return 0;
        }
        int[] arr = dx11mod$rects;
        if (arr == null) return 0;
        for (int i = 0; i < n; i += 4) {
            if (arr[i] < right && arr[i + 1] > left && arr[i + 2] < bottom && arr[i + 3] > top) {
                return 1;
            }
        }
        return 0;
    }
}
