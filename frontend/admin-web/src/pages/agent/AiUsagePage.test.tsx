import { cleanup, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MENU, filterMenu } from "../../menu";
import { calls, renderPage, serve } from "../../test-utils";
import { AiUsagePage } from "./AiUsagePage";

const usage = {
  month: "2026-11",
  aiEnabled: true,
  spentUsd: 61.2,
  budgetUsd: 200,
  exhausted: false,
  roles: [
    { role: "b2b-chat", spentUsd: 50, limitUsd: 50, exhausted: true },
    { role: "cs", spentUsd: 1.2, limitUsd: null, exhausted: false },
    { role: "selector", spentUsd: 10, limitUsd: 120, exhausted: false },
  ],
};

const row = (text: string) => screen.getAllByRole("row").find((r) => within(r).queryByText(text))!;

/** 菜单里所有叶子的 key。 */
function keys(nodes: ReturnType<typeof filterMenu>): string[] {
  return nodes.flatMap((n) => (n.children ? keys(n.children) : [n.key]));
}

describe("AI 花费（变更 5-#795）", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("只读显示本月已用、总预算与各角色子预算", async () => {
    serve({ path: "/api/admin/v1/agent/ai-usage", body: usage });
    renderPage(<AiUsagePage />);
    expect(await screen.findByText("本月已用（2026-11）")).toBeTruthy();
    expect(screen.getByText("月度总预算")).toBeTruthy();
    expect(within(row("B2B 聊天接待（b2b-chat）")).getByText("已用完")).toBeTruthy();
    expect(within(row("B2B 聊天接待（b2b-chat）")).getAllByText("$50.00")).toHaveLength(2);
    expect(within(row("客服（cs）")).getByText("未单独设置（只受总预算限制）")).toBeTruthy();
    expect(within(row("选品员（selector）")).getByText("$120.00")).toBeTruthy();
    expect(within(row("选品员（selector）")).getByText("可用")).toBeTruthy();
    expect(screen.queryByRole("button")).toBeNull();
    expect(calls.every((c) => c.method === "GET")).toBe(true);
  });

  it("AI 关闭与总预算用完有说明", async () => {
    serve({ path: "/api/admin/v1/agent/ai-usage", body: { ...usage, aiEnabled: false, exhausted: true, roles: [] } });
    renderPage(<AiUsagePage />);
    expect(await screen.findByText("AI 调用未开启（开关 agent.ai），不会产生新的花费")).toBeTruthy();
    expect(screen.getByText("总预算已用完，AI 调用停用")).toBeTruthy();
    expect(screen.getByText("本月还没有 AI 花费")).toBeTruthy();
  });

  it("菜单：agent:policy 或 report:dashboard 可见，客服不可见", () => {
    expect(keys(filterMenu(MENU, new Set(["agent:policy"])))).toContain("ai-usage");
    expect(keys(filterMenu(MENU, new Set(["report:dashboard"])))).toContain("ai-usage");
    expect(keys(filterMenu(MENU, new Set(["cs:case", "agent:inbox"])))).not.toContain("ai-usage");
  });
});
