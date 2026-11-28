import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import dayjs from "dayjs";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { CsSettingsPage, hoursToRows, rowsToEscalation, rowsToHours } from "./CsSettingsPage";

/** 队列服务时间与升级配置改为结构化表单（变更 5-#798）：前端组装回原 JSON 结构，接口不变。 */
describe("队列与时限：结构化表单", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("服务时间行 ↔ {渠道: {zone, open, close}} 往返不变", () => {
    const raw = { CHAT: { zone: "America/New_York", open: "08:00", close: "20:00" } };
    expect(rowsToHours(hoursToRows(raw))).toEqual(raw);
    expect(rowsToHours([{ channel: "EMAIL", zone: "UTC", range: [dayjs("2026-01-01T09:15"), dayjs("2026-01-01T17:45")] }, { channel: "CHAT" }])).toEqual({
      EMAIL: { zone: "UTC", open: "09:15", close: "17:45" },
    });
    expect(rowsToHours(hoursToRows({}))).toEqual({});
  });

  it("升级行去掉不完整的并按级别排序", () => {
    expect(rowsToEscalation([{ level: 2, notifyRole: "CS_MANAGER" }, { level: 1, notifyRole: "CS_LEAD" }, { level: 3 }])).toEqual([
      { level: 1, notifyRole: "CS_LEAD" },
      { level: 2, notifyRole: "CS_MANAGER" },
    ]);
  });

  it("队列设置不改服务时间时原样提交；时限修改保留升级配置", async () => {
    const hours = { CHAT: { zone: "America/New_York", open: "08:00", close: "20:00" } };
    serve(
      { method: "PUT", path: "/api/admin/v1/cs/settings/queues/GENERAL/members", status: 204 },
      { method: "PUT", path: "/api/admin/v1/cs/settings/queues/GENERAL", status: 204 },
      { method: "POST", path: "/api/admin/v1/cs/settings/policies", status: 204 },
      { path: "/api/admin/v1/cs/settings/queues/GENERAL/members", body: [] },
      {
        path: "/api/admin/v1/cs/settings",
        body: {
          queues: [{ code: "GENERAL", name: "咨询", caseTypes: ["INQUIRY"], assignMode: "MANUAL", businessHours: hours, enabled: true }],
          policies: [
            {
              queueCode: "GENERAL",
              priority: "P1",
              channel: "*",
              firstResponseMinutes: 60,
              resolveMinutes: 1440,
              businessHoursOnly: false,
              escalation: [{ level: 1, notifyRole: "CS_LEAD" }, { level: 2, notifyRole: "CS_MANAGER" }],
            },
          ],
          staff: [],
        },
      },
    );
    renderPage(<CsSettingsPage />);
    fireEvent.click(await screen.findByRole("button", { name: /设\s*置/ }));
    let dialog = await lastDialog();
    expect(within(dialog).queryByRole("textbox", { name: "服务时间" })).toBeNull();
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT" && c.path.endsWith("/queues/GENERAL"))?.body).toMatchObject({ businessHours: hours }),
    );

    fireEvent.click(screen.getByRole("tab", { name: "处理时限" }));
    expect(screen.getAllByText("咨询", { selector: "td" }).length).toBe(2); // 队列名称列 + 时限的队列列显示名称
    fireEvent.click(await screen.findByRole("button", { name: /修\s*改/ }));
    dialog = await lastDialog();
    expect(within(dialog).getByLabelText("通知角色 2")).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: /删除升级 2/ }));
    fireEvent.click(within(dialog).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.path.endsWith("/policies"))?.body).toMatchObject({
        firstResponseMinutes: 60,
        resolveMinutes: 1440,
        escalation: [{ level: 1, notifyRole: "CS_LEAD" }],
      }),
    );
  });
});
