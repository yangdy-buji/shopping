import { cleanup, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { useStaffSession } from "./session";
import { renderPage, serve } from "./test-utils";
import { formatSiteTime, useSiteTime } from "./site";
import { businessZoneOf, currentBusinessZone, DEFAULT_BUSINESS_ZONE, setCurrentBusinessZone } from "./siteTime";

/** 时间显示统一按站点业务日时区（外部 review 2026-12-19）：与运行环境（员工浏览器）的时区无关。 */
describe("formatSiteTime", () => {
  afterEach(() => setCurrentBusinessZone());

  it("美国站（America/Los_Angeles）：UTC 凌晨落在前一天，含夏令时", () => {
    // 冬令时 UTC-8：UTC 12-19 03:05 是洛杉矶 12-18 19:05
    expect(formatSiteTime("2026-12-19T03:05:09Z", "America/Los_Angeles")).toBe("2026/12/18 19:05:09");
    expect(formatSiteTime("2026-12-19T03:05:09Z", "America/Los_Angeles", "date")).toBe("2026/12/18");
    expect(formatSiteTime("2026-12-19T03:05:09Z", "America/Los_Angeles", "time")).toBe("19:05:09");
    // 夏令时 UTC-7
    expect(formatSiteTime("2026-07-01T06:59:59Z", "America/Los_Angeles")).toBe("2026/6/30 23:59:59");
  });

  it("中国站（Asia/Shanghai）：UTC 傍晚落在后一天", () => {
    // UTC+8：UTC 12-18 16:30 是上海 12-19 00:30
    expect(formatSiteTime("2026-12-18T16:30:00Z", "Asia/Shanghai")).toBe("2026/12/19 00:30:00");
    expect(formatSiteTime("2026-12-18T16:30:00Z", "Asia/Shanghai", "date")).toBe("2026/12/19");
    expect(formatSiteTime("2026-12-18T16:30:00Z", "Asia/Shanghai", "time")).toBe("00:30:00");
  });

  it("不传时区用当前站点业务日时区：缺省美国站，会话取到后按会话", () => {
    expect(currentBusinessZone()).toBe(DEFAULT_BUSINESS_ZONE);
    expect(formatSiteTime("2026-12-18T16:30:00Z")).toBe("2026/12/18 08:30:00");
    setCurrentBusinessZone(businessZoneOf({ siteCountry: "CN" }));
    expect(formatSiteTime("2026-12-18T16:30:00Z")).toBe("2026/12/19 00:30:00");
    expect(formatSiteTime("2026-12-18T16:30:00Z", undefined, "date")).toBe("2026/12/19");
  });

  it("接受 Date 与毫秒数；不是合法时间的原样返回、不抛错", () => {
    const at = new Date("2026-12-18T16:30:00Z");
    expect(formatSiteTime(at, "Asia/Shanghai")).toBe("2026/12/19 00:30:00");
    expect(formatSiteTime(at.getTime(), "Asia/Shanghai")).toBe("2026/12/19 00:30:00");
    expect(formatSiteTime("not-a-time", "Asia/Shanghai")).toBe("not-a-time");
  });

  it("会话 → 时区：优先 siteBusinessZone，其次按站点国家，都没有按美国站", () => {
    expect(businessZoneOf({ siteBusinessZone: "America/New_York", siteCountry: "CN" })).toBe("America/New_York");
    expect(businessZoneOf({ siteCountry: "CN" })).toBe("Asia/Shanghai");
    expect(businessZoneOf({ siteCountry: "US" })).toBe("America/Los_Angeles");
    expect(businessZoneOf(undefined)).toBe("America/Los_Angeles");
  });

  it("会话取到后：useSiteTime 与不传时区的 formatSiteTime 都按会话的站点时区（中国站）", async () => {
    serve({ path: "/api/admin/v1/session", body: { staffId: "1", permissions: [], siteCountry: "CN", siteBusinessZone: "Asia/Shanghai" } });
    function Probe() {
      const session = useStaffSession();
      const time = useSiteTime();
      if (!session.data) return null;
      return (
        <p>
          {time("2026-12-18T16:30:00Z")} | {time("2026-12-18T16:30:00Z", "date")} | {formatSiteTime("2026-12-18T16:30:00Z")}
        </p>
      );
    }
    renderPage(<Probe />);
    expect(await screen.findByText("2026/12/19 00:30:00 | 2026/12/19 | 2026/12/19 00:30:00")).toBeTruthy();
    cleanup();
    vi.unstubAllGlobals();
  });
});
