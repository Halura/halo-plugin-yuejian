// Console UI 构建入口（Halo Console / UC 共享入口）。
// 入口固定为 src/index.ts；产出 build/dist（含 ui-plugin.json），由 Gradle 复制到 JAR 的 ui/ 目录。
// 用法与默认输出目录依据官方文档 developer-guide/plugin/basics/ui/build。
import { viteConfig } from "@halo-dev/ui-plugin-bundler-kit/vite";

export default viteConfig();
