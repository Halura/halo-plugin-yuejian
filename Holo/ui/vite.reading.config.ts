// 前台「阅读栏目」静态资源构建入口。
// 与 Console UI 分开：不使用 bundler kit 的 ESM 插件清单，只产出可被主题页面
// <script type="module"> 引入的普通 bundle，落到 build/dist-reading，
// 由 Gradle 复制到 JAR 的 static/reading/，对外路径为
// /plugins/plugin-yuejian/assets/reading/*。
import { resolve } from "node:path";

import { defineConfig } from "vite";

export default defineConfig({
  define: {
    "process.env.NODE_ENV": JSON.stringify("production"),
  },
  build: {
    outDir: "build/dist-reading",
    emptyOutDir: true,
    target: "esnext",
    minify: true,
    lib: {
      entry: resolve(import.meta.dirname, "src/reading/main.ts"),
      formats: ["es"],
      fileName: () => "yuejian-reading.js",
    },
    rollupOptions: {
      output: {
        assetFileNames: "yuejian-reading.[ext]",
      },
    },
  },
});
