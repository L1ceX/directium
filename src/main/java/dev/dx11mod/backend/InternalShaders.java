package dev.dx11mod.backend;

import dev.dx11mod.d3d.FFI;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

final class InternalShaders {
    private static final String SOURCE = """
            cbuffer ClearValues : register(b0) { float4 clearColor; float clearDepth; };
            Texture2D source : register(t0);
            SamplerState pointClamp : register(s0);

            void vs_fullscreen(uint id : SV_VertexID, out float4 pos : SV_Position, out float2 uv : TEXCOORD0) {
                float2 p = float2((id << 1) & 2, id & 2);
                uv = p;
                pos = float4(p * 2.0 - 1.0, 0.0, 1.0);
            }

            void vs_fullscreen_far(uint id : SV_VertexID, out float4 pos : SV_Position, out float2 uv : TEXCOORD0) {
                float2 p = float2((id << 1) & 2, id & 2);
                uv = p;
                pos = float4(p * 2.0 - 1.0, 1.0, 1.0);
            }

            float4 ps_blit(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
                return float4(source.Sample(pointClamp, uv).rgb, 1.0);
            }

            float4 ps_blit_1to1(float4 pos : SV_Position) : SV_Target {
                uint w, h;
                source.GetDimensions(w, h);
                return float4(source.Load(int3(int(pos.x), int(h) - 1 - int(pos.y), 0)).rgb, 1.0);
            }

            float4 ps_copy(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
                return float4(source.Load(int3(pos.xy, 0)).rgb, 1.0);
            }

            Texture2D handDepth : register(t1);
            float ps_hand_depth(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
                float hand = handDepth.Load(int3(pos.xy, 0)).r;
                return hand < 1.0 ? 0.5 + (hand - 0.5) * 0.125 : source.Load(int3(pos.xy, 0)).r;
            }

            float4 ps_clear(float4 pos : SV_Position, float2 uv : TEXCOORD0, out float depth : SV_Depth) : SV_Target {
                depth = clearDepth;
                return clearColor;
            }

            float4 ps_clear_color(float4 pos : SV_Position) : SV_Target {
                return clearColor;
            }
            """;

    private static final String VIGNETTE_SOURCE = """
            cbuffer VignetteParams : register(b0) {
                float4 vigParams;
                float4 vigRect;
            };
            Texture2D source : register(t0);
            Texture2D vignetteTex : register(t1);
            SamplerState linearClamp : register(s0);

            float4 ps_present_vignette(float4 pos : SV_Position) : SV_Target {
                float3 c = source.Load(int3(int2(pos.xy), 0)).rgb;
                if (pos.x >= vigRect.x && pos.x < vigRect.z && pos.y >= vigRect.y && pos.y < vigRect.w) {
                    return float4(c, 1.0);
                }
                float2 uv = pos.xy * vigParams.yz;
                float3 v = vignetteTex.SampleLevel(linearClamp, uv, 0.0).rgb * vigParams.x;
                return float4(c * saturate(1.0 - v), 1.0);
            }

            float4 ps_blit_1to1_vignette(float4 pos : SV_Position) : SV_Target {
                uint w, h;
                source.GetDimensions(w, h);
                int sy = int(h) - 1 - int(pos.y);
                float3 c = source.Load(int3(int(pos.x), sy, 0)).rgb;
                float py = float(sy) + 0.5;
                if (pos.x >= vigRect.x && pos.x < vigRect.z && py >= vigRect.y && py < vigRect.w) {
                    return float4(c, 1.0);
                }
                float2 uv = float2(pos.x, py) * vigParams.yz;
                float3 v = vignetteTex.SampleLevel(linearClamp, uv, 0.0).rgb * vigParams.x;
                return float4(c * saturate(1.0 - v), 1.0);
            }
            """;

    final long vertexShader, vertexShaderFar, blitPixelShader, blit1to1PixelShader, presentVignettePixelShader, blit1to1VignettePixelShader, copyPixelShader, handDepthPixelShader, clearPixelShader, clearColorPixelShader;
    final long pointSampler, linearClampSampler, opaqueBlend, noDepth, writeDepthAlways, readDepthEqual, noCullScissor;
    final long clearConstants, vignetteConstants;
    private final D3D11Device device;

    InternalShaders(D3D11Device device) {
        this.device = device;
        long dev = device.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer vs = ShaderCompiler.compileHlsl("dx11mod_internal.hlsl", SOURCE, "vs_fullscreen", "vs_5_0");
            ByteBuffer vsFar = ShaderCompiler.compileHlsl("dx11mod_internal.hlsl", SOURCE, "vs_fullscreen_far", "vs_5_0");
            ByteBuffer blit = ShaderCompiler.compileHlsl("dx11mod_internal.hlsl", SOURCE, "ps_blit", "ps_5_0");
            ByteBuffer blit1to1 = ShaderCompiler.compileHlsl("dx11mod_internal.hlsl", SOURCE, "ps_blit_1to1", "ps_5_0");
            ByteBuffer presVig = ShaderCompiler.compileHlsl("dx11mod_vignette.hlsl", VIGNETTE_SOURCE, "ps_present_vignette", "ps_5_0");
            ByteBuffer blitVig = ShaderCompiler.compileHlsl("dx11mod_vignette.hlsl", VIGNETTE_SOURCE, "ps_blit_1to1_vignette", "ps_5_0");
            ByteBuffer clear = ShaderCompiler.compileHlsl("dx11mod_internal.hlsl", SOURCE, "ps_clear", "ps_5_0");
            ByteBuffer clearColor = ShaderCompiler.compileHlsl("dx11mod_internal.hlsl", SOURCE, "ps_clear_color", "ps_5_0");
            ByteBuffer copy = ShaderCompiler.compileHlsl("dx11mod_internal.hlsl", SOURCE, "ps_copy", "ps_5_0");
            ByteBuffer handDepth = ShaderCompiler.compileHlsl("dx11mod_internal.hlsl", SOURCE, "ps_hand_depth", "ps_5_0");
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vs), vs.remaining(), NULL, memAddress(p)), "CreateVertexShader(internal)");
            vertexShader = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsFar), vsFar.remaining(), NULL, memAddress(p)), "CreateVertexShader(internal far)");
            vertexShaderFar = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(blit), blit.remaining(), NULL, memAddress(p)), "CreatePixelShader(blit)");
            blitPixelShader = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(blit1to1), blit1to1.remaining(), NULL, memAddress(p)), "CreatePixelShader(blit 1to1)");
            blit1to1PixelShader = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(presVig), presVig.remaining(), NULL, memAddress(p)), "CreatePixelShader(present vignette)");
            presentVignettePixelShader = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(blitVig), blitVig.remaining(), NULL, memAddress(p)), "CreatePixelShader(blit 1to1 vignette)");
            blit1to1VignettePixelShader = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(copy), copy.remaining(), NULL, memAddress(p)), "CreatePixelShader(copy)");
            copyPixelShader = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(handDepth), handDepth.remaining(), NULL, memAddress(p)), "CreatePixelShader(hand depth)");
            handDepthPixelShader = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(clear), clear.remaining(), NULL, memAddress(p)), "CreatePixelShader(clear)");
            clearPixelShader = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(clearColor), clearColor.remaining(), NULL, memAddress(p)), "CreatePixelShader(clear color)");
            clearColorPixelShader = p.get(0);

            ByteBuffer sampler = stack.calloc(4, 52);
            sampler.putInt(0, 0).putInt(4, D3D11_TEXTURE_ADDRESS_CLAMP).putInt(8, D3D11_TEXTURE_ADDRESS_CLAMP).putInt(12, D3D11_TEXTURE_ADDRESS_CLAMP)
                   .putInt(20, 1).putInt(24, 1).putFloat(48, Float.MAX_VALUE);
            check(FFI.com(dev, ID3D11Device_CreateSamplerState, "ippp", memAddress(sampler), memAddress(p)), "CreateSamplerState(internal)");
            pointSampler = p.get(0);

            sampler.putInt(0, D3D11_FILTER_MIN_MAG_MIP_LINEAR);
            check(FFI.com(dev, ID3D11Device_CreateSamplerState, "ippp", memAddress(sampler), memAddress(p)), "CreateSamplerState(internal linear)");
            linearClampSampler = p.get(0);

            ByteBuffer blend = stack.calloc(4, 264);
            blend.putInt(12, D3D11_BLEND_ONE).putInt(16, D3D11_BLEND_ZERO).putInt(20, D3D11_BLEND_OP_ADD)
                 .putInt(24, D3D11_BLEND_ONE).putInt(28, D3D11_BLEND_ZERO).putInt(32, D3D11_BLEND_OP_ADD).put(36, (byte) 0xF);
            check(FFI.com(dev, ID3D11Device_CreateBlendState, "ippp", memAddress(blend), memAddress(p)), "CreateBlendState(internal)");
            opaqueBlend = p.get(0);

            noDepth = depthState(dev, stack, false, false, D3D11_COMPARISON_ALWAYS);
            writeDepthAlways = depthState(dev, stack, true, true, D3D11_COMPARISON_ALWAYS);
            readDepthEqual = depthState(dev, stack, true, false, D3D11_COMPARISON_EQUAL);

            ByteBuffer raster = stack.calloc(4, 40);
            raster.putInt(0, D3D11_FILL_SOLID).putInt(4, D3D11_CULL_NONE).putInt(24, 1).putInt(28, 1);
            check(FFI.com(dev, ID3D11Device_CreateRasterizerState, "ippp", memAddress(raster), memAddress(p)), "CreateRasterizerState(internal)");
            noCullScissor = p.get(0);

            ByteBuffer cb = stack.calloc(4, 24);
            cb.putInt(0, 32).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_CONSTANT_BUFFER).putInt(12, D3D11_CPU_ACCESS_WRITE);
            check(FFI.com(dev, ID3D11Device_CreateBuffer, "ipppp", memAddress(cb), NULL, memAddress(p)), "CreateBuffer(clear constants)");
            clearConstants = p.get(0);
            cb.putInt(0, 32);
            check(FFI.com(dev, ID3D11Device_CreateBuffer, "ipppp", memAddress(cb), NULL, memAddress(p)), "CreateBuffer(vignette constants)");
            vignetteConstants = p.get(0);
        } catch (ShaderCompiler.CompileException e) {
            throw new IllegalStateException("Failed to compile internal shaders", e);
        }
    }

    private static long depthState(long dev, MemoryStack stack, boolean enable, boolean write, int func) {
        ByteBuffer desc = stack.calloc(4, 52);
        desc.putInt(0, enable ? 1 : 0).putInt(4, write ? 1 : 0).putInt(8, func);
        desc.put(16, (byte) 0xFF).put(17, (byte) 0xFF);
        for (int face = 20; face <= 36; face += 16) {
            desc.putInt(face, D3D11_STENCIL_OP_KEEP).putInt(face + 4, D3D11_STENCIL_OP_KEEP)
                .putInt(face + 8, D3D11_STENCIL_OP_KEEP).putInt(face + 12, D3D11_COMPARISON_ALWAYS);
        }
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(dev, ID3D11Device_CreateDepthStencilState, "ippp", memAddress(desc), memAddress(p)), "CreateDepthStencilState(internal)");
        return p.get(0);
    }

    void bindFullscreen(long context, long pixelShader, long depthState) {
        FFI.com(context, ID3D11DeviceContext_IASetInputLayout, "vpp", NULL);
        FFI.com(context, ID3D11DeviceContext_IASetPrimitiveTopology, "vpi", D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        FFI.com(context, ID3D11DeviceContext_VSSetShader, "vpppi", vertexShader, NULL, 0);
        FFI.com(context, ID3D11DeviceContext_PSSetShader, "vpppi", pixelShader, NULL, 0);
        FFI.com(context, ID3D11DeviceContext_OMSetBlendState, "vpppi", opaqueBlend, NULL, 0xFFFFFFFFL);
        FFI.com(context, ID3D11DeviceContext_OMSetDepthStencilState, "vppi", depthState, 0);
        FFI.com(context, ID3D11DeviceContext_RSSetState, "vpp", noCullScissor);
    }

    void close() {
        for (long obj : new long[]{vertexShader, vertexShaderFar, blitPixelShader, blit1to1PixelShader, presentVignettePixelShader, blit1to1VignettePixelShader, copyPixelShader, handDepthPixelShader, clearPixelShader, clearColorPixelShader, pointSampler, linearClampSampler, opaqueBlend, noDepth, writeDepthAlways, readDepthEqual, noCullScissor, clearConstants, vignetteConstants}) {
            release(obj);
        }
    }
}
