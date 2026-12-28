# Changelog

## 0.1.0 (alpha)

First public build, for Minecraft 1.21.11 on Fabric.

- Direct3D 11 renderer in place of OpenGL
- Own terrain renderer: chunk geometry lives in video memory and is drawn in large batches
- Instanced entities and direct particle streaming
- Optional simplified distant terrain, automatic from a render distance of 24 chunks
- New Video Settings screen with search and a performance hint for each option
- Automatic fallback to OpenGL when Direct3D 11 is not available or another renderer mod is installed
