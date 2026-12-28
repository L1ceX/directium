package dev.dx11mod.backend;

final class VisShaders {
    private VisShaders() {}

    static final String PREPASS_VS = """
            cbuffer VisConstants : register(b0) {
                row_major float4x4 invViewProj;
                float4 rayOrigin;
                row_major float4x4 d3dViewProj;
                float4 camOffMinus8;
                float4 resolveBaseOff;
                float4 rayDx;
                float4 rayDy;
                float4 atlasInfo;
            };

            ByteAddressBuffer dx11_Positions : register(t0);

            struct VSInput {
                uint4 inst : TEXCOORD0;
                uint vid : SV_VertexID;
            };

            struct PSInput {
                float4 pos : SV_Position;
                nointerpolation uint visId : TEXCOORD0;
            };

            PSInput main(VSInput input) {
                PSInput o;
                if (input.vid >= input.inst.w) {
                    o.pos = asfloat(0x7FC00000u).xxxx;
                    o.visId = 0u;
                    return o;
                }
                uint2 v = dx11_Positions.Load2((input.inst.z + input.vid) * 8u);
                float3 localPos = float3(v.x & 0xFFFFu, v.x >> 16u, v.y & 0xFFFFu) * (1.0f / 2048.0f);
                int3 relSec = int3(input.inst.y & 0xFFu, (input.inst.y >> 8u) & 0xFFu, (input.inst.y >> 16u) & 0xFFu) - 128;
                float3 pos = localPos + float3(relSec) * 16.0f + camOffMinus8.xyz;
                o.pos = mul(float4(pos, 1.0f), d3dViewProj);
                o.visId = input.inst.x + (input.vid >> 2u);
                return o;
            }
            """;

    static final String PREPASS_PS = """
            uint main(float4 pos : SV_Position, nointerpolation uint visId : TEXCOORD0, uint primId : SV_PrimitiveID) : SV_Target0 {
                return visId | ((primId & 1u) << 31u);
            }
            """;

    static final String CUTOUT_PREPASS_VS = """
            cbuffer VisConstants : register(b0) {
                row_major float4x4 invViewProj;
                float4 rayOrigin;
                row_major float4x4 d3dViewProj;
                float4 camOffMinus8;
                float4 resolveBaseOff;
                float4 rayDx;
                float4 rayDy;
                float4 atlasInfo;
            };

            ByteAddressBuffer dx11_Vertices : register(t0);

            struct VSInput {
                uint4 inst : TEXCOORD0;
                uint vid : SV_VertexID;
            };

            struct PSInput {
                float4 pos : SV_Position;
                nointerpolation uint visId : TEXCOORD0;
                float2 uv0 : TEXCOORD1;
            };

            PSInput main(VSInput input) {
                PSInput o;
                if (input.vid >= input.inst.w) {
                    o.pos = asfloat(0x7FC00000u).xxxx;
                    o.visId = 0u;
                    o.uv0 = float2(0.0f, 0.0f);
                    return o;
                }
                uint4 v = dx11_Vertices.Load4((input.inst.z + input.vid) * 16u);
                float3 localPos = float3(v.x & 0xFFFFu, v.x >> 16u, v.y & 0xFFFFu) * (1.0f / 2048.0f);
                int3 relSec = int3(input.inst.y & 0xFFu, (input.inst.y >> 8u) & 0xFFu, (input.inst.y >> 16u) & 0xFFu) - 128;
                float3 pos = localPos + float3(relSec) * 16.0f + camOffMinus8.xyz;
                o.pos = mul(float4(pos, 1.0f), d3dViewProj);
                o.visId = input.inst.x + (input.vid >> 2u);
                o.uv0 = float2(v.w & 0xFFFFu, v.w >> 16u) * (1.0f / 65535.0f);
                return o;
            }
            """;

    static final String CUTOUT_PREPASS_PS = """
            Texture2D<float4> Sampler0 : register(t0);
            SamplerState sAtlas : register(s0);

            uint main(float4 pos : SV_Position, nointerpolation uint visId : TEXCOORD0, float2 uv0 : TEXCOORD1, uint primId : SV_PrimitiveID) : SV_Target0 {
                if (Sampler0.Sample(sAtlas, uv0).a < 0.5f) discard;
                return visId | ((primId & 1u) << 31u);
            }
            """;

    static final String RESOLVE_VS = """
            cbuffer VisConstants : register(b0) {
                row_major float4x4 invViewProj;
                float4 rayOrigin;
                row_major float4x4 d3dViewProj;
                float4 camOffMinus8;
                float4 resolveBaseOff;
                float4 rayDx;
                float4 rayDy;
                float4 atlasInfo;
            };

            struct VSOut {
                float4 pos : SV_Position;
                noperspective float3 rayDir : TEXCOORD0;
            };

            VSOut main(uint id : SV_VertexID) {
                VSOut o;
                float2 p = float2((id << 1u) & 2u, id & 2u);
                float2 d3dNdc = p * 2.0f - 1.0f;
                o.pos = float4(d3dNdc, 1.0f, 1.0f);
                o.rayDir = mul(float4(d3dNdc.x, -d3dNdc.y, 0.5f, 1.0f), invViewProj).xyz;
                return o;
            }
            """;

    private static final String SAMPLING_COMMON = """
            float4 sampleNearestGrad(Texture2D<float4> tex, SamplerState samp, float2 uv, float2 pixelSize,
                                     float2 atlasSize, float2 texelScreenSize, float lod) {
                float2 uvTexelCoords = uv * atlasSize;
                float2 texelCenter = round(uvTexelCoords) - 0.5f;
                float2 texelOffset = uvTexelCoords - texelCenter;
                texelOffset = (texelOffset - 0.5f) * pixelSize / max(texelScreenSize, float2(1e-8f, 1e-8f)) + 0.5f;
                texelOffset = clamp(texelOffset, 0.0f, 1.0f);
                uv = (texelCenter + texelOffset) * pixelSize;
                return tex.SampleLevel(samp, uv, lod);
            }

            float4 sampleRGSSGrad(Texture2D<float4> tex, SamplerState samp, float2 uv, float2 pixelSize,
                                  float2 atlasSize, float negLog2MinPixelSize, float minPixelSize, float2 du, float2 dv) {
                float2 tSq = du * du + dv * dv;
                float maxTSq = max(tSq.x, tSq.y);
                float minPxSq = minPixelSize * minPixelSize;
                [branch] if (maxTSq <= minPxSq) {
                    return sampleNearestGrad(tex, samp, uv, pixelSize, atlasSize, sqrt(tSq), 0.0f);
                }

                float ddSq = max(dot(du, du) * dot(dv, dv), 1e-30f);
                float mipLevelExact = max(0.0f, 0.25f * log2(ddSq) + negLog2MinPixelSize);

                static const float2 offsets[4] = {
                    float2( 0.125f,  0.375f),
                    float2(-0.125f, -0.375f),
                    float2( 0.375f, -0.125f),
                    float2(-0.375f,  0.125f)
                };
                float4 rgssColor = 0.0f;
                [unroll] for (int i = 0; i < 4; i++) {
                    rgssColor += tex.SampleLevel(samp, uv + offsets[i] * pixelSize, mipLevelExact);
                }
                rgssColor *= 0.25f;
                [branch] if (maxTSq >= 4.0f * minPxSq) {
                    return rgssColor;
                }
                float2 texelScreenSize = sqrt(tSq);
                float blendFactor = smoothstep(minPixelSize, minPixelSize * 2.0f, max(texelScreenSize.x, texelScreenSize.y));
                float4 nearestColor = sampleNearestGrad(tex, samp, uv, pixelSize, atlasSize, texelScreenSize, mipLevelExact);
                return lerp(nearestColor, rgssColor, blendFactor);
            }

            float linearFogValue(float d, float s, float e) {
                return saturate((d - s) / max(e - s, 1e-6f));
            }

            float4 applyFog(float4 inColor, float sph, float cyl, float4 fogColor,
                            float envStart, float envEnd, float rdStart, float rdEnd) {
                float fogValue = max(linearFogValue(sph, envStart, envEnd),
                                     linearFogValue(cyl, rdStart, rdEnd));
                return float4(lerp(inColor.rgb, fogColor.rgb, fogValue * fogColor.a), inColor.a);
            }
            """;

    static final String RESOLVE_PS = resolvePs(false, false);
    static final String RESOLVE_PS_SINGLE = resolvePs(true, false);
    static final String RESOLVE_PS_ANISO = resolvePs(false, true);
    static final String RESOLVE_PS_SINGLE_ANISO = resolvePs(true, true);

    private static String resolvePs(boolean singlePage, boolean aniso) {
        String extraPageBindings = singlePage ? "" : """
                ByteAddressBuffer page1 : register(t5);
                ByteAddressBuffer page2 : register(t6);
                ByteAddressBuffer page3 : register(t7);
                ByteAddressBuffer page4 : register(t8);
                ByteAddressBuffer page5 : register(t9);
                ByteAddressBuffer page6 : register(t10);
                ByteAddressBuffer page7 : register(t11);
                """;
        String slowPageLoader = singlePage ? "" : """
                void loadTri3Slow(uint pageSlot, uint a0, uint a1, uint a2, out uint4 qA, out uint4 qB, out uint4 qC) {
                    switch (pageSlot) {
                        case 1u:  qA = page1.Load4(a0); qB = page1.Load4(a1); qC = page1.Load4(a2); break;
                        case 2u:  qA = page2.Load4(a0); qB = page2.Load4(a1); qC = page2.Load4(a2); break;
                        case 3u:  qA = page3.Load4(a0); qB = page3.Load4(a1); qC = page3.Load4(a2); break;
                        case 4u:  qA = page4.Load4(a0); qB = page4.Load4(a1); qC = page4.Load4(a2); break;
                        case 5u:  qA = page5.Load4(a0); qB = page5.Load4(a1); qC = page5.Load4(a2); break;
                        case 6u:  qA = page6.Load4(a0); qB = page6.Load4(a1); qC = page6.Load4(a2); break;
                        default:  qA = page7.Load4(a0); qB = page7.Load4(a1); qC = page7.Load4(a2); break;
                    }
                }
                """;
        String fetchTri = singlePage ? """
                    qA = page0.Load4(a0);
                    qB = page0.Load4(a1);
                    qC = page0.Load4(a2);
                """ : """
                    uint pageSlot = s0.z;
                    [branch] if (pageSlot == 0u) {
                        qA = page0.Load4(a0);
                        qB = page0.Load4(a1);
                        qC = page0.Load4(a2);
                    } else {
                        loadTri3Slow(pageSlot, a0, a1, a2, qA, qB, qC);
                    }
                """;
        return """
            cbuffer VisConstants : register(b0) {
                row_major float4x4 invViewProj;
                float4 rayOrigin;
                row_major float4x4 d3dViewProj;
                float4 camOffMinus8;
                float4 resolveBaseOff;
                float4 rayDx;
                float4 rayDy;
                float4 atlasInfo;
            };
            cbuffer Globals : register(b1) {
                int3 CameraBlockPos;
                int _gpad0;
                float3 CameraOffset;
                float _gpad1;
                float2 ScreenSize;
                float GlintAlpha;
                float GameTime;
                int MenuBlurRadius;
                int UseRgss;
            };
            cbuffer Fog : register(b2) {
                float4 FogColor;
                float FogEnvironmentalStart;
                float FogEnvironmentalEnd;
                float FogRenderDistanceStart;
                float FogRenderDistanceEnd;
                float FogSkyEnd;
                float FogCloudsEnd;
            };

            Texture2D<uint> visTex : register(t0);
            ByteAddressBuffer dx11_Sections : register(t1);
            Texture2D<float4> Sampler0 : register(t2);
            Texture2D<float4> Sampler2 : register(t3);
            ByteAddressBuffer page0 : register(t4);
            """ + extraPageBindings + """

            SamplerState sAtlas : register(s0);
            SamplerState sLight : register(s1);

            """ + slowPageLoader + """

            float3 unpackPos(uint4 v, float3 secBase) {
                float3 localPos = float3(v.x & 0xFFFFu, v.x >> 16u, v.y & 0xFFFFu) * (1.0f / 2048.0f);
                return localPos + secBase;
            }

            float3 unpackColor3(uint c) {
                return float3(c & 0xFFu, (c >> 8u) & 0xFFu, (c >> 16u) & 0xFFu) * (1.0f / 255.0f);
            }

            float2 unpackUv0(uint u) {
                return float2(u & 0xFFFFu, u >> 16u) * (1.0f / 65535.0f);
            }

            float2 unpackUv2(uint y) {
                return float2((y >> 16u) & 0xFFu, (y >> 24u) & 0xFFu);
            }

            """ + SAMPLING_COMMON + """

            [earlydepthstencil]
            float4 main(float4 svPos : SV_Position, noperspective float3 rayDir : TEXCOORD0) : SV_Target0 {
                uint visId = visTex.Load(int3(int2(svPos.xy), 0));
                if (visId == 0u) discard;

                bool tri1 = (visId & 0x80000000u) != 0u;
                uint sectionId = ((visId >> 15u) & 0xFFFFu) - 1u;
                uint quadInSection = visId & 0x7FFFu;
                uint secOff = sectionId * 32u;
                uint4 s0 = dx11_Sections.Load4(secOff);
                int3 origin = asint(dx11_Sections.Load3(secOff + 16u));

                uint a = (s0.x + (quadInSection << 2u)) * 16u;
                float chunkVisibility = asfloat(s0.w);

                uint a0 = a + (tri1 ? 32u : 0u);
                uint a1 = a + (tri1 ? 48u : 16u);
                uint a2 = a + (tri1 ? 0u  : 32u);
                uint4 qA, qB, qC;
            """ + fetchTri + """

                float3 rBase = float3(origin - CameraBlockPos) + resolveBaseOff.xyz;
                float3 rA = unpackPos(qA, rBase);
                float3 rB = unpackPos(qB, rBase);
                float3 rC = unpackPos(qC, rBase);
                float3 e1 = rB - rA;
                float3 e2 = rC - rA;

                float3 cN = cross(e1, e2);
                float3 cU = cross(e2, rA);
                float3 cV = cross(rA, e1);

                float denom = dot(rayDir, cN);
                denom = abs(denom) < 1e-12f ? (denom >= 0.0f ? 1e-12f : -1e-12f) : denom;
                float invDenom = 1.0f / denom;
                float u = dot(rayDir, cU) * invDenom;
                float v = dot(rayDir, cV) * invDenom;

                float dDenDx = dot(rayDx.xyz, cN);
                float dDenDy = dot(rayDy.xyz, cN);
                float duDx = (dot(rayDx.xyz, cU) - u * dDenDx) * invDenom;
                float dvDx = (dot(rayDx.xyz, cV) - v * dDenDx) * invDenom;
                float duDy = (dot(rayDy.xyz, cU) - u * dDenDy) * invDenom;
                float dvDy = (dot(rayDy.xyz, cV) - v * dDenDy) * invDenom;

                float tHit = dot(rA, cN) * invDenom;
                float3 hitPos = rayOrigin.xyz + tHit * rayDir;
                float sph = length(hitPos);
                float cyl = max(length(hitPos.xz), abs(hitPos.y));
                float fogVal = max(linearFogValue(sph, FogEnvironmentalStart, FogEnvironmentalEnd),
                                   linearFogValue(cyl, FogRenderDistanceStart, FogRenderDistanceEnd));
                float keep = chunkVisibility * (1.0f - fogVal * FogColor.a);

                float2 uvA = unpackUv0(qA.w);
                float2 dUv1 = unpackUv0(qB.w) - uvA;
                float2 dUv2 = unpackUv0(qC.w) - uvA;
                float2 uv0 = uvA + u * dUv1 + v * dUv2;
                float2 uvDx = clamp(duDx * dUv1 + dvDx * dUv2, -0.25f, 0.25f);
                float2 uvDy = clamp(duDy * dUv1 + dvDy * dUv2, -0.25f, 0.25f);

            """ + (aniso ? """
                float4 texColor = Sampler0.SampleGrad(sAtlas, uv0, uvDx, uvDy);
            """ : """
                float2 pixelSize = atlasInfo.xy;
                float2 atlasSize = float2(rayDx.w, rayDy.w);
                float4 texColor;
                [branch] if (UseRgss == 1) {
                    texColor = sampleRGSSGrad(Sampler0, sAtlas, uv0, pixelSize, atlasSize, atlasInfo.z, atlasInfo.w, uvDx, uvDy);
                } else {
                    float2 texelScreenSize = sqrt(uvDx * uvDx + uvDy * uvDy);
                    float ddSq = max(dot(uvDx, uvDx) * dot(uvDy, uvDy), 1e-30f);
                    float lod = max(0.0f, 0.25f * log2(ddSq) + atlasInfo.z);
                    texColor = sampleNearestGrad(Sampler0, sAtlas, uv0, pixelSize, atlasSize, texelScreenSize, lod);
                }
            """) + """

                float2 uv2A = unpackUv2(qA.y);
                float2 uv2 = uv2A + u * (unpackUv2(qB.y) - uv2A) + v * (unpackUv2(qC.y) - uv2A);
                float2 lmCoord = clamp(uv2 * (1.0f / 256.0f) + (0.5f / 16.0f), 0.5f / 16.0f, 15.5f / 16.0f);
                float3 lm = Sampler2.SampleLevel(sLight, lmCoord, 0.0f).rgb;

                float3 cA = unpackColor3(qA.z);
                float3 vc = cA + u * (unpackColor3(qB.z) - cA) + v * (unpackColor3(qC.z) - cA);
                float3 rgb = texColor.rgb * vc * lm;
                return float4(lerp(FogColor.rgb, rgb, keep), 1.0f);
            }
            """;
    }

    static final String CUTOUT_DIRECT_VS = """
            cbuffer VisConstants : register(b0) {
                row_major float4x4 invViewProj;
                float4 rayOrigin;
                row_major float4x4 d3dViewProj;
                float4 camOffMinus8;
                float4 resolveBaseOff;
                float4 rayDx;
                float4 rayDy;
                float4 atlasInfo;
            };

            ByteAddressBuffer dx11_Vertices : register(t0);
            ByteAddressBuffer dx11_Sections : register(t1);
            Texture2D<float4> Sampler2 : register(t2);
            SamplerState sLight : register(s0);

            struct VSInput {
                uint4 inst : TEXCOORD0;
                uint vid : SV_VertexID;
            };

            struct PSIn {
                float4 pos : SV_Position;
                float4 vertexColor : COLOR0;
                float2 uv0 : TEXCOORD0;
                float sphDist : TEXCOORD1;
                float cylDist : TEXCOORD2;
                nointerpolation float chunkVis : TEXCOORD3;
            };

            PSIn main(VSInput input) {
                PSIn o;
                if (input.vid >= input.inst.w) {
                    o.pos = asfloat(0x7FC00000u).xxxx;
                    o.vertexColor = float4(0.0f, 0.0f, 0.0f, 0.0f);
                    o.uv0 = float2(0.0f, 0.0f);
                    o.sphDist = 0.0f;
                    o.cylDist = 0.0f;
                    o.chunkVis = 0.0f;
                    return o;
                }
                uint4 v = dx11_Vertices.Load4((input.inst.z + input.vid) * 16u);
                float3 localPos = float3(v.x & 0xFFFFu, v.x >> 16u, v.y & 0xFFFFu) * (1.0f / 2048.0f);
                int3 relSec = int3(input.inst.y & 0xFFu, (input.inst.y >> 8u) & 0xFFu, (input.inst.y >> 16u) & 0xFFu) - 128;
                float3 pos = localPos + float3(relSec) * 16.0f + camOffMinus8.xyz;

                o.pos = mul(float4(pos, 1.0f), d3dViewProj);
                float2 uv2 = float2((v.y >> 16u) & 0xFFu, (v.y >> 24u) & 0xFFu);
                float2 lmCoord = clamp(uv2 * (1.0f / 256.0f) + (0.5f / 16.0f), 0.5f / 16.0f, 15.5f / 16.0f);
                float4 lm = Sampler2.SampleLevel(sLight, lmCoord, 0.0f);
                uint c = v.z;
                float4 vc = float4(c & 0xFFu, (c >> 8u) & 0xFFu, (c >> 16u) & 0xFFu, (c >> 24u) & 0xFFu) * (1.0f / 255.0f);
                o.vertexColor = vc * lm;
                o.uv0 = float2(v.w & 0xFFFFu, v.w >> 16u) * (1.0f / 65535.0f);
                o.sphDist = length(pos);
                o.cylDist = max(length(pos.xz), abs(pos.y));
                uint sectionId = (input.inst.x >> 15u) - 1u;
                o.chunkVis = asfloat(dx11_Sections.Load(sectionId * 32u + 12u));
                return o;
            }
            """;

    private static String sortedVs(boolean singlePage) {
        return sortedVs(singlePage, false);
    }

    private static String sortedVs(boolean singlePage, boolean noFog) {
        String extraSrvs = singlePage ? "" : """
                ByteAddressBuffer dx11_Vertices1 : register(t3);
                ByteAddressBuffer dx11_Vertices2 : register(t4);
                ByteAddressBuffer dx11_Vertices3 : register(t5);
                """;
        String loadVert = singlePage
                ? "    uint4 v = dx11_Vertices0.Load4((inst.z + localVert) * 16u);\n"
                : """
                    uint addr = (inst.z + localVert) * 16u;
                    uint pg = inst.w & 3u;
                    uint4 v;
                    [branch] if (pg == 0u) v = dx11_Vertices0.Load4(addr);
                    else if (pg == 1u) v = dx11_Vertices1.Load4(addr);
                    else if (pg == 2u) v = dx11_Vertices2.Load4(addr);
                    else v = dx11_Vertices3.Load4(addr);
                  """;
        String fogCb = noFog ? "" : """
                cbuffer Fog : register(b1) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };
                """;
        String uvField = noFog ? "float2 uv0 : TEXCOORD0;" : "float3 uvFog : TEXCOORD0;";
        String shadeOut = noFog ? """
                    o.vcKeep = vc * lm;
                    o.uv0 = float2(v.w & 0xFFFFu, v.w >> 16u) * (1.0f / 65535.0f);
                """ : """
                    float chunkVis = asfloat(inst.y);
                    float xzSq = pos.x * pos.x + pos.z * pos.z;
                    float sph = sqrt(xzSq + pos.y * pos.y);
                    float cyl = max(sqrt(xzSq), abs(pos.y));
                    float fogVal = max(saturate((sph - FogEnvironmentalStart) * camOffMinus8.w),
                                       saturate((cyl - FogRenderDistanceStart) * resolveBaseOff.w));
                    float keep = chunkVis * (1.0f - fogVal * FogColor.a);
                    o.vcKeep = float4(vc.rgb * lm.rgb * keep, vc.a * lm.a * lerp(FogColor.a, 1.0f, chunkVis));
                    float2 uv0 = float2(v.w & 0xFFFFu, v.w >> 16u) * (1.0f / 65535.0f);
                    o.uvFog = float3(uv0, 1.0f - keep);
                """;
        return """
                cbuffer VisConstants : register(b0) {
                    row_major float4x4 invViewProj;
                    float4 rayOrigin;
                    row_major float4x4 d3dViewProj;
                    float4 camOffMinus8;
                    float4 resolveBaseOff;
                    float4 rayDx;
                    float4 rayDy;
                    float4 atlasInfo;
                };
                """ + fogCb + """

                ByteAddressBuffer dx11_Vertices0 : register(t0);
                ByteAddressBuffer dx11_SortedInsts : register(t1);
                Texture2D<float4> Sampler2 : register(t2);
                """ + extraSrvs + """
                SamplerState sLight : register(s0);

                struct PSIn {
                    float4 pos : SV_Position;
                    float4 vcKeep : COLOR0;
                    """ + uvField + """
                };

                PSIn main(uint vid : SV_VertexID) {
                    uint slot = vid >> 17u;
                    uint localVert = vid & 0x1FFFFu;
                    uint4 inst = dx11_SortedInsts.Load4(slot * 16u);
                """ + loadVert + """
                    float3 localPos = float3(v.x & 0xFFFFu, v.x >> 16u, v.y & 0xFFFFu) * (1.0f / 2048.0f);
                    int3 relSec = int3(inst.x & 0xFFu, (inst.x >> 8u) & 0xFFu, (inst.x >> 16u) & 0xFFu) - 128;
                    float3 pos = localPos + float3(relSec) * 16.0f + camOffMinus8.xyz;

                    PSIn o;
                    o.pos = mul(float4(pos, 1.0f), d3dViewProj);
                    float2 uv2 = float2((v.y >> 16u) & 0xFFu, (v.y >> 24u) & 0xFFu);
                    float2 lmCoord = clamp(uv2 * (1.0f / 256.0f) + (0.5f / 16.0f), 0.5f / 16.0f, 15.5f / 16.0f);
                    float4 lm = Sampler2.SampleLevel(sLight, lmCoord, 0.0f);
                    uint c = v.z;
                    float4 vc = float4(c & 0xFFu, (c >> 8u) & 0xFFu, (c >> 16u) & 0xFFu, (c >> 24u) & 0xFFu) * (1.0f / 255.0f);
                """ + shadeOut + """
                    return o;
                }
                """;
    }

    private static String sortedCoplanarVs(boolean singlePage) {
        return sortedCoplanarVs(singlePage, false);
    }

    private static String sortedCoplanarVs(boolean singlePage, boolean noFog) {
        String extraSrvs = singlePage ? "" : """
                ByteAddressBuffer dx11_Vertices1 : register(t3);
                ByteAddressBuffer dx11_Vertices2 : register(t4);
                ByteAddressBuffer dx11_Vertices3 : register(t5);
                """;
        String loadVert = singlePage
                ? "    uint4 v = dx11_Vertices0.Load4((input.inst.z + input.vid) * 16u);\n"
                : """
                    uint addr = (input.inst.z + input.vid) * 16u;
                    uint pg = input.inst.w >> 30u;
                    uint4 v;
                    [branch] if (pg == 0u) v = dx11_Vertices0.Load4(addr);
                    else if (pg == 1u) v = dx11_Vertices1.Load4(addr);
                    else if (pg == 2u) v = dx11_Vertices2.Load4(addr);
                    else v = dx11_Vertices3.Load4(addr);
                  """;
        String fogCb = noFog ? "" : """
                cbuffer Fog : register(b1) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };
                """;
        String uvField = noFog ? "float2 uv0 : TEXCOORD0;" : "float3 uvFog : TEXCOORD0;";
        String uvZero = noFog ? "        o.uv0 = float2(0.0f, 0.0f);\n" : "        o.uvFog = float3(0.0f, 0.0f, 0.0f);\n";
        String shadeOut = noFog ? """
                    o.vcKeep = vc * lm;
                    o.uv0 = float2(v.w & 0xFFFFu, v.w >> 16u) * (1.0f / 65535.0f);
                """ : """
                    float chunkVis = asfloat(input.inst.y);
                    float xzSq = pos.x * pos.x + pos.z * pos.z;
                    float sph = sqrt(xzSq + pos.y * pos.y);
                    float cyl = max(sqrt(xzSq), abs(pos.y));
                    float fogVal = max(saturate((sph - FogEnvironmentalStart) * camOffMinus8.w),
                                       saturate((cyl - FogRenderDistanceStart) * resolveBaseOff.w));
                    float keep = chunkVis * (1.0f - fogVal * FogColor.a);
                    o.vcKeep = float4(vc.rgb * lm.rgb * keep, vc.a * lm.a * lerp(FogColor.a, 1.0f, chunkVis));
                    float2 uv0 = float2(v.w & 0xFFFFu, v.w >> 16u) * (1.0f / 65535.0f);
                    o.uvFog = float3(uv0, 1.0f - keep);
                """;
        return """
                cbuffer VisConstants : register(b0) {
                    row_major float4x4 invViewProj;
                    float4 rayOrigin;
                    row_major float4x4 d3dViewProj;
                    float4 camOffMinus8;
                    float4 resolveBaseOff;
                    float4 rayDx;
                    float4 rayDy;
                    float4 atlasInfo;
                };
                """ + fogCb + """

                ByteAddressBuffer dx11_Vertices0 : register(t0);
                Texture2D<float4> Sampler2 : register(t2);
                """ + extraSrvs + """
                SamplerState sLight : register(s0);

                struct VSInput {
                    uint4 inst : TEXCOORD0;
                    uint vid : SV_VertexID;
                };

                struct PSIn {
                    float4 pos : SV_Position;
                    float4 vcKeep : COLOR0;
                    """ + uvField + """
                };

                PSIn main(VSInput input) {
                    PSIn o;
                    uint vertCount = input.inst.w & 0x3FFFFFFFu;
                    if (input.vid >= vertCount) {
                        o.pos = asfloat(0x7FC00000u).xxxx;
                        o.vcKeep = float4(0.0f, 0.0f, 0.0f, 0.0f);
                """ + uvZero + """
                        return o;
                    }
                """ + loadVert + """
                    float3 localPos = float3(v.x & 0xFFFFu, v.x >> 16u, v.y & 0xFFFFu) * (1.0f / 2048.0f);
                    int3 relSec = int3(input.inst.x & 0xFFu, (input.inst.x >> 8u) & 0xFFu, (input.inst.x >> 16u) & 0xFFu) - 128;
                    float3 pos = localPos + float3(relSec) * 16.0f + camOffMinus8.xyz;

                    o.pos = mul(float4(pos, 1.0f), d3dViewProj);
                    float2 uv2 = float2((v.y >> 16u) & 0xFFu, (v.y >> 24u) & 0xFFu);
                    float2 lmCoord = clamp(uv2 * (1.0f / 256.0f) + (0.5f / 16.0f), 0.5f / 16.0f, 15.5f / 16.0f);
                    float4 lm = Sampler2.SampleLevel(sLight, lmCoord, 0.0f);
                    uint c = v.z;
                    float4 vc = float4(c & 0xFFu, (c >> 8u) & 0xFFu, (c >> 16u) & 0xFFu, (c >> 24u) & 0xFFu) * (1.0f / 255.0f);
                """ + shadeOut + """
                    return o;
                }
                """;
    }

    static final String SORTED_SINGLE_VS = sortedVs(true, false);
    static final String SORTED_SINGLE_NOFOG_VS = sortedVs(true, true);
    static final String SORTED_VS = sortedVs(false, false);
    static final String SORTED_COPLANAR_SINGLE_VS = sortedCoplanarVs(true, false);
    static final String SORTED_COPLANAR_SINGLE_NOFOG_VS = sortedCoplanarVs(true, true);
    static final String SORTED_COPLANAR_VS = sortedCoplanarVs(false, false);

    private static String sortedFastPs(boolean tripwire, boolean aniso) {
        return sortedFastPs(tripwire, aniso, false);
    }

    private static String sortedFastPs(boolean tripwire, boolean aniso, boolean noFog) {
        if (noFog && aniso && !tripwire) {
            return """
                    Texture2D<float4> Sampler0 : register(t0);
                    SamplerState sAtlas : register(s0);

                    struct PSIn {
                        float4 pos : SV_Position;
                        float4 vcKeep : COLOR0;
                        float2 uv0 : TEXCOORD0;
                    };

                    [earlydepthstencil]
                    float4 main(PSIn i) : SV_Target0 {
                        return Sampler0.Sample(sAtlas, i.uv0) * i.vcKeep;
                    }
                    """;
        }
        String cbDecls = aniso ? """
                cbuffer Fog : register(b0) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };
                """ : """
                cbuffer VisConstants : register(b0) {
                    row_major float4x4 invViewProj;
                    float4 rayOrigin;
                    row_major float4x4 d3dViewProj;
                    float4 camOffMinus8;
                    float4 resolveBaseOff;
                    float4 rayDx;
                    float4 rayDy;
                    float4 atlasInfo;
                };
                cbuffer Globals : register(b1) {
                    int3 CameraBlockPos;
                    int _gpad0;
                    float3 CameraOffset;
                    float _gpad1;
                    float2 ScreenSize;
                    float GlintAlpha;
                    float GameTime;
                    int MenuBlurRadius;
                    int UseRgss;
                };
                cbuffer Fog : register(b2) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };
                """;
        String sampleExpr = aniso
                ? "    float4 texColor = Sampler0.Sample(sAtlas, i.uvFog.xy);\n"
                : """
                      float2 uv0 = i.uvFog.xy;
                      float2 pixelSize = atlasInfo.xy;
                      float2 atlasSize = float2(rayDx.w, rayDy.w);
                      float2 du = ddx(uv0);
                      float2 dv = ddy(uv0);
                      float4 texColor;
                      [branch] if (UseRgss == 1) {
                          texColor = sampleRGSSGrad(Sampler0, sAtlas, uv0, pixelSize, atlasSize, atlasInfo.z, atlasInfo.w, du, dv);
                      } else {
                          float2 texelScreenSize = sqrt(du * du + dv * dv);
                          float ddSq = max(dot(du, du) * dot(dv, dv), 1e-30f);
                          float lod = max(0.0f, 0.25f * log2(ddSq) + atlasInfo.z);
                          texColor = sampleNearestGrad(Sampler0, sAtlas, uv0, pixelSize, atlasSize, texelScreenSize, lod);
                      }
                  """;
        return cbDecls + """

                Texture2D<float4> Sampler0 : register(t0);
                SamplerState sAtlas : register(s0);

                """ + (aniso ? "" : SAMPLING_COMMON + "\n") + """
                struct PSIn {
                    float4 pos : SV_Position;
                    float4 vcKeep : COLOR0;
                    float3 uvFog : TEXCOORD0;
                };

                """ + (tripwire ? "" : "[earlydepthstencil]\n") + """
                float4 main(PSIn i) : SV_Target0 {
                """ + sampleExpr + """
                    float a = texColor.a * i.vcKeep.a;
                """ + (tripwire ? "    if (a < 0.1f) discard;\n" : "") + """
                    return float4(texColor.rgb * i.vcKeep.rgb + FogColor.rgb * i.uvFog.z, a);
                }
                """;
    }

    private static String terrainDirectPs(boolean alphaCutout, boolean tripwire, boolean aniso) {
        String sampleExpr = aniso
                ? "    float4 texColor = Sampler0.Sample(sAtlas, i.uv0);\n"
                : """
                      float2 pixelSize = atlasInfo.xy;
                      float2 atlasSize = float2(rayDx.w, rayDy.w);
                      float2 du = ddx(i.uv0);
                      float2 dv = ddy(i.uv0);
                      float4 texColor;
                      [branch] if (UseRgss == 1) {
                          texColor = sampleRGSSGrad(Sampler0, sAtlas, i.uv0, pixelSize, atlasSize, atlasInfo.z, atlasInfo.w, du, dv);
                      } else {
                          float2 texelScreenSize = sqrt(du * du + dv * dv);
                          float ddSq = max(dot(du, du) * dot(dv, dv), 1e-30f);
                          float lod = max(0.0f, 0.25f * log2(ddSq) + atlasInfo.z);
                          texColor = sampleNearestGrad(Sampler0, sAtlas, i.uv0, pixelSize, atlasSize, texelScreenSize, lod);
                      }
                  """;
        return """
                cbuffer VisConstants : register(b0) {
                    row_major float4x4 invViewProj;
                    float4 rayOrigin;
                    row_major float4x4 d3dViewProj;
                    float4 camOffMinus8;
                    float4 resolveBaseOff;
                    float4 rayDx;
                    float4 rayDy;
                    float4 atlasInfo;
                };
                cbuffer Globals : register(b1) {
                    int3 CameraBlockPos;
                    int _gpad0;
                    float3 CameraOffset;
                    float _gpad1;
                    float2 ScreenSize;
                    float GlintAlpha;
                    float GameTime;
                    int MenuBlurRadius;
                    int UseRgss;
                };
                cbuffer Fog : register(b2) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };

                Texture2D<float4> Sampler0 : register(t0);
                SamplerState sAtlas : register(s0);

                """ + SAMPLING_COMMON + """

                struct PSIn {
                    float4 pos : SV_Position;
                    float4 vertexColor : COLOR0;
                    float2 uv0 : TEXCOORD0;
                    float sphDist : TEXCOORD1;
                    float cylDist : TEXCOORD2;
                    nointerpolation float chunkVis : TEXCOORD3;
                };

                float4 main(PSIn i) : SV_Target0 {
                """ + sampleExpr
                + (alphaCutout ? "    if (texColor.a < 0.5f) discard;\n" : "") + """
                    float4 color = texColor * i.vertexColor;
                    color = lerp(float4(FogColor.rgb, FogColor.a * color.a), color, i.chunkVis);
                """ + (tripwire ? "    if (color.a < 0.1f) discard;\n" : "") + """
                    return applyFog(color, i.sphDist, i.cylDist, FogColor, FogEnvironmentalStart, FogEnvironmentalEnd,
                                    FogRenderDistanceStart, FogRenderDistanceEnd);
                }
                """;
    }

    static final String SOLID_DIRECT_VS = """
            cbuffer VisConstants : register(b0) {
                row_major float4x4 invViewProj;
                float4 rayOrigin;
                row_major float4x4 d3dViewProj;
                float4 camOffMinus8;
                float4 resolveBaseOff;
                float4 rayDx;
                float4 rayDy;
                float4 atlasInfo;
            };

            ByteAddressBuffer dx11_Vertices : register(t0);
            ByteAddressBuffer dx11_Sections : register(t1);
            Texture2D<float4> Sampler2 : register(t2);
            SamplerState sLight : register(s0);

            struct VSInput {
                uint4 inst : TEXCOORD0;
                uint vid : SV_VertexID;
            };

            struct PSIn {
                float4 pos : SV_Position;
                float4 vcVis : COLOR0;
                float4 uvDist : TEXCOORD0;
            };

            PSIn main(VSInput input) {
                PSIn o;
                if (input.vid >= input.inst.w) {
                    o.pos = asfloat(0x7FC00000u).xxxx;
                    o.vcVis = float4(0.0f, 0.0f, 0.0f, 0.0f);
                    o.uvDist = float4(0.0f, 0.0f, 0.0f, 0.0f);
                    return o;
                }
                uint4 v = dx11_Vertices.Load4((input.inst.z + input.vid) * 16u);
                float3 localPos = float3(v.x & 0xFFFFu, v.x >> 16u, v.y & 0xFFFFu) * (1.0f / 2048.0f);
                int3 relSec = int3(input.inst.y & 0xFFu, (input.inst.y >> 8u) & 0xFFu, (input.inst.y >> 16u) & 0xFFu) - 128;
                float3 pos = localPos + float3(relSec) * 16.0f + camOffMinus8.xyz;

                o.pos = mul(float4(pos, 1.0f), d3dViewProj);
                float2 uv2 = float2((v.y >> 16u) & 0xFFu, (v.y >> 24u) & 0xFFu);
                float2 lmCoord = clamp(uv2 * (1.0f / 256.0f) + (0.5f / 16.0f), 0.5f / 16.0f, 15.5f / 16.0f);
                float3 lm = Sampler2.SampleLevel(sLight, lmCoord, 0.0f).rgb;
                uint c = v.z;
                float3 vc = float3(c & 0xFFu, (c >> 8u) & 0xFFu, (c >> 16u) & 0xFFu) * (1.0f / 255.0f);
                uint sectionId = (input.inst.x >> 15u) - 1u;
                float chunkVis = asfloat(dx11_Sections.Load(sectionId * 32u + 12u));
                o.vcVis = float4(vc * lm, chunkVis);
                float2 uv0 = float2(v.w & 0xFFFFu, v.w >> 16u) * (1.0f / 65535.0f);
                o.uvDist = float4(uv0, length(pos), max(length(pos.xz), abs(pos.y)));
                return o;
            }
            """;

    private static String solidDirectPs(boolean clearVis) {
        String outputDecl = clearVis
                ? """
                  struct PSOut {
                      float4 color : SV_Target0;
                      uint vis : SV_Target1;
                  };
                  """
                : "";
        String retType = clearVis ? "PSOut" : "float4";
        String retTarget = clearVis ? "" : " : SV_Target0";
        String retStmt = clearVis
                ? """
                      PSOut o;
                      o.color = finalColor;
                      o.vis = 0u;
                      return o;
                  """
                : "    return finalColor;\n";
        return """
                cbuffer VisConstants : register(b0) {
                    row_major float4x4 invViewProj;
                    float4 rayOrigin;
                    row_major float4x4 d3dViewProj;
                    float4 camOffMinus8;
                    float4 resolveBaseOff;
                    float4 rayDx;
                    float4 rayDy;
                    float4 atlasInfo;
                };
                cbuffer Globals : register(b1) {
                    int3 CameraBlockPos;
                    int _gpad0;
                    float3 CameraOffset;
                    float _gpad1;
                    float2 ScreenSize;
                    float GlintAlpha;
                    float GameTime;
                    int MenuBlurRadius;
                    int UseRgss;
                };
                cbuffer Fog : register(b2) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };

                Texture2D<float4> Sampler0 : register(t0);
                SamplerState sAtlas : register(s0);

                """ + SAMPLING_COMMON + """

                struct PSIn {
                    float4 pos : SV_Position;
                    float4 vcVis : COLOR0;
                    float4 uvDist : TEXCOORD0;
                };
                """ + outputDecl + """
                [earlydepthstencil]
                """ + retType + " main(PSIn i)" + retTarget + """
                {
                    float2 pixelSize = atlasInfo.xy;
                    float2 atlasSize = float2(rayDx.w, rayDy.w);
                    float2 du = ddx(i.uvDist.xy);
                    float2 dv = ddy(i.uvDist.xy);
                    float4 texColor;
                    [branch] if (UseRgss == 1) {
                        texColor = sampleRGSSGrad(Sampler0, sAtlas, i.uvDist.xy, pixelSize, atlasSize, atlasInfo.z, atlasInfo.w, du, dv);
                    } else {
                        float2 texelScreenSize = sqrt(du * du + dv * dv);
                        float ddSq = max(dot(du, du) * dot(dv, dv), 1e-30f);
                        float lod = max(0.0f, 0.25f * log2(ddSq) + atlasInfo.z);
                        texColor = sampleNearestGrad(Sampler0, sAtlas, i.uvDist.xy, pixelSize, atlasSize, texelScreenSize, lod);
                    }
                    float3 rgb = texColor.rgb * i.vcVis.rgb;
                    float fogVal = max(linearFogValue(i.uvDist.z, FogEnvironmentalStart, FogEnvironmentalEnd),
                                       linearFogValue(i.uvDist.w, FogRenderDistanceStart, FogRenderDistanceEnd));
                    float keep = i.vcVis.a * (1.0f - fogVal * FogColor.a);
                    float4 finalColor = float4(lerp(FogColor.rgb, rgb, keep), 1.0f);
                """ + retStmt + """
                }
                """;
    }

    static final String SOLID_DIRECT_PS = solidDirectPs(false);
    static final String SOLID_DIRECT_PS_CLEAR_VIS = solidDirectPs(true);

    private static String fullDirectVs(boolean hizSections, boolean psLightmap) {
        return fullDirectVs(hizSections, psLightmap, false, false);
    }

    private static String fullDirectVs(boolean hizSections, boolean psLightmap, boolean noFog) {
        return fullDirectVs(hizSections, psLightmap, noFog, noFog);
    }

    private static String fullDirectVs(boolean hizSections, boolean psLightmap, boolean noFog, boolean noFade) {
        return fullDirectVs(hizSections, psLightmap, noFog, noFade, false);
    }

    private static String fullDirectVs(boolean hizSections, boolean psLightmap, boolean noFog, boolean noFade, boolean envOnlyFog) {
        StringBuilder srv = new StringBuilder();
        srv.append("ByteAddressBuffer dx11_Vertices : register(t0);\n");
        if (hizSections && !noFade) {
            srv.append("ByteAddressBuffer dx11_Sections : register(t1);\n");
        }
        if (!psLightmap) {
            srv.append("Texture2D<float4> Sampler2 : register(t2);\n");
            srv.append("SamplerState sLight : register(s0);\n");
        }
        String fogCb = noFog ? "" : """
                cbuffer Fog : register(b1) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };
                """;
        String colorType = noFog ? "float3 vcKeep : COLOR0;" : "float4 vcKeep : COLOR0;";
        String colorZero = noFog ? "    o.vcKeep = float3(0.0f, 0.0f, 0.0f);\n" : "    o.vcKeep = float4(0.0f, 0.0f, 0.0f, 0.0f);\n";
        String chunkVisExpr = (noFog || noFade) ? ""
                : (hizSections
                ? "    float chunkVis = asfloat(dx11_Sections.Load(((input.inst.x >> 15u) - 1u) * 32u + 12u));\n"
                : "    float chunkVis = asfloat(input.inst.x);\n");
        String keepExpr = noFade
                ? "    float keep = 1.0f - fogVal * FogColor.a;\n"
                : "    float keep = chunkVis * (1.0f - fogVal * FogColor.a);\n";
        String fogExpr = noFog ? "    o.vcKeep = baseRgb;\n"
                : envOnlyFog ? """
                    float sph = sqrt(dot(pos, pos));
                    float fogVal = saturate((sph - FogEnvironmentalStart) * camOffMinus8.w);
                """ + keepExpr + """
                    o.vcKeep = float4(baseRgb * keep, 1.0f - keep);
                """
                : """
                    float xzSq = pos.x * pos.x + pos.z * pos.z;
                    float sph = sqrt(xzSq + pos.y * pos.y);
                    float cyl = max(sqrt(xzSq), abs(pos.y));
                    float fogVal = max(saturate((sph - FogEnvironmentalStart) * camOffMinus8.w),
                                       saturate((cyl - FogRenderDistanceStart) * resolveBaseOff.w));
                """ + keepExpr + """
                    o.vcKeep = float4(baseRgb * keep, 1.0f - keep);
                """;
        String psInType = psLightmap ? "float4 uvs : TEXCOORD0;" : "float2 uv0 : TEXCOORD0;";
        String psZeroUv = psLightmap ? "    o.uvs = float4(0.0f, 0.0f, 0.0f, 0.0f);\n" : "    o.uv0 = float2(0.0f, 0.0f);\n";
        String lmCalc = psLightmap
                ? """
                    float2 uv2 = float2((v.y >> 16u) & 0xFFu, (v.y >> 24u) & 0xFFu);
                    float2 lmCoord = clamp(uv2 * (1.0f / 256.0f) + (0.5f / 16.0f), 0.5f / 16.0f, 15.5f / 16.0f);
                    float3 baseRgb = vc;
                  """
                : """
                    float2 uv2 = float2((v.y >> 16u) & 0xFFu, (v.y >> 24u) & 0xFFu);
                    float2 lmCoord = clamp(uv2 * (1.0f / 256.0f) + (0.5f / 16.0f), 0.5f / 16.0f, 15.5f / 16.0f);
                    float3 baseRgb = vc * Sampler2.SampleLevel(sLight, lmCoord, 0.0f).rgb;
                  """;
        String uvOut = psLightmap
                ? "    o.uvs = float4(uv0, lmCoord);\n"
                : "    o.uv0 = uv0;\n";
        return """
                cbuffer VisConstants : register(b0) {
                    row_major float4x4 invViewProj;
                    float4 rayOrigin;
                    row_major float4x4 d3dViewProj;
                    float4 camOffMinus8;
                    float4 resolveBaseOff;
                    float4 rayDx;
                    float4 rayDy;
                    float4 atlasInfo;
                };
                """ + fogCb + """

                """ + srv + """

                struct VSInput {
                    uint4 inst : TEXCOORD0;
                    uint vid : SV_VertexID;
                };

                struct PSIn {
                    float4 pos : SV_Position;
                    """ + colorType + """
                    """ + psInType + """
                };

                PSIn main(VSInput input) {
                    PSIn o;
                """ + ((TerrainPages.ZERO_PAD_CLUSTERS && !hizSections) ? "" : """
                    if (input.vid >= input.inst.w) {
                        o.pos = asfloat(0x7FC00000u).xxxx;
                """ + colorZero + psZeroUv + """
                        return o;
                    }
                """) + """
                    uint4 v = dx11_Vertices.Load4((input.inst.z + input.vid) * 16u);
                    float3 localPos = float3(v.x & 0xFFFFu, v.x >> 16u, v.y & 0xFFFFu) * (1.0f / 2048.0f);
                    int3 relSec = int3(input.inst.y & 0xFFu, (input.inst.y >> 8u) & 0xFFu, (input.inst.y >> 16u) & 0xFFu) - 128;
                    float3 pos = localPos + float3(relSec) * 16.0f + camOffMinus8.xyz;

                    o.pos = mul(float4(pos, 1.0f), d3dViewProj);
                    uint c = v.z;
                    float3 vc = float3(c & 0xFFu, (c >> 8u) & 0xFFu, (c >> 16u) & 0xFFu) * (1.0f / 255.0f);
                """ + lmCalc + chunkVisExpr + fogExpr + """
                    float2 uv0 = float2(v.w & 0xFFFFu, v.w >> 16u) * (1.0f / 65535.0f);
                """ + uvOut + """
                    return o;
                }
                """;
    }

    private static String fullDirectPs(boolean cutout, boolean psLightmap) {
        return fullDirectPs(cutout, psLightmap, false);
    }

    private static String fullDirectPs(boolean cutout, boolean psLightmap, boolean noFog) {
        String srvDecls = psLightmap ? """
                Texture2D<float4> Sampler0 : register(t0);
                Texture2D<float4> Sampler2 : register(t1);
                SamplerState sAtlas : register(s0);
                SamplerState sLight : register(s1);
                """ : """
                Texture2D<float4> Sampler0 : register(t0);
                SamplerState sAtlas : register(s0);
                """;
        String fogCb = noFog ? "" : """
                cbuffer Fog : register(b0) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };
                """;
        String colorIn = noFog ? "float3 vcKeep : COLOR0;" : "float4 vcKeep : COLOR0;";
        String uvIn = psLightmap ? "float4 uvs : TEXCOORD0;" : "float2 uv0 : TEXCOORD0;";
        String sampleTex = psLightmap
                ? "    float4 texColor = Sampler0.Sample(sAtlas, i.uvs.xy);\n"
                : "    float4 texColor = Sampler0.Sample(sAtlas, i.uv0);\n";
        String shade;
        if (noFog) {
            shade = psLightmap
                    ? "    float3 lm = Sampler2.SampleLevel(sLight, i.uvs.zw, 0.0f).rgb;\n    return float4(texColor.rgb * lm * i.vcKeep, 1.0f);\n"
                    : "    return float4(texColor.rgb * i.vcKeep, 1.0f);\n";
        } else {
            shade = psLightmap
                    ? "    float3 lm = Sampler2.SampleLevel(sLight, i.uvs.zw, 0.0f).rgb;\n    return float4(texColor.rgb * lm * i.vcKeep.rgb + FogColor.rgb * i.vcKeep.a, 1.0f);\n"
                    : "    return float4(texColor.rgb * i.vcKeep.rgb + FogColor.rgb * i.vcKeep.a, 1.0f);\n";
        }
        return fogCb + """

                """ + srvDecls + """

                struct PSIn {
                    float4 pos : SV_Position;
                    """ + colorIn + """
                    """ + uvIn + """
                };

                """ + (cutout ? "" : "[earlydepthstencil]\n") + """
                float4 main(PSIn i) : SV_Target0 {
                """ + sampleTex + (cutout ? "    if (texColor.a < 0.5f) discard;\n" : "") + shade + """
                }
                """;
    }

    private static String texGreedyVs(boolean hizSections, boolean psLightmap) {
        return texGreedyVs(hizSections, psLightmap, false, false);
    }

    private static String texGreedyVs(boolean hizSections, boolean psLightmap, boolean noFog) {
        return texGreedyVs(hizSections, psLightmap, noFog, noFog);
    }

    private static String texGreedyVs(boolean hizSections, boolean psLightmap, boolean noFog, boolean noFade) {
        return texGreedyVs(hizSections, psLightmap, noFog, noFade, false);
    }

    private static String texGreedyVs(boolean hizSections, boolean psLightmap, boolean noFog, boolean noFade, boolean envOnlyFog) {
        StringBuilder srv = new StringBuilder();
        srv.append("ByteAddressBuffer dx11_Vertices : register(t0);\n");
        if (hizSections && !noFade) {
            srv.append("ByteAddressBuffer dx11_Sections : register(t1);\n");
        }
        if (!psLightmap) {
            srv.append("Texture2D<float4> Sampler2 : register(t2);\n");
            srv.append("SamplerState sLight : register(s0);\n");
        }
        String fogCb = noFog ? "" : """
                cbuffer Fog : register(b1) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };
                """;
        String colorType = noFog ? "float3 vcKeep : COLOR0;" : "float4 vcKeep : COLOR0;";
        String colorZero = noFog ? "    o.vcKeep = float3(0.0f, 0.0f, 0.0f);\n" : "    o.vcKeep = float4(0.0f, 0.0f, 0.0f, 0.0f);\n";
        String chunkVisExpr = (noFog || noFade) ? ""
                : (hizSections
                ? "    float chunkVis = asfloat(dx11_Sections.Load(((input.inst.x >> 15u) - 1u) * 32u + 12u));\n"
                : "    float chunkVis = asfloat(input.inst.x);\n");
        String keepExpr = noFade
                ? "    float keep = 1.0f - fogVal * FogColor.a;\n"
                : "    float keep = chunkVis * (1.0f - fogVal * FogColor.a);\n";
        String fogExpr = noFog ? "    o.vcKeep = baseRgb;\n"
                : envOnlyFog ? """
                    float sph = sqrt(dot(pos, pos));
                    float fogVal = saturate((sph - FogEnvironmentalStart) * camOffMinus8.w);
                """ + keepExpr + """
                    o.vcKeep = float4(baseRgb * keep, 1.0f - keep);
                """
                : """
                    float xzSq = pos.x * pos.x + pos.z * pos.z;
                    float sph = sqrt(xzSq + pos.y * pos.y);
                    float cyl = max(sqrt(xzSq), abs(pos.y));
                    float fogVal = max(saturate((sph - FogEnvironmentalStart) * camOffMinus8.w),
                                       saturate((cyl - FogRenderDistanceStart) * resolveBaseOff.w));
                """ + keepExpr + """
                    o.vcKeep = float4(baseRgb * keep, 1.0f - keep);
                """;
        String dirtExpr = noFog
                ? (psLightmap ? "    o.dirtKeep = baseDirt;\n" : "    o.dirtKeep = baseDirt;\n")
                : "    o.dirtKeep = baseDirt * keep;\n";
        String psInType = psLightmap
                ? "float4 uvs : TEXCOORD0;\n    float3 dirtKeep : COLOR1;\n    nointerpolation float slice : TEXCOORD1;"
                : "float2 uv0 : TEXCOORD0;\n    float3 dirtKeep : COLOR1;\n    nointerpolation float slice : TEXCOORD1;";
        String psZeroUv = psLightmap
                ? "    o.uvs = float4(0.0f, 0.0f, 0.0f, 0.0f);\n    o.dirtKeep = float3(0.0f, 0.0f, 0.0f);\n    o.slice = 0.0f;\n"
                : "    o.uv0 = float2(0.0f, 0.0f);\n    o.dirtKeep = float3(0.0f, 0.0f, 0.0f);\n    o.slice = 0.0f;\n";
        String lmCalc = psLightmap
                ? """
                    float2 uv2 = float2((v.y >> 16u) & 0xFFu, (v.y >> 24u) & 0xFFu);
                    float2 lmCoord = clamp(uv2 * (1.0f / 256.0f) + (0.5f / 16.0f), 0.5f / 16.0f, 15.5f / 16.0f);
                    float3 baseRgb = vc.rgb;
                    float3 baseDirt = vc.a > 0.998f ? vc.rgb : vc.aaa;
                  """
                : """
                    float2 uv2 = float2((v.y >> 16u) & 0xFFu, (v.y >> 24u) & 0xFFu);
                    float2 lmCoord = clamp(uv2 * (1.0f / 256.0f) + (0.5f / 16.0f), 0.5f / 16.0f, 15.5f / 16.0f);
                    float3 lmVal = Sampler2.SampleLevel(sLight, lmCoord, 0.0f).rgb;
                    float3 baseRgb = vc.rgb * lmVal;
                    float3 baseDirt = (vc.a > 0.998f ? vc.rgb : vc.aaa) * lmVal;
                  """;
        String uvOut = psLightmap
                ? "    o.uvs = float4(uv0, lmCoord);\n" + dirtExpr + "    o.slice = slice;\n"
                : "    o.uv0 = uv0;\n" + dirtExpr + "    o.slice = slice;\n";
        return """
                cbuffer VisConstants : register(b0) {
                    row_major float4x4 invViewProj;
                    float4 rayOrigin;
                    row_major float4x4 d3dViewProj;
                    float4 camOffMinus8;
                    float4 resolveBaseOff;
                    float4 rayDx;
                    float4 rayDy;
                    float4 atlasInfo;
                };
                """ + fogCb + """

                """ + srv + """

                struct VSInput {
                    uint4 inst : TEXCOORD0;
                    uint vid : SV_VertexID;
                };

                struct PSIn {
                    float4 pos : SV_Position;
                    """ + colorType + """
                    """ + psInType + """
                };

                PSIn main(VSInput input) {
                    PSIn o;
                """ + ((TerrainPages.ZERO_PAD_CLUSTERS && !hizSections) ? "" : """
                    if (input.vid >= input.inst.w) {
                        o.pos = asfloat(0x7FC00000u).xxxx;
                """ + colorZero + psZeroUv + """
                        return o;
                    }
                """) + """
                    uint4 v = dx11_Vertices.Load4((input.inst.z + input.vid) * 16u);
                    float3 localPos = float3(v.x & 0xFFFFu, v.x >> 16u, v.y & 0xFFFFu) * (1.0f / 2048.0f);
                    int3 relSec = int3(input.inst.y & 0xFFu, (input.inst.y >> 8u) & 0xFFu, (input.inst.y >> 16u) & 0xFFu) - 128;
                    float3 pos = localPos + float3(relSec) * 16.0f + camOffMinus8.xyz;

                    o.pos = mul(float4(pos, 1.0f), d3dViewProj);
                    if ((v.w & 0x10000000u) != 0u) {
                        o.pos.z -= 3e-7f * o.pos.w;
                    }
                    uint c = v.z;
                    float4 vc = float4(c & 0xFFu, (c >> 8u) & 0xFFu, (c >> 16u) & 0xFFu, c >> 24u) * (1.0f / 255.0f);
                """ + lmCalc + chunkVisExpr + fogExpr + """
                    float2 uv0 = float2(v.w & 0xFFu, (v.w >> 8u) & 0xFFu);
                    float slice = float((v.w >> 16u) & 0xFFFu);
                """ + uvOut + """
                    return o;
                }
                """;
    }

    private static String texGreedyPs(boolean cutout, boolean psLightmap) {
        return texGreedyPs(cutout, psLightmap, false);
    }

    private static String texGreedyPs(boolean cutout, boolean psLightmap, boolean noFog) {
        String srvDecls = psLightmap ? """
                Texture2DArray<float4> Sampler0 : register(t0);
                Texture2D<float4> Sampler2 : register(t1);
                SamplerState sArray : register(s0);
                SamplerState sLight : register(s1);
                """ : """
                Texture2DArray<float4> Sampler0 : register(t0);
                SamplerState sArray : register(s0);
                """;
        String fogCb = noFog ? "" : """
                cbuffer Fog : register(b0) {
                    float4 FogColor;
                    float FogEnvironmentalStart;
                    float FogEnvironmentalEnd;
                    float FogRenderDistanceStart;
                    float FogRenderDistanceEnd;
                    float FogSkyEnd;
                    float FogCloudsEnd;
                };
                """;
        String colorIn = noFog ? "float3 vcKeep : COLOR0;" : "float4 vcKeep : COLOR0;";
        String uvIn = psLightmap
                ? "float4 uvs : TEXCOORD0;\n    float3 dirtKeep : COLOR1;\n    nointerpolation float slice : TEXCOORD1;"
                : "float2 uv0 : TEXCOORD0;\n    float3 dirtKeep : COLOR1;\n    nointerpolation float slice : TEXCOORD1;";
        String sampleTex = psLightmap
                ? "    float4 texColor = Sampler0.Sample(sArray, float3(i.uvs.xy, i.slice));\n"
                : "    float4 texColor = Sampler0.Sample(sArray, float3(i.uv0, i.slice));\n";
        String shade;
        if (noFog) {
            if (cutout) {
                shade = psLightmap
                        ? "    float3 lm = Sampler2.SampleLevel(sLight, i.uvs.zw, 0.0f).rgb;\n    return float4(texColor.rgb * lm * i.vcKeep, 1.0f);\n"
                        : "    return float4(texColor.rgb * i.vcKeep, 1.0f);\n";
            } else {
                shade = psLightmap
                        ? "    float3 lm = Sampler2.SampleLevel(sLight, i.uvs.zw, 0.0f).rgb;\n    float3 lit = lerp(i.dirtKeep, i.vcKeep, texColor.a);\n    return float4(texColor.rgb * lm * lit, 1.0f);\n"
                        : "    float3 lit = lerp(i.dirtKeep, i.vcKeep, texColor.a);\n    return float4(texColor.rgb * lit, 1.0f);\n";
            }
        } else if (cutout) {
            shade = psLightmap
                    ? "    float3 lm = Sampler2.SampleLevel(sLight, i.uvs.zw, 0.0f).rgb;\n    return float4(texColor.rgb * lm * i.vcKeep.rgb + FogColor.rgb * i.vcKeep.a, 1.0f);\n"
                    : "    return float4(texColor.rgb * i.vcKeep.rgb + FogColor.rgb * i.vcKeep.a, 1.0f);\n";
        } else {
            shade = psLightmap
                    ? "    float3 lm = Sampler2.SampleLevel(sLight, i.uvs.zw, 0.0f).rgb;\n    float3 lit = lerp(i.dirtKeep, i.vcKeep.rgb, texColor.a);\n    return float4(texColor.rgb * lm * lit + FogColor.rgb * i.vcKeep.a, 1.0f);\n"
                    : "    float3 lit = lerp(i.dirtKeep, i.vcKeep.rgb, texColor.a);\n    return float4(texColor.rgb * lit + FogColor.rgb * i.vcKeep.a, 1.0f);\n";
        }
        return fogCb + """

                """ + srvDecls + """

                struct PSIn {
                    float4 pos : SV_Position;
                    """ + colorIn + """
                    """ + uvIn + """
                };

                """ + (cutout ? "" : "[earlydepthstencil]\n") + """
                float4 main(PSIn i) : SV_Target0 {
                """ + sampleTex + (cutout ? "    if (texColor.a < 0.5f) discard;\n" : "") + shade + """
                }
                """;
    }

    static final String TEX_GREEDY_VS = texGreedyVs(false, false);
    static final String TEX_GREEDY_FOG_NOFADE_VS = texGreedyVs(false, false, false, true);
    static final String TEX_GREEDY_ENVFOG_VS = texGreedyVs(false, false, false, true, true);
    static final String TEX_GREEDY_NOFOG_VS = texGreedyVs(false, false, true);
    static final String TEX_GREEDY_HIZ_VS = texGreedyVs(true, false);
    static final String TEX_GREEDY_PSLM_VS = texGreedyVs(false, true);
    static final String TEX_GREEDY_FOG_NOFADE_PSLM_VS = texGreedyVs(false, true, false, true);
    static final String TEX_GREEDY_ENVFOG_PSLM_VS = texGreedyVs(false, true, false, true, true);
    static final String TEX_GREEDY_NOFOG_PSLM_VS = texGreedyVs(false, true, true);
    static final String TEX_GREEDY_HIZ_PSLM_VS = texGreedyVs(true, true);
    static final String TEX_GREEDY_SOLID_PS = texGreedyPs(false, false);
    static final String TEX_GREEDY_SOLID_NOFOG_PS = texGreedyPs(false, false, true);
    static final String TEX_GREEDY_CUTOUT_PS = texGreedyPs(true, false);
    static final String TEX_GREEDY_CUTOUT_NOFOG_PS = texGreedyPs(true, false, true);
    static final String TEX_GREEDY_SOLID_PSLM_PS = texGreedyPs(false, true);
    static final String TEX_GREEDY_SOLID_NOFOG_PSLM_PS = texGreedyPs(false, true, true);
    static final String TEX_GREEDY_CUTOUT_PSLM_PS = texGreedyPs(true, true);
    static final String TEX_GREEDY_CUTOUT_NOFOG_PSLM_PS = texGreedyPs(true, true, true);

    static final String FULL_DIRECT_VS = fullDirectVs(false, false);
    static final String FULL_DIRECT_FOG_NOFADE_VS = fullDirectVs(false, false, false, true);
    static final String FULL_DIRECT_ENVFOG_VS = fullDirectVs(false, false, false, true, true);
    static final String FULL_DIRECT_NOFOG_VS = fullDirectVs(false, false, true);
    static final String FULL_DIRECT_HIZ_VS = fullDirectVs(true, false);
    static final String FULL_DIRECT_PSLM_VS = fullDirectVs(false, true);
    static final String FULL_DIRECT_FOG_NOFADE_PSLM_VS = fullDirectVs(false, true, false, true);
    static final String FULL_DIRECT_ENVFOG_PSLM_VS = fullDirectVs(false, true, false, true, true);
    static final String FULL_DIRECT_NOFOG_PSLM_VS = fullDirectVs(false, true, true);
    static final String FULL_DIRECT_HIZ_PSLM_VS = fullDirectVs(true, true);
    static final String SOLID_DIRECT_FAST_PS = fullDirectPs(false, false);
    static final String SOLID_DIRECT_NOFOG_PS = fullDirectPs(false, false, true);
    static final String CUTOUT_DIRECT_FAST_PS = fullDirectPs(true, false);
    static final String CUTOUT_DIRECT_NOFOG_PS = fullDirectPs(true, false, true);
    static final String SOLID_DIRECT_FAST_PSLM_PS = fullDirectPs(false, true);
    static final String SOLID_DIRECT_NOFOG_PSLM_PS = fullDirectPs(false, true, true);
    static final String CUTOUT_DIRECT_FAST_PSLM_PS = fullDirectPs(true, true);
    static final String CUTOUT_DIRECT_NOFOG_PSLM_PS = fullDirectPs(true, true, true);

    static final String CUTOUT_DIRECT_PS = terrainDirectPs(true, false, false);
    static final String TRANSLUCENT_PS = sortedFastPs(false, false, false);
    static final String TRANSLUCENT_PS_ANISO = sortedFastPs(false, true, false);
    static final String TRANSLUCENT_NOFOG_PS_ANISO = sortedFastPs(false, true, true);
    static final String TRIPWIRE_PS = sortedFastPs(true, false, false);
    static final String TRIPWIRE_PS_ANISO = sortedFastPs(true, true, false);
}
