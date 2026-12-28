package dev.dx11mod;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

public final class DX11MixinPlugin implements IMixinConfigPlugin {
    private static final List<String> RENDERER_MODS = List.of(
            "sodium", "embeddium", "iris", "oculus", "vulkanmod", "voxy", "nvidium",
            "optifabric", "canvas", "immersive_portals");
    private boolean disabled;
    private boolean hasIndigo;
    private boolean hasVulkanMod;
    private boolean hasC2me;
    private boolean hasNoisium;
    private boolean hasXaeroMinimap;
    private boolean hasXaeroWorldMap;
    private boolean hasDistantHorizons;

    @Override
    public void onLoad(String mixinPackage) {
        hasIndigo = FabricLoader.getInstance().isModLoaded("fabric-renderer-indigo");
        hasVulkanMod = FabricLoader.getInstance().isModLoaded("vulkanmod");
        hasC2me = FabricLoader.getInstance().isModLoaded("c2me");
        hasNoisium = FabricLoader.getInstance().isModLoaded("noisium");
        hasXaeroMinimap = FabricLoader.getInstance().isModLoaded("xaerominimap");
        hasXaeroWorldMap = FabricLoader.getInstance().isModLoaded("xaeroworldmap");
        hasDistantHorizons = FabricLoader.getInstance().isModLoaded("distanthorizons");
        for (String mod : RENDERER_MODS) {
            if (FabricLoader.getInstance().isModLoaded(mod)) {
                disabled = true;
                System.out.println("[Directium] " + mod + " is installed: Directium's renderer mixins are not applied");
                break;
            }
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    private static final List<String> ALWAYS = List.of("dev.dx11mod.mixin.RenderSystemMixin", "dev.dx11mod.mixin.WindowMixin");

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName.equals("dev.dx11mod.mixin.VulkanBenchMixin")) {
            return hasVulkanMod;
        }
        if (hasVulkanMod) {
            return false;
        }
        if (mixinClassName.equals("dev.dx11mod.mixin.ImprovedNoiseMixin")) {
            return !disabled && !hasC2me && !hasNoisium;
        }
        if (mixinClassName.equals("dev.dx11mod.mixin.XaeroOpenGlHelperMixin")
                || mixinClassName.equals("dev.dx11mod.mixin.XaeroMinimapMultiTexMixin")) {
            return !disabled && hasXaeroMinimap;
        }
        if (mixinClassName.equals("dev.dx11mod.mixin.XaeroMapOpenGlHelperMixin")
                || mixinClassName.equals("dev.dx11mod.mixin.XaeroWorldMapMultiTexMixin")) {
            return !disabled && hasXaeroWorldMap;
        }
        if (mixinClassName.equals("dev.dx11mod.mixin.DhVersionConstantsMixin")
                || mixinClassName.equals("dev.dx11mod.mixin.DhDependencySetupMixin")
                || mixinClassName.equals("dev.dx11mod.mixin.DhMinecraftRenderWrapperMixin")
                || mixinClassName.equals("dev.dx11mod.mixin.DhBlazeRenderApiDefMixin")
                || mixinClassName.equals("dev.dx11mod.mixin.DhBlazeVertexBufferMixin")
                || mixinClassName.equals("dev.dx11mod.mixin.DhVanillaFadeMixin")
                || mixinClassName.equals("dev.dx11mod.mixin.DhFarFadeMixin")
                || mixinClassName.equals("dev.dx11mod.mixin.DhBlazeSsaoRendererMixin")) {
            return !disabled && hasDistantHorizons;
        }
        if (mixinClassName.startsWith("dev.dx11mod.mixin.Indigo")) {
            return !disabled && hasIndigo;
        }
        return !disabled || ALWAYS.contains(mixinClassName);
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (mixinClassName.equals("dev.dx11mod.mixin.LwjglGlNativesMixin")) guardNatives(targetClass);
    }

    private static void guardNatives(ClassNode owner) {
        for (MethodNode method : owner.methods) {
            if ((method.access & Opcodes.ACC_NATIVE) == 0) continue;
            Type[] args = Type.getArgumentTypes(method.desc);
            Type result = Type.getReturnType(method.desc);
            StringBuilder call = new StringBuilder("call");
            boolean known = true;
            for (Type arg : args) {
                switch (arg.getSort()) {
                    case Type.LONG -> call.append('P');
                    case Type.SHORT, Type.BYTE -> known = false;
                    default -> { }
                }
            }
            switch (result.getSort()) {
                case Type.VOID -> call.append('V');
                case Type.INT -> call.append('I');
                case Type.BOOLEAN -> call.append('Z');
                case Type.LONG -> call.append('P');
                default -> known = false;
            }
            if (!known) continue;

            method.access &= ~Opcodes.ACC_NATIVE;
            InsnList code = method.instructions;
            LabelNode openGl = new LabelNode();
            code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "dev/dx11mod/DX11Renderer", "isActive", "()Z", false));
            code.add(new JumpInsnNode(Opcodes.IFEQ, openGl));
            if (result.getSort() == Type.LONG) code.add(new InsnNode(Opcodes.LCONST_0));
            else if (result.getSort() != Type.VOID) code.add(new InsnNode(Opcodes.ICONST_0));
            code.add(new InsnNode(result.getOpcode(Opcodes.IRETURN)));
            code.add(openGl);
            code.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
            int local = 0;
            StringBuilder desc = new StringBuilder("(");
            for (Type arg : args) {
                code.add(new VarInsnNode(arg.getOpcode(Opcodes.ILOAD), local));
                local += arg.getSize();
                desc.append(arg.getDescriptor());
            }
            String function = method.name.startsWith("ngl") ? method.name.substring(1) : method.name;
            code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "org/lwjgl/opengl/GL", "getCapabilities", "()Lorg/lwjgl/opengl/GLCapabilities;", false));
            code.add(new FieldInsnNode(Opcodes.GETFIELD, "org/lwjgl/opengl/GLCapabilities", function, "J"));
            code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "org/lwjgl/system/JNI", call.toString(), desc + "J)" + result.getDescriptor(), false));
            code.add(new InsnNode(result.getOpcode(Opcodes.IRETURN)));
            method.maxLocals = local;
            method.maxStack = local + 2;
        }
    }
}
