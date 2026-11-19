import { describe, expect, it } from "vitest";
import { posthogConfig } from "@/lib/site";
import { shouldLoadPosthog } from "./posthog-loader";

const CONFIG = { host: "http://localhost:12115", key: "phc_mock_project_key" };

describe("PostHog 加载条件（平台 SPI K2）", () => {
  it("未同意、结算页、支付页、私有令牌路由、未配置都不加载", () => {
    expect(shouldLoadPosthog(CONFIG, false, "/")).toBe(false);
    expect(shouldLoadPosthog(CONFIG, true, "/checkout")).toBe(false);
    expect(shouldLoadPosthog(CONFIG, true, "/checkout/confirm")).toBe(false);
    expect(shouldLoadPosthog(CONFIG, true, "/pay")).toBe(false);
    expect(shouldLoadPosthog(CONFIG, true, "/pay/P123")).toBe(false);
    expect(shouldLoadPosthog(CONFIG, true, "/delay-response")).toBe(false);
    expect(shouldLoadPosthog(CONFIG, true, "/reviews/opt-out")).toBe(false);
    expect(shouldLoadPosthog(undefined, true, "/")).toBe(false);
  });

  it("已同意且配置存在时加载", () => {
    expect(shouldLoadPosthog(CONFIG, true, "/")).toBe(true);
    expect(shouldLoadPosthog(CONFIG, true, "/p/mug-1")).toBe(true);
  });

  it("配置只接受 http(s) 源与合法 key", () => {
    expect(posthogConfig("https://us.i.posthog.com/", "phc_abc12345")).toEqual({ host: "https://us.i.posthog.com", key: "phc_abc12345" });
    expect(posthogConfig("javascript:alert(1)", "phc_abc12345")).toBeUndefined();
    expect(posthogConfig("https://us.i.posthog.com", "")).toBeUndefined();
    expect(posthogConfig(null, "phc_abc12345")).toBeUndefined();
    expect(posthogConfig("https://u:p@evil.example", "phc_abc12345")).toBeUndefined();
  });
});
