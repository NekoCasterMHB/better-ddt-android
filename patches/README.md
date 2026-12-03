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

## 两处补丁

1. `core/src/avm2/bytearray.rs`：`ByteArray.uncompress("deflate")` 先按 zlib 解，失败回退裸 deflate。
   Flash Player 实际接受 zlib 包装，弹弹堂依赖此行为（否则 `Error #2058`）。
2. `web/src/navigator.rs`：`socketProxy` 支持通配 `host="*"`，并把真实目标 host/port
   以 query 形式拼到 proxyUrl 上（游戏服 host 随区服/版本变化，无法预先枚举）。
