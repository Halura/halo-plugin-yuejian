/**
 * B08 验证一：发布交互、If-Match 版本号与同步作业状态测试
 *
 * 【测试范围】
 * 1. planPublish 发布动作决策：首次发布 (create) vs 已有记录条件更新 (update with expectedRevision)。
 * 2. buildPublicationIndex 发布索引：按 kind:sourceRef 建立复合索引，同键以较大 revision 优先。
 * 3. publicationErrorHint 与 publicationStatusLabel 契约错误与状态的中文文案映射。
 * 4. formatIfMatch 版本号规范化：十进制加双引号，非十进制提前抛出 VALIDATION_FAILED。
 * 5. describeSync 与 isTerminalSyncState 同步作业进度解析与终态判定。
 *
 * 【反作弊与诚实边界说明】
 * - 本测试证明了：
 *   a) 前端在发起发布/更新请求前，能够准确基于本地已知出版物索引决策出请求动词与 If-Match revision，
 *      防止对已有出版物再次触发 409 的首次发布调用；
 *   b) formatIfMatch 在前端即可拦截非法 revision 格式，避免向服务端发送非法 HTTP If-Match 头；
 *   c) 同步状态机对 SUCCEEDED/PARTIAL/FAILED 等终态的判定逻辑与快照格式化正确。
 * - 本测试不能证明：
 *   a) 真实的微信读书凭据同步流程；
 *   b) 真实 Halo 站点数据库中 Publication 记录的并发条件更新与撤回物理状态。
 */

import { describe, expect, it } from "vitest";
import type { PublicationOwnerItem } from "../src/shared/contract";
import { formatIfMatch } from "../src/shared/api";
import { isYuejianApiError, YuejianApiError } from "../src/shared/http";
import {
  buildPublicationIndex,
  planPublish,
  publicationErrorHint,
  publicationKey,
  publicationStatusLabel,
} from "../src/reading/features/publication";
import {
  describeSync,
  isTerminalSyncState,
  syncStateLabel,
} from "../src/reading/features/sync-run";

const mockOwnerItem = (over: Partial<PublicationOwnerItem> = {}): PublicationOwnerItem => ({
  publicationId: "pub-001",
  revision: "3",
  kind: "ANNOTATION",
  status: "PUBLISHED",
  sourceRef: "ann-123",
  ...over,
});

describe("planPublish 发布计划动作决策", () => {
  it("无既有记录 → 决策为 create（首次发布）", () => {
    expect(planPublish(undefined)).toEqual({ action: "create" });
  });

  it("已有 PUBLISHED 记录 → 决策为 update 并携带期望版本号", () => {
    const item = mockOwnerItem({ revision: "5", publicationId: "pub-10" });
    expect(planPublish(item)).toEqual({
      action: "update",
      publicationId: "pub-10",
      expectedRevision: "5",
    });
  });

  it("已有 WITHDRAWN（已撤回）记录 → 仍决策为 update，防止重复创建 409", () => {
    const item = mockOwnerItem({ status: "WITHDRAWN", revision: "8", publicationId: "pub-withdrawn" });
    expect(planPublish(item)).toEqual({
      action: "update",
      publicationId: "pub-withdrawn",
      expectedRevision: "8",
    });
  });

  it("已有 SUSPENDED（已挂起）记录 → 决策为 update", () => {
    const item = mockOwnerItem({ status: "SUSPENDED", revision: "2" });
    expect(planPublish(item).action).toBe("update");
  });
});

describe("buildPublicationIndex 索引构建与去重", () => {
  it("同 kind:sourceRef 存在多版本记录时，以较大版本号覆盖", () => {
    const index = buildPublicationIndex([
      mockOwnerItem({ sourceRef: "ref-1", revision: "2", publicationId: "p-v2" }),
      mockOwnerItem({ sourceRef: "ref-1", revision: "10", publicationId: "p-v10" }),
      mockOwnerItem({ sourceRef: "ref-1", revision: "7", publicationId: "p-v7" }),
      mockOwnerItem({ kind: "BOOK", sourceRef: "book-1", revision: "1", publicationId: "p-book" }),
    ]);

    const key = publicationKey("ANNOTATION", "ref-1");
    expect(index.get(key)?.publicationId).toBe("p-v10");
    expect(index.get(key)?.revision).toBe("10");

    const bookKey = publicationKey("BOOK", "book-1");
    expect(index.get(bookKey)?.publicationId).toBe("p-book");

    expect(index.get(publicationKey("STATS", "ref-1"))).toBeUndefined();
  });
});

describe("publicationStatusLabel 与 publicationErrorHint 中文映射", () => {
  it("状态码文案", () => {
    expect(publicationStatusLabel("PUBLISHED")).toBe("已发布");
    expect(publicationStatusLabel("WITHDRAWN")).toBe("已撤回");
    expect(publicationStatusLabel("SUSPENDED")).toBe("已挂起");
  });

  it("PUBLICATION_BLOCKED 给出清晰引导文案（先发布所属书籍）", () => {
    const hint = publicationErrorHint("PUBLICATION_BLOCKED");
    expect(hint).toContain("先发布它所属的书籍");
  });

  it("未收录的错误码返回空字符串", () => {
    expect(publicationErrorHint("OTHER_ERROR")).toBe("");
  });
});

describe("formatIfMatch ETag 格式校验", () => {
  it("裸十进制数字自动添加双引号", () => {
    expect(formatIfMatch("42")).toBe('"42"');
  });

  it("已带双引号的十进制数字保持不变", () => {
    expect(formatIfMatch('"42"')).toBe('"42"');
  });

  it("非十进制数字提前抛出 VALIDATION_FAILED（前端防御，不发无效请求）", () => {
    expect(() => formatIfMatch("v42")).toThrowError();
    try {
      formatIfMatch("v42");
    } catch (e) {
      expect(isYuejianApiError(e)).toBe(true);
      expect((e as YuejianApiError).code).toBe("VALIDATION_FAILED");
    }

    expect(() => formatIfMatch("")).toThrowError();
    expect(() => formatIfMatch("12.34")).toThrowError();
    expect(() => formatIfMatch('"abc"')).toThrowError();
  });
});

describe("describeSync 与 isTerminalSyncState 同步状态解析", () => {
  it("终态判断：SUCCEEDED / PARTIAL / FAILED 为终态，RUNNING / QUEUED 为进行中", () => {
    expect(isTerminalSyncState("SUCCEEDED")).toBe(true);
    expect(isTerminalSyncState("PARTIAL")).toBe(true);
    expect(isTerminalSyncState("FAILED")).toBe(true);
    expect(isTerminalSyncState("RUNNING")).toBe(false);
    expect(isTerminalSyncState("QUEUED")).toBe(false);
  });

  it("同步状态中文文案", () => {
    expect(syncStateLabel("SUCCEEDED")).toBe("成功");
    expect(syncStateLabel("PARTIAL")).toBe("部分成功");
    expect(syncStateLabel("FAILED")).toBe("失败");
    expect(syncStateLabel("RUNNING")).toBe("运行中");
    expect(syncStateLabel("QUEUED")).toBe("排队中");
    expect(syncStateLabel("INTERRUPTED")).toBe("已中断");
  });

  it("describeSync 结构化格式化", () => {
    const desc = describeSync({
      state: "PARTIAL",
      components: [
        { name: "BOOK_SHELF", state: "SUCCEEDED", itemCount: 12 },
        { name: "NOTE", state: "FAILED" },
      ],
    });
    expect(desc).toBe("部分成功 · BOOK_SHELF: 成功（12 项） · NOTE: 失败");
  });
});
