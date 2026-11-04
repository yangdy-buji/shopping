import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { ApiKeysPage } from "./ApiKeysPage";

const keys = [
  { keyId: "11", name: "Claude agent", prefix: "yy_live_abcd1234", scopes: ["listing:read", "listing:write"], status: "ACTIVE", lastUsedAt: "2026-11-13T01:00:00Z", idle: true },
  { keyId: "12", name: "Old", prefix: "yy_live_zzzz0000", scopes: ["listing:read"], status: "REVOKED", expiresAt: "2026-12-01T00:00:00Z" },
];

describe("发品协议 API Key", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("列表与签发：明文只显示一次", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/system/open-api-keys", status: 201, body: { keyId: "13", prefix: "yy_live_new00001", plaintextKey: "fake-key-shown-once" } },
      { path: "/api/admin/v1/system/open-api-keys", body: keys },
    );
    renderPage(<ApiKeysPage />);
    expect(await screen.findByText("yy_live_abcd1234")).toBeTruthy();
    expect(screen.getByText("已吊销")).toBeTruthy();
    expect(screen.getAllByText("长期未使用")).toHaveLength(1);
    expect(screen.getByText("不过期")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "签发 API Key" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(within(dialog).getByLabelText("名称"), { target: { value: "Agent 2" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /签\s*发/ }));
    expect(await screen.findByText("fake-key-shown-once")).toBeTruthy();
    expect(calls.find((c) => c.method === "POST")!.body).toEqual({ name: "Agent 2", scopes: ["listing:read", "listing:write"] });
  });

  it("轮换与吊销需确认", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/system/open-api-keys/11/rotate", body: { keyId: "14", prefix: "yy_live_rot00001", plaintextKey: "fake-rotated-key" } },
      { method: "POST", path: "/api/admin/v1/system/open-api-keys/11/revoke", status: 204 },
      { path: "/api/admin/v1/system/open-api-keys", body: keys },
    );
    renderPage(<ApiKeysPage />);
    fireEvent.click(await screen.findByRole("button", { name: /轮\s*换/ }));
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    expect(await screen.findByText("fake-rotated-key")).toBeTruthy();
    expect(calls.find((c) => c.path.endsWith("/rotate"))!.body).toEqual({ overlapHours: 24 });
    const issuedModal = screen.getByText("API Key 已签发").closest(".ant-modal") as HTMLElement;
    fireEvent.click(within(issuedModal).getByRole("button", { name: /确\s*定|OK/ }));

    fireEvent.click(screen.getByRole("button", { name: /吊\s*销/ }));
    const confirms = await screen.findAllByRole("button", { name: /确\s*定|OK/ });
    fireEvent.click(confirms[confirms.length - 1]);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/revoke"))).toBe(true));
  });
});
