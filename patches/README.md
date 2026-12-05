# Ruffle 补丁（BetterDDT）

本项目使用**打过补丁**的 Ruffle 0.8.0（`app-android/assets/ruffle/` 内是编译产物）。
`third_party/ruffle-src/` 不入库，重新编译时按下述步骤还原：

```bat
git clone --depth 1 --branch v0.8.0 https://github.com/ruffle-rs/ruffle.git third_party/ruffle-src
cd third_party/ruffle-src
git apply ..\..\patches\ruffle-betterddt.patch
```
然后构建（需要 Rust + wasm-bindgen 0.2.127 + Node + mingw 的 dlltool）：

```bat
rustup target add wasm32-unknown-unknown
cargo install wasm-bindgen-cli --version 0.2.127
cd web && npm install
cd packages/core && node tools/build_wasm.ts
cd ../selfhosted && npm run build
```
产物 `web/packages/selfhosted/dist/{ruffle.js,*.wasm}` 复制到 `app-android/assets/ruffle/`。

## 补丁内容

1. `core/src/avm2/bytearray.rs`：`ByteArray.uncompress("deflate")` 先按 zlib 解，失败回退裸 deflate。
   Flash Player 实际接受 zlib 包装，弹弹堂依赖此行为（否则 `Error #2058`）。
2. `web/src/navigator.rs`：`socketProxy` 支持通配 `host="*"`，并把真实目标 host/port
   以 query 形式拼到 proxyUrl 上（游戏服 host 随区服/版本变化，无法预先枚举）。
3. 音频：`NetStream.close()` 的真正实现（`streams.rs` / `loader.rs` / `NetStream.as` /
   `net_stream.rs`）与 `load_generation` 校验，避免同一条 NetStream 连续 play 时旧缓冲
   污染新流；另有 `sound_object.rs`、`audio/mixer.rs` 的相关修复。
4. 渲染：`BitmapData.draw(..., "alpha")` 的离屏混合修正。Flash 的 Alpha 混合会作用于
   源绘制覆盖的整块区域，源里全透明的像素会把目标清成透明；Ruffle 原来在 `src.a == 0`
   时 `discard`（保留目标），导致弹弹堂炸地形时洞口残留灰色块并永久烘焙进地形位图。
   现在 `render_offscreen` 把本次绘制的 dirty bounds 作为 `blend_clip` 传入
   `Surface::draw_commands`，对 Alpha 使用新增的 `ComplexBlend::AlphaClear`
   （`shaders/blend/alpha_clear.wgsl`，不做 discard）并把混合 pass scissor 到该区域；
   Erase 同样加 scissor（语义不变，省填充率）。舞台层渲染没有已知 bounds，行为保持原样。
