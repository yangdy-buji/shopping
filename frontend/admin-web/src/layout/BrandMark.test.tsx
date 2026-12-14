import { cleanup, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { renderPage, serve } from "../test-utils";
import { BrandMark } from "./BrandMark";

describe("BrandMark", () => {
  afterEach(cleanup);

  it("中国站字标 vsshop.cn，美国站与取不到会话时 vsmall.cc（cn-trial 走查 #24）", async () => {
    serve({ path: "/api/admin/v1/session", body: { staffId: "1", permissions: [], siteCountry: "CN" } });
    const { unmount } = renderPage(<BrandMark />);
    expect(await screen.findByText(".cn")).toBeTruthy();
    expect(screen.getByText("vsshop", { exact: false })).toBeTruthy();
    unmount();
    serve({ path: "/api/admin/v1/session", status: 401, body: { code: "COMMON_UNAUTHENTICATED", message: "x" } });
    renderPage(<BrandMark />);
    expect(screen.getByText(".cc")).toBeTruthy();
  });
});
