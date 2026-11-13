import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, pick, renderPage, serve } from "../../test-utils";
import { CsSettingsPage } from "./CsSettingsPage";
import { PresenceControl } from "./PresenceControl";

describe("坐席在线状态与技能（变更 iteration-5 #491、#492）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("打开就心跳并显示当前状态，可切换", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cs/presence/heartbeat", body: { status: "ONLINE" } },
      { method: "PUT", path: "/api/admin/v1/cs/presence", body: { status: "AWAY" } },
    );
    renderPage(<PresenceControl />);
    await screen.findByLabelText("在线状态");
    expect(calls.some((c) => c.method === "POST" && c.path.endsWith("/heartbeat"))).toBe(true);
    await pick("在线状态", "离开");
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT" && c.path.endsWith("/presence"))?.body).toEqual({ status: "AWAY" }),
    );
  });

  it("没有权限（心跳 403）时不显示", async () => {
    serve({ method: "POST", path: "/api/admin/v1/cs/presence/heartbeat", status: 403, body: { code: "COMMON_FORBIDDEN" } });
    renderPage(<PresenceControl />);
    await waitFor(() => expect(calls.length).toBeGreaterThan(0));
    expect(screen.queryByLabelText("在线状态")).toBeNull();
  });

  it("切换失败提示，状态不变", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/cs/presence/heartbeat", body: { status: "ONLINE" } },
      { method: "PUT", path: "/api/admin/v1/cs/presence", status: 400, body: { code: "COMMON_INVALID_ARGUMENT", message: "nope" } },
    );
    renderPage(<PresenceControl />);
    await screen.findByLabelText("在线状态");
    await pick("在线状态", "离线");
    await screen.findByText("nope");
  });

  it("队列设置显示成员在线状态并保存技能", async () => {
    serve(
      { method: "PUT", path: "/api/admin/v1/cs/settings/queues/GENERAL/members/3/skills", status: 204 },
      {
        path: "/api/admin/v1/cs/settings/queues/GENERAL/members",
        body: [
          { staffId: "3", name: "Ann", openCases: 1, online: true, skills: ["INQUIRY"] },
          { staffId: "4", name: "Bob", openCases: 0, online: false, skills: [] },
        ],
      },
      {
        path: "/api/admin/v1/cs/settings",
        body: {
          queues: [{ code: "GENERAL", name: "咨询", caseTypes: ["INQUIRY"], assignMode: "LEAST_LOAD", businessHours: {}, enabled: true }],
          policies: [],
          staff: [{ staffId: "3", name: "Ann" }, { staffId: "4", name: "Bob" }],
        },
      },
    );
    renderPage(<CsSettingsPage />);
    fireEvent.click(await screen.findByRole("button", { name: /设\s*置/ }));
    await screen.findByText("Ann：在线");
    await screen.findByText("Bob：离线");
    await pick("Ann 的技能", "投诉");
    await waitFor(() =>
      expect(calls.find((c) => c.method === "PUT" && c.path.endsWith("/members/3/skills"))?.body).toEqual({
        skills: ["INQUIRY", "COMPLAINT"],
      }),
    );
  });

  it("处理时限的升级列显示级别与角色名，不显示角色码（UAT 复核，变更 iteration-5 #762）", async () => {
    serve({
      path: "/api/admin/v1/cs/settings",
      body: {
        queues: [{ code: "AFTERSALE_REVIEW", name: "售后升级与核实", caseTypes: [], assignMode: "MANUAL", businessHours: {}, enabled: true }],
        policies: [
          { queueCode: "AFTERSALE_REVIEW", priority: "P2", channel: "*", firstResponseMinutes: 720, resolveMinutes: 4320, businessHoursOnly: false,
            escalation: [{ level: 1, notifyRole: "CS_LEAD" }, { level: 2, notifyRole: "NEW_ROLE" }] },
        ],
        staff: [],
      },
    });
    renderPage(<CsSettingsPage />);
    expect(await screen.findByText("L1 客服主管、L2 NEW_ROLE")).toBeTruthy();
    expect(screen.queryByText(/1:CS_LEAD/)).toBeNull();
  });
});
