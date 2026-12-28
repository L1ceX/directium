package dev.dx11mod;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.core.BlockPos;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

public final class StaticModels {
    private static final MethodHandle FWA = find();
    public static final boolean ACTIVE = FWA != null;

    private StaticModels() {}

    private static MethodHandle find() {
        if (!FabricLoader.getInstance().isModLoaded("fwa")) return null;
        try {
            MethodHandle handle = MethodHandles.publicLookup().findStatic(
                    Class.forName("fr.madu59.fwa.FancyWorldAnimationsClient"), "getStaticModel",
                    MethodType.methodType(BlockStateModel.class, BlockStateModel.class, BlockPos.class));
            DX11Mod.detail("Fancy World Animations: block models are taken from the mod while chunks are built");
            return handle;
        } catch (ReflectiveOperationException | LinkageError e) {
            DX11Mod.LOGGER.debug("Fancy World Animations has no getStaticModel", e);
            return null;
        }
    }

    public static BlockStateModel at(BlockStateModel model, BlockPos pos) {
        try {
            return (BlockStateModel) FWA.invokeExact(model, pos);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }
}
