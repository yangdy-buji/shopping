import { describe, expect, it } from "vitest";
import { dateText } from "./cs";
import { formatPolicyDate } from "./policy-template";
import { formatSaleEnds } from "./product";
import { reviewDate } from "./reviews";
import { SITE_BUSINESS_ZONE } from "./site";

/** 日期按站点业务日时区（变更 iteration-5 #919）：缺省本镜像站点的时区，传中国站时区时按上海算，不写死洛杉矶。 */
describe("站点业务日时区", () => {
  const at = "2026-12-11T20:00:00Z"; // 洛杉矶 12 月 11 日、上海 12 月 12 日

  it("缺省为本镜像站点的时区（美国站洛杉矶）", () => {
    expect(SITE_BUSINESS_ZONE).toBe("America/Los_Angeles");
    expect(reviewDate(at, "en-US")).toBe("Dec 11, 2026");
    expect(formatPolicyDate(at)).toBe("December 11, 2026");
  });

  it("传中国站时区时按上海的日期显示", () => {
    expect(reviewDate(at, "en-US", "Asia/Shanghai")).toBe("Dec 12, 2026");
    expect(formatPolicyDate(at, "Asia/Shanghai")).toBe("December 12, 2026");
    expect(formatSaleEnds(at, "en-US", "Asia/Shanghai")).toContain("Dec 12");
    expect(dateText(at, "en-US", "Asia/Shanghai")).toContain("12/12/2026");
  });
});
