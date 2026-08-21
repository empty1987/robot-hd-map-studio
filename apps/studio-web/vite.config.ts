import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// studio-web:只读 3D 点云/轨迹浏览器。
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
  },
  // @pnext/three-loader 把 three 声明为 peerDependency,但 Vite 的依赖预打包
  // 默认按各自的 import 语句分别打包,如果不强制去重,会产生两份独立的 three.js
  // 实例(浏览器控制台可见 "WARNING: Multiple instances of Three.js being
  // imported.")。两份实例的类(BufferGeometry/Material 等)互不相等,库内部
  // instanceof 检查失效,表现为 draw call/顶点数/uniform 全部正常但画面
  // 什么都不渲染(2026-08-20 用真实千万级点云实测复现并定位到此)。
  resolve: {
    dedupe: ["three"],
  },
});
