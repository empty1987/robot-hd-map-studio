import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// studio-web:只读 3D 点云/轨迹浏览器。
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
  },
});
