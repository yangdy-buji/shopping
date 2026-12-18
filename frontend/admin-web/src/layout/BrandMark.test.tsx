import { cleanup, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { renderPage, serve } from "../test-utils";
import { BrandMark } from "./BrandMark";

describe("BrandMark", () => {
  afterEach(cleanup);

  it("字标与标签页标题取站点品牌（后台验收 2026-12-18 D1）", async () => {
    serve(
      { path: "/api/admin/v1/session", body: { staffId: "1", permissions: [] } },
      { path: "/api/admin/v1/auth/config", body: { mode: "LOCAL", breakGlass: false, brandName: "VS Goods", brandWordmark: "vsgoods.com" } },
    );
    renderPage(<BrandMark />);
    expect(await screen.findByText(".com")).toBeTruthy();
    expect(screen.getByText("vsgoods", { exact: false })).toBeTruthy();
    await waitFor(() => expect(document.title).toBe("VS Goods · 管理后台"));
  });

  it("取不到站点品牌时：中国站 vsshop.cn，美国站与取不到会话时 vsgoods.com（cn-trial 走查 #24）", async () => {
    serve({ path: "/api/admin/v1/session", body: { staffId: "1", permissions: [], siteCountry: "CN" } });
    const { unmount } = renderPage(<BrandMark />);
    expect(await screen.findByText(".cn")).toBeTruthy();
    expect(screen.getByText("vsshop", { exact: false })).toBeTruthy();
    unmount();
    serve({ path: "/api/admin/v1/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } });
    renderPage(<BrandMark />);
    expect(screen.getByText(".com")).toBeTruthy();
  });
});
