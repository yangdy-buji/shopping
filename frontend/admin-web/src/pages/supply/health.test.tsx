import { cleanup, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { renderPage, serve } from "../../test-utils";
import { HealthPage } from "./HealthPage";
import { FINANCE, session } from "./supply.test-utils";

describe("连接健康", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("显示健康、近一小时调用与失败率、推送主题；找不到接入包时显示未接入", async () => {
    serve(session(FINANCE), {
      path: "/api/admin/v1/supply/health",
      body: {
        openExceptions: 3,
        acceptedNotShipped24h: 1,
        connections: [
          { supplierId: "11", supplierCode: "ACME", connectionId: "manual-main", providerCode: "manual", status: "ACTIVE", healthStatus: "UP", declaredTopics: [], callStats: { packageCode: "supply-manual", calls: 12, failures: 3, failureRate: 0.25 } },
          { supplierId: "12", supplierCode: "CJ", connectionId: "cj-main", providerCode: "cj", status: "ACTIVE", healthStatus: "ERROR", lastError: "auth failed", declaredTopics: ["STOCK", "ORDER"], topics: { STOCK: "2026-11-19T01:00:00Z" } },
        ],
      },
    });
    renderPage(<HealthPage />);
    expect(await screen.findByText("12 / 25.0%")).toBeTruthy();
    expect(screen.getByText("未接入")).toBeTruthy();
    expect(screen.getByText("鉴权失败")).toBeTruthy();
    expect(screen.getByText("未收到")).toBeTruthy();
    expect(screen.getByText("不推送")).toBeTruthy();
  });
});
