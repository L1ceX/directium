package dev.dx11mod.backend;

final class HiZShaders {
    private HiZShaders() {}

    static final String DOWNSAMPLE_5_HLSL = """
            Texture2D<float> src : register(t0);
            RWTexture2D<float> dst0 : register(u0);
            RWTexture2D<float> dst1 : register(u1);
            RWTexture2D<float> dst2 : register(u2);
            RWTexture2D<float> dst3 : register(u3);
            RWTexture2D<float> dst4 : register(u4);
            cbuffer Down : register(b0) {
                uint4 sizes;
                uint4 extra;
            };
            groupshared float s[16][16];
            [numthreads(16, 16, 1)]
            void main(uint3 gid : SV_GroupID, uint3 gtid : SV_GroupThreadID, uint3 tid : SV_DispatchThreadID) {
                float v = 0.0f;
                if (tid.x < sizes.z && tid.y < sizes.w) {
                    uint2 base = tid.xy * 2u;
                    uint2 maxSrc = sizes.xy - 1u;
                    float d00 = src.Load(int3(min(base, maxSrc), 0));
                    float d10 = src.Load(int3(min(base + uint2(1u, 0u), maxSrc), 0));
                    float d01 = src.Load(int3(min(base + uint2(0u, 1u), maxSrc), 0));
                    float d11 = src.Load(int3(min(base + uint2(1u, 1u), maxSrc), 0));
                    v = max(max(d00, d10), max(d01, d11));
                    dst0[tid.xy] = v;
                }
                s[gtid.y][gtid.x] = v;
                if (extra.x <= 1u) return;
                GroupMemoryBarrierWithGroupSync();

                uint2 d1 = (sizes.zw + 1u) >> 1u;
                if (gtid.x < 8u && gtid.y < 8u) {
                    uint2 p = gtid.xy * 2u;
                    v = max(max(s[p.y][p.x], s[p.y][p.x + 1u]), max(s[p.y + 1u][p.x], s[p.y + 1u][p.x + 1u]));
                    uint2 outPos = gid.xy * 8u + gtid.xy;
                    if (outPos.x < d1.x && outPos.y < d1.y) dst1[outPos] = v;
                    else v = 0.0f;
                }
                GroupMemoryBarrierWithGroupSync();
                if (gtid.x < 8u && gtid.y < 8u) s[gtid.y][gtid.x] = v;
                if (extra.x <= 2u) return;
                GroupMemoryBarrierWithGroupSync();

                uint2 d2 = (d1 + 1u) >> 1u;
                if (gtid.x < 4u && gtid.y < 4u) {
                    uint2 p = gtid.xy * 2u;
                    v = max(max(s[p.y][p.x], s[p.y][p.x + 1u]), max(s[p.y + 1u][p.x], s[p.y + 1u][p.x + 1u]));
                    uint2 outPos = gid.xy * 4u + gtid.xy;
                    if (outPos.x < d2.x && outPos.y < d2.y) dst2[outPos] = v;
                    else v = 0.0f;
                }
                GroupMemoryBarrierWithGroupSync();
                if (gtid.x < 4u && gtid.y < 4u) s[gtid.y][gtid.x] = v;
                if (extra.x <= 3u) return;
                GroupMemoryBarrierWithGroupSync();

                uint2 d3 = (d2 + 1u) >> 1u;
                if (gtid.x < 2u && gtid.y < 2u) {
                    uint2 p = gtid.xy * 2u;
                    v = max(max(s[p.y][p.x], s[p.y][p.x + 1u]), max(s[p.y + 1u][p.x], s[p.y + 1u][p.x + 1u]));
                    uint2 outPos = gid.xy * 2u + gtid.xy;
                    if (outPos.x < d3.x && outPos.y < d3.y) dst3[outPos] = v;
                    else v = 0.0f;
                }
                GroupMemoryBarrierWithGroupSync();
                if (gtid.x < 2u && gtid.y < 2u) s[gtid.y][gtid.x] = v;
                if (extra.x <= 4u) return;
                GroupMemoryBarrierWithGroupSync();

                uint2 d4 = (d3 + 1u) >> 1u;
                if (gtid.x == 0u && gtid.y == 0u) {
                    v = max(max(s[0][0], s[0][1]), max(s[1][0], s[1][1]));
                    if (gid.x < d4.x && gid.y < d4.y) dst4[gid.xy] = v;
                }
            }
            """;

    static final String DOWNSAMPLE_TAIL6_HLSL = """
            Texture2D<float> src : register(t0);
            RWTexture2D<float> dst0 : register(u0);
            RWTexture2D<float> dst1 : register(u1);
            RWTexture2D<float> dst2 : register(u2);
            RWTexture2D<float> dst3 : register(u3);
            RWTexture2D<float> dst4 : register(u4);
            RWTexture2D<float> dst5 : register(u5);
            cbuffer Down : register(b0) {
                uint4 sizes;
                uint4 extra;
            };
            groupshared float s[32][32];
            [numthreads(32, 32, 1)]
            void main(uint3 gtid : SV_GroupThreadID) {
                float v = 0.0f;
                if (gtid.x < sizes.z && gtid.y < sizes.w) {
                    uint2 base = gtid.xy * 2u;
                    uint2 maxSrc = sizes.xy - 1u;
                    float d00 = src.Load(int3(min(base, maxSrc), 0));
                    float d10 = src.Load(int3(min(base + uint2(1u, 0u), maxSrc), 0));
                    float d01 = src.Load(int3(min(base + uint2(0u, 1u), maxSrc), 0));
                    float d11 = src.Load(int3(min(base + uint2(1u, 1u), maxSrc), 0));
                    v = max(max(d00, d10), max(d01, d11));
                    dst0[gtid.xy] = v;
                }
                s[gtid.y][gtid.x] = v;
                if (extra.x <= 1u) return;
                GroupMemoryBarrierWithGroupSync();

                uint2 d1 = (sizes.zw + 1u) >> 1u;
                if (gtid.x < 16u && gtid.y < 16u) {
                    uint2 p = gtid.xy * 2u;
                    v = max(max(s[p.y][p.x], s[p.y][p.x + 1u]), max(s[p.y + 1u][p.x], s[p.y + 1u][p.x + 1u]));
                    if (gtid.x < d1.x && gtid.y < d1.y) dst1[gtid.xy] = v;
                    else v = 0.0f;
                }
                GroupMemoryBarrierWithGroupSync();
                if (gtid.x < 16u && gtid.y < 16u) s[gtid.y][gtid.x] = v;
                if (extra.x <= 2u) return;
                GroupMemoryBarrierWithGroupSync();

                uint2 d2 = (d1 + 1u) >> 1u;
                if (gtid.x < 8u && gtid.y < 8u) {
                    uint2 p = gtid.xy * 2u;
                    v = max(max(s[p.y][p.x], s[p.y][p.x + 1u]), max(s[p.y + 1u][p.x], s[p.y + 1u][p.x + 1u]));
                    if (gtid.x < d2.x && gtid.y < d2.y) dst2[gtid.xy] = v;
                    else v = 0.0f;
                }
                GroupMemoryBarrierWithGroupSync();
                if (gtid.x < 8u && gtid.y < 8u) s[gtid.y][gtid.x] = v;
                if (extra.x <= 3u) return;
                GroupMemoryBarrierWithGroupSync();

                uint2 d3 = (d2 + 1u) >> 1u;
                if (gtid.x < 4u && gtid.y < 4u) {
                    uint2 p = gtid.xy * 2u;
                    v = max(max(s[p.y][p.x], s[p.y][p.x + 1u]), max(s[p.y + 1u][p.x], s[p.y + 1u][p.x + 1u]));
                    if (gtid.x < d3.x && gtid.y < d3.y) dst3[gtid.xy] = v;
                    else v = 0.0f;
                }
                GroupMemoryBarrierWithGroupSync();
                if (gtid.x < 4u && gtid.y < 4u) s[gtid.y][gtid.x] = v;
                if (extra.x <= 4u) return;
                GroupMemoryBarrierWithGroupSync();

                uint2 d4 = (d3 + 1u) >> 1u;
                if (gtid.x < 2u && gtid.y < 2u) {
                    uint2 p = gtid.xy * 2u;
                    v = max(max(s[p.y][p.x], s[p.y][p.x + 1u]), max(s[p.y + 1u][p.x], s[p.y + 1u][p.x + 1u]));
                    if (gtid.x < d4.x && gtid.y < d4.y) dst4[gtid.xy] = v;
                    else v = 0.0f;
                }
                GroupMemoryBarrierWithGroupSync();
                if (gtid.x < 2u && gtid.y < 2u) s[gtid.y][gtid.x] = v;
                if (extra.x <= 5u) return;
                GroupMemoryBarrierWithGroupSync();

                if (gtid.x == 0u && gtid.y == 0u) {
                    dst5[uint2(0u, 0u)] = max(max(s[0][0], s[0][1]), max(s[1][0], s[1][1]));
                }
            }
            """;

    static final String DOWNSAMPLE_HLSL = DOWNSAMPLE_5_HLSL;

    private static final String CULL_CONSTANTS = """
            cbuffer Cull : register(b0) {
                float4x4 viewProj;
                int4 camBlock;
                float4 camOffset;
                uint4 counts;
                float4 fogParams;
            };
            """;

    private static final String CULL_COMMON = """
            ByteAddressBuffer sectionsIn : register(t0);
            ByteAddressBuffer sections : register(t1);
            Texture2D<float> hiz : register(t2);
            """ + CULL_CONSTANTS + """
            bool sectionVisible(uint id) {
                uint4 s1 = sections.Load4(id * 32u + 16u);
                int3 origin = asint(s1.xyz);
                uint aabb = s1.w;
                float3 bMin = float3(0.0f, 0.0f, 0.0f);
                float3 bMax = float3(16.0f, 16.0f, 16.0f);
                if ((aabb & 0x02000000u) != 0u) {
                    bMin = float3(aabb & 15u, (aabb >> 4u) & 15u, (aabb >> 8u) & 15u);
                    bMax = float3(((aabb >> 12u) & 15u) + 1u, ((aabb >> 16u) & 15u) + 1u, ((aabb >> 20u) & 15u) + 1u);
                    if ((aabb & 0x01000000u) != 0u) {
                        bMin -= 1.0f;
                        bMax += 1.0f;
                    }
                }
                float3 base = float3(origin - camBlock.xyz) + camOffset.xyz;
                float3 lo = base + bMin;
                float3 hi = base + bMax;
                float2 lower = 1e9f, upper = -1e9f;
                float nearest = 1.0f;
                [unroll] for (uint c = 0u; c < 8u; c++) {
                    float3 p = float3((c & 1u) ? hi.x : lo.x, (c & 2u) ? hi.y : lo.y, (c & 4u) ? hi.z : lo.z);
                    float4 clip = mul(viewProj, float4(p, 1.0f));
                    if (clip.w <= 0.05f) return true;
                    float3 ndc = clip.xyz / clip.w;
                    lower = min(lower, ndc.xy);
                    upper = max(upper, ndc.xy);
                    nearest = min(nearest, ndc.z * 0.5f + 0.5f);
                }
                float2 uvLo = lower * 0.5f + 0.5f;
                float2 uvHi = upper * 0.5f + 0.5f;
                bool cullOffscreen = (counts.y & 0x80000000u) != 0u;
                if (uvHi.x < 0.0f || uvHi.y < 0.0f || uvLo.x > 1.0f || uvLo.y > 1.0f) return !cullOffscreen;
                if (nearest <= 0.0f) return true;
                uvLo = saturate(uvLo);
                uvHi = saturate(uvHi);
                uint2 srcDims = counts.zw;
                uint2 pxLo = min((uint2) (uvLo * float2(srcDims)), srcDims - 1u);
                uint2 pxHi = min((uint2) (uvHi * float2(srcDims)), srcDims - 1u);
                uint mips = counts.y & 0xFFFFu;
                uint maxSpan = max(pxHi.x - pxLo.x, pxHi.y - pxLo.y);
                uint mip = maxSpan <= 1u ? 0u : min((uint) firstbithigh(maxSpan), mips - 1u);
                if (mip > 0u) {
                    uint2 aFine = pxLo >> mip;
                    uint2 bFine = pxHi >> mip;
                    if (bFine.x - aFine.x <= 1u && bFine.y - aFine.y <= 1u) mip--;
                }
                uint2 a = pxLo >> (mip + 1u);
                uint2 b = pxHi >> (mip + 1u);
                float farthest = max(max(hiz.Load(int3(a, mip)), hiz.Load(int3(b.x, a.y, mip))),
                                     max(hiz.Load(int3(a.x, b.y, mip)), hiz.Load(int3(b, mip))));
                return nearest <= farthest + 1e-5f;
            }
            """;

    private static final String EMIT_SECTION_CLUSTERS = """
            void countRunClusters(uint rem, inout uint c0, inout uint c1, inout uint c2, inout uint c3) {
                uint n0 = rem >> 8u;
                rem &= 255u;
                if (rem > 192u) { c0 += n0 + 1u; return; }
                c0 += n0;
                uint n1 = rem >> 6u;
                rem &= 63u;
                if (rem > 48u) { c1 += n1 + 1u; return; }
                c1 += n1;
                uint n2 = rem >> 4u;
                rem &= 15u;
                if (rem > 12u) { c2 += n2 + 1u; return; }
                c2 += n2;
                c3 += (rem + 3u) >> 2u;
            }
            void writeRunClusters(uint id, uint arenaStart, uint fade, uint relPacked, bool visLayout,
                                  uint bucketBase, uint q, uint rem,
                                  inout uint out0, inout uint out1, inout uint out2, inout uint out3) {
                uint b0 = bucketBase;
                uint b1 = bucketBase + 1u;
                uint b2 = bucketBase + 2u;
                uint b3 = bucketBase + 3u;
                uint idShift = (id + 1u) << 15u;
                while (rem >= 256u) {
                    uint4 inst = visLayout
                            ? uint4(idShift | (q & 0x7FFFu), relPacked | (b0 << 24u), arenaStart + (q << 2u), 1024u)
                            : uint4(id, fade, arenaStart + (q << 2u), 1024u);
                    instancesOut.Store4((out0++) * 16u, inst);
                    q += 256u; rem -= 256u;
                }
                if (rem > 192u) {
                    uint4 inst = visLayout
                            ? uint4(idShift | (q & 0x7FFFu), relPacked | (b0 << 24u), arenaStart + (q << 2u), rem << 2u)
                            : uint4(id, fade, arenaStart + (q << 2u), rem << 2u);
                    instancesOut.Store4((out0++) * 16u, inst);
                    return;
                }
                while (rem >= 64u) {
                    uint4 inst = visLayout
                            ? uint4(idShift | (q & 0x7FFFu), relPacked | (b1 << 24u), arenaStart + (q << 2u), 256u)
                            : uint4(id, fade, arenaStart + (q << 2u), 256u);
                    instancesOut.Store4((out1++) * 16u, inst);
                    q += 64u; rem -= 64u;
                }
                if (rem > 48u) {
                    uint4 inst = visLayout
                            ? uint4(idShift | (q & 0x7FFFu), relPacked | (b1 << 24u), arenaStart + (q << 2u), rem << 2u)
                            : uint4(id, fade, arenaStart + (q << 2u), rem << 2u);
                    instancesOut.Store4((out1++) * 16u, inst);
                    return;
                }
                while (rem >= 16u) {
                    uint4 inst = visLayout
                            ? uint4(idShift | (q & 0x7FFFu), relPacked | (b2 << 24u), arenaStart + (q << 2u), 64u)
                            : uint4(id, fade, arenaStart + (q << 2u), 64u);
                    instancesOut.Store4((out2++) * 16u, inst);
                    q += 16u; rem -= 16u;
                }
                if (rem > 12u) {
                    uint4 inst = visLayout
                            ? uint4(idShift | (q & 0x7FFFu), relPacked | (b2 << 24u), arenaStart + (q << 2u), rem << 2u)
                            : uint4(id, fade, arenaStart + (q << 2u), rem << 2u);
                    instancesOut.Store4((out2++) * 16u, inst);
                    return;
                }
                while (rem >= 4u) {
                    uint4 inst = visLayout
                            ? uint4(idShift | (q & 0x7FFFu), relPacked | (b3 << 24u), arenaStart + (q << 2u), 16u)
                            : uint4(id, fade, arenaStart + (q << 2u), 16u);
                    instancesOut.Store4((out3++) * 16u, inst);
                    q += 4u; rem -= 4u;
                }
                if (rem > 0u) {
                    uint4 inst = visLayout
                            ? uint4(idShift | (q & 0x7FFFu), relPacked | (b3 << 24u), arenaStart + (q << 2u), rem << 2u)
                            : uint4(id, fade, arenaStart + (q << 2u), rem << 2u);
                    instancesOut.Store4((out3++) * 16u, inst);
                }
            }
            void emitSectionClusters(uint id, uint drawSlot) {
                uint4 s0 = sections.Load4(id * 32u);
                uint verts = s0.y;
                if (verts == 0u) return;
                uint4 s1 = sections.Load4(id * 32u + 16u);
                int3 origin = asint(s1.xyz);
                float3 camRel = float3(camBlock.xyz - origin) - camOffset.xyz;
                if (fogParams.x > 0.5f) {
                    float3 fd = max(float3(0.0f, 0.0f, 0.0f), abs(camRel - 8.0f) - 8.0f);
                    float xzSq = fd.x * fd.x + fd.z * fd.z;
                    if (xzSq + fd.y * fd.y >= fogParams.y || fd.y >= fogParams.z || xzSq >= fogParams.w) return;
                }
                uint4 meta = sectionMeta.Load4(id * 16u);
                uint g[8];
                g[0] = meta.x & 0xFFFFu; g[1] = meta.x >> 16u;
                g[2] = meta.y & 0xFFFFu; g[3] = meta.y >> 16u;
                g[4] = meta.z & 0xFFFFu; g[5] = meta.z >> 16u;
                g[6] = meta.w & 0xFFFFu; g[7] = meta.w >> 16u;
                uint mask = 0x7Fu;
                if ((counts.y & 0x10000000u) != 0u) {
                    mask = (1u << 3u);
                    if (camRel.x > -1.0f) mask |= (1u << 0u);
                    if (camRel.z > -1.0f) mask |= (1u << 1u);
                    if (camRel.y > -1.0f) mask |= (1u << 2u);
                    if (camRel.x < 17.0f) mask |= (1u << 4u);
                    if (camRel.z < 17.0f) mask |= (1u << 5u);
                    if (camRel.y < 17.0f) mask |= (1u << 6u);
                }
                uint runS[4];
                uint runL[4];
                uint runCount = 0u;
                uint c0 = 0u, c1 = 0u, c2 = 0u, c3 = 0u;
                int curStart = -1;
                [unroll] for (uint gr = 0u; gr < 7u; gr++) {
                    uint gCur = g[gr];
                    uint gNext = g[gr + 1u];
                    if (gNext != gCur) {
                        if ((mask & (1u << gr)) != 0u) {
                            if (curStart < 0) curStart = (int) gCur;
                        } else if (curStart >= 0) {
                            uint len = gCur - (uint) curStart;
                            runS[runCount] = (uint) curStart;
                            runL[runCount] = len;
                            countRunClusters(len, c0, c1, c2, c3);
                            runCount++;
                            curStart = -1;
                        }
                    }
                }
                if (curStart >= 0) {
                    uint len = g[7] - (uint) curStart;
                    if (len > 0u) {
                        runS[runCount] = (uint) curStart;
                        runL[runCount] = len;
                        countRunClusters(len, c0, c1, c2, c3);
                        runCount++;
                    }
                }
                if (runCount == 0u) return;

                uint bucketBase = drawSlot * """ + TerrainPages.VIS_CLUSTER_COUNT + """
u;
                uint out0 = 0u, out1 = 0u, out2 = 0u, out3 = 0u;
                uint baseSlot;
                if (c0 != 0u) {
                    args.InterlockedAdd(bucketBase * 20u + 4u, c0, baseSlot);
                    out0 = args.Load(bucketBase * 20u + 16u) + baseSlot;
                }
                if (c1 != 0u) {
                    uint b = bucketBase + 1u;
                    args.InterlockedAdd(b * 20u + 4u, c1, baseSlot);
                    out1 = args.Load(b * 20u + 16u) + baseSlot;
                }
                if (c2 != 0u) {
                    uint b = bucketBase + 2u;
                    args.InterlockedAdd(b * 20u + 4u, c2, baseSlot);
                    out2 = args.Load(b * 20u + 16u) + baseSlot;
                }
                if (c3 != 0u) {
                    uint b = bucketBase + 3u;
                    args.InterlockedAdd(b * 20u + 4u, c3, baseSlot);
                    out3 = args.Load(b * 20u + 16u) + baseSlot;
                }

                bool visLayout = (counts.y & 0x40000000u) != 0u;
                int3 relSec = (origin >> 4) - (camBlock.xyz >> 4) + 128;
                uint relPacked = ((uint) relSec.x & 0xFFu) | (((uint) relSec.y & 0xFFu) << 8u) | (((uint) relSec.z & 0xFFu) << 16u);
                uint arenaStart = s0.x;
                uint fade = s0.w;
                for (uint r = 0u; r < runCount; r++) {
                    writeRunClusters(id, arenaStart, fade, relPacked, visLayout, bucketBase, runS[r], runL[r], out0, out1, out2, out3);
                }
            }
            """;

    static final String INIT_ARGS_HLSL = """
            cbuffer InitArgs : register(b0) {
                uint4 info;
                uint4 pairs[128];
            };
            RWByteAddressBuffer args1 : register(u0);
            RWByteAddressBuffer args2 : register(u1);
            [numthreads(64, 1, 1)]
            void main(uint3 gtid : SV_GroupThreadID) {
                for (uint b = gtid.x; b < info.x; b += 64u) {
                    uint4 p = pairs[b >> 1u];
                    uint indexCount = (b & 1u) != 0u ? p.z : p.x;
                    uint startInst = (b & 1u) != 0u ? p.w : p.y;
                    uint off = b * 20u;
                    args1.Store4(off, uint4(indexCount, 0u, 0u, 0u));
                    args1.Store(off + 16u, startInst);
                    if (info.y != 0u) {
                        args2.Store4(off, uint4(indexCount, 0u, 0u, 0u));
                        args2.Store(off + 16u, startInst);
                    }
                }
            }
            """;

    static final String PHASE_A_HLSL = """
            ByteAddressBuffer sectionsIn : register(t0);
            ByteAddressBuffer sections : register(t1);
            ByteAddressBuffer sectionMeta : register(t2);
            ByteAddressBuffer visibleLast : register(t3);
            RWByteAddressBuffer instancesOut : register(u0);
            RWByteAddressBuffer args : register(u1);
            RWByteAddressBuffer drawn : register(u2);
            """ + CULL_CONSTANTS + EMIT_SECTION_CLUSTERS + """
            [numthreads(64, 1, 1)]
            void main(uint3 tid : SV_DispatchThreadID) {
                if (tid.x >= counts.x) return;
                uint packed = sectionsIn.Load(tid.x * 4u);
                uint id = packed & 0xFFFFFu;
                uint was = visibleLast.Load(id * 4u);
                drawn.Store(tid.x * 4u, was);
                if (was != 0u) {
                    emitSectionClusters(id, packed >> 20u);
                }
            }
            """;

    static final String PHASE_B_HLSL = CULL_COMMON + """
            ByteAddressBuffer drawn : register(t3);
            ByteAddressBuffer sectionMeta : register(t4);
            RWByteAddressBuffer instancesOut : register(u0);
            RWByteAddressBuffer args : register(u1);
            RWByteAddressBuffer visibleNow : register(u2);
            """ + EMIT_SECTION_CLUSTERS + """
            [numthreads(64, 1, 1)]
            void main(uint3 tid : SV_DispatchThreadID) {
                if (tid.x >= counts.x) return;
                uint packed = sectionsIn.Load(tid.x * 4u);
                uint id = packed & 0xFFFFFu;
                if (!sectionVisible(id)) return;
                if ((counts.y & 0x20000000u) != 0u) {
                    emitSectionClusters(id, packed >> 20u);
                } else {
                    visibleNow.Store(id * 4u, 1u);
                    if (drawn.Load(tid.x * 4u) == 0u) {
                        emitSectionClusters(id, packed >> 20u);
                    }
                }
            }
            """;
}
