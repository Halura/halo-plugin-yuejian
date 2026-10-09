// 前台阅读栏目入口（T01 骨架）。
// 只做最小挂载，不请求任何接口、不读取任何凭据；样式限定在 .yuejian-root 作用域内。
import { createApp, h } from "vue";

import "./reading.css";

export const ROOT_CLASS = "yuejian-root";

export function mountReadingApp(selector = "[data-yuejian-root]"): number {
  const targets = document.querySelectorAll<HTMLElement>(selector);
  targets.forEach((element) => {
    element.classList.add(ROOT_CLASS);
    createApp({
      render: () =>
        h("section", { class: "yuejian-reading" }, [
          h("h1", { class: "yuejian-reading__title" }, "阅间"),
          h("p", { class: "yuejian-reading__hint" }, "T01 骨架：阅读栏目静态资源已加载。"),
        ]),
    }).mount(element);
  });
  return targets.length;
}

if (typeof window !== "undefined") {
  if (document.readyState === "loading") {
    window.addEventListener("DOMContentLoaded", () => mountReadingApp());
  } else {
    mountReadingApp();
  }
}
