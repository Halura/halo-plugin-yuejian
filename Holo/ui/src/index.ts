// Console 插件入口：注册微信读书凭据页与私人笔记编辑页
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
    {
      parentName: "Root",
      route: {
        path: "/yuejian/notes",
        name: "YuejianConsoleNotes",
        component: () => import("./console/PrivateNoteEditor.vue"),
        meta: {
          title: "阅间私人笔记",
          searchable: true,
          permissions: ["*"],
        },
      },
    },
  ],
});
