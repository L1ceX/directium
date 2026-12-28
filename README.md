# Directium

Directium replaces Minecraft's OpenGL renderer with a native Direct3D 11 one. It is a client-side Fabric mod for Minecraft 1.21.11 on Windows.

This is an alpha. It is playable, but expect bugs, and read [Known issues](#known-issues) before you put it in your main instance.

## What it is

Minecraft 1.21.11 draws through an internal device interface (`GpuDevice`). Directium implements that interface on top of Direct3D 11 and then replaces the expensive parts, mostly terrain, with its own renderer. It does not translate OpenGL calls for the game: vanilla rendering goes straight to D3D11. The only OpenGL emulation is a small shim for mods that call GL directly.

There is no custom DLL. D3D11 and DXGI are called from Java through LWJGL's FFI.

## How it works

**Terrain**
- Chunk geometry sits in large persistent buffers and is drawn in large indirect batches instead of a call per section.
- Vertices are packed into 16 bytes and split by face direction, so faces that look away from the camera are skipped before the vertex shader.
- Opaque terrain goes through a visibility buffer: first the geometry pass, then one shading pass per visible pixel. Overdraw costs very little.
- Distant terrain inside the render distance can switch to simplified textured geometry. By default this happens only at a render distance of 24 chunks or more. It can also be forced on or off.
- Section visibility has its own occlusion graph. Hi-Z culling on the GPU is available as an option and is off by default.

**Everything else**
- Entities and block entities are instanced.
- Particles are written straight into GPU buffers.
- Animated textures are updated only when they are on screen.

**Shaders**
- Game shaders are compiled GLSL to SPIR-V (shaderc), then HLSL (SPIRV-Cross), then DXBC (D3DCompile). The result is cached in `dx11mod-shadercache`, so the first launch is slower than the next ones.

**Presentation**
- The swap chain mode is chosen per GPU. NVIDIA and AMD cards use the blit model, because the flip model capped the frame rate on our test cards. You can change it in the settings.

## Requirements

- Windows 10 or 11, 64-bit
- A GPU with Direct3D feature level 11_0. Our oldest test card is a GTX 560 Ti from 2011
- Minecraft 1.21.11, Fabric Loader 0.16 or newer, Java 21
- Fabric API is optional

If a D3D11 device cannot be created, or a renderer mod such as Sodium is installed, Directium steps aside and the game runs on OpenGL.

## Performance

![Sodium and Directium in the same place](docs/comparison.jpg)

The same spot in a savanna village with Sodium and with Directium: 176 against 637 FPS. GTX 560 Ti, i5-3330, 1284x749, render distance 16, standing still, F3 open, distant terrain simplification off. This is an old card with an old driver. On newer cards the gap is smaller, see the table.

The benchmark is a scripted flight at render distance 16: 45 seconds of circling over loaded terrain, then 45 seconds of fast flight into new chunks. Same world, same settings, distant terrain simplification off, fullscreen. RX 580: the average of two runs per mod. RTX 3050: one run per mod. GTX 560 Ti: the average of three runs with Sodium and four with Directium. There is no fast flight result for the GTX 560 Ti: the processor in that PC (i5-3330) cannot generate new chunks fast enough, so there was nothing to draw.

| Graphics card | Scene | Sodium, average FPS | Directium, average FPS | Sodium, 1% low | Directium, 1% low |
|---|---|---|---|---|---|
| GTX 560 Ti 1 GB | Circling over loaded terrain | 178 | **357** | 84 | **109** |
| RX 580 2048SP | Circling over loaded terrain | 580 | **996** | 289 | **338** |
| RX 580 2048SP | Fast flight into new chunks | **1231** | 1184 | **494** | 368 |
| RTX 3050 | Circling over loaded terrain | 464 | **934** | 183 | **277** |
| RTX 3050 | Fast flight into new chunks | 326 | **636** | 108 | **140** |

The gain is largest when a lot of terrain is already loaded. In fast flight into new chunks Directium is almost twice as fast on the RTX 3050. On the RX 580 it draws more of the world, so its FPS is slightly lower. In return you see almost twice as far: the ground is ready 9.6 chunks ahead, with Sodium 5.5. That is the second half of the flight at render distance 16, with the same check for both mods.

## Compatibility

630 mods were test-launched with Directium. The full list with a status for each one is in [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md).

In short: most content, interface and utility mods work. Mods that replace the renderer (Sodium, Iris and their add-ons) cannot run together with it, and Iris shader packs do not load. Distant Horizons is not supported.

## Known issues

- On an RX 580 the picture has been seen to freeze while the game keeps running. `Ctrl + Shift + Win + B` restarts the graphics driver and brings it back. We do not know the cause yet.
- Some mods that call OpenGL directly crash on launch. They are marked in the compatibility list.
- Very fast flight can show missing chunks for a moment.

## Configuration

Use the Video Settings screen in the game. It writes `config/dx11mod.properties`. Any key there can also be passed as a JVM argument: `-Ddx11mod.<key>=<value>`.

| Key | Meaning |
|---|---|
| `enabled=false` | Start on OpenGL without removing the mod |
| `flipModel=true` or `false` | Force the flip or the blit swap chain |
| `hiz=true` | Hi-Z occlusion culling on the GPU |
| `lodChunks=0` or `-2` | Distant terrain simplification off or on. The default `-1` is Auto |
| `logFps=true` | Write FPS and 1% low to `latest.log` every few seconds |

## Building

```
gradlew.bat build
```

JDK 21 is required. The jar appears in `build/libs`.

## Reporting bugs

Open an issue with:
- your graphics card and driver version
- `logs/latest.log`, and the crash report if there is one
- your mod list
- a screenshot if something looks wrong
- whether it also happens with `enabled=false`

Reports from cards we do not own help the most, Intel and recent AMD ones in particular.

## Plans

- Fewer stutters and better 1% lows
- More mods from the compatibility list, and full Fabric Rendering API support
- Our own shader packs as a separate add-on, written for this renderer: one with rich lighting, one close to vanilla
- Newer Minecraft versions, step by step up to the latest one
- Other mod loaders besides Fabric

No dates. Stability comes first.

## License

Copyright (c) 2026 Directium Team. Directium is licensed under the GNU Lesser General Public License, version 3 (LGPL-3.0-only), see [COPYING.LESSER](COPYING.LESSER) and [COPYING](COPYING). The jar bundles LWJGL bindings (BSD 3-Clause) for shaderc and SPIRV-Cross (both Apache 2.0).

Not affiliated with Mojang or Microsoft.
