package dev.dx11mod.mixin;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.opengl.GL46C;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = {
        GL11C.class, GL12C.class, GL13C.class, GL14C.class, GL15C.class, GL20C.class, GL21C.class, GL30C.class, GL31C.class,
        GL32C.class, GL33C.class, GL40C.class, GL41C.class, GL42C.class, GL43C.class, GL44C.class, GL45C.class, GL46C.class}, remap = false, priority = 2000)
public abstract class LwjglGlNativesMixin {
}
