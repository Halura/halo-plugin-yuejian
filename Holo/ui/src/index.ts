// Console 插件入口：T01 只注册一个占位页面，用于确认 Console 侧的 UI 资源可被加载。
// 菜单分组与真实设置页在 T02 之后补充。
import { definePlugin } from "@halo-dev/ui-shared";

export default definePlugin({
  routes: [
    {
      parentName: "Root",
      route: {
        path: "/yuejian",
        name: "YuejianConsole",
        component: () => import("./console/YuejianConsoleView.vue"),
        meta: {
          title: "阅间",
          searchable: true,
          permissions: ["*"],
        },
      },
    },
  ],
});
