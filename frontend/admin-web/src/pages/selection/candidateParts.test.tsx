import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { AiReport, parse, toContent, toForm } from "./candidateParts";
import type { ListingPreview } from "./selectionApi";

const preview = (over: Partial<ListingPreview> = {}): ListingPreview => ({
  content: {
    title: "Desk",
    features: ["Sturdy"],
    description: "A desk",
    imageUrls: ["https://img/b.jpg"],
    categoryId: "1203",
    brand: null,
    attributes: { color: "black" },
    complianceConfirmed: true,
  },
  sourceImages: ["https://img/a.jpg", "https://img/b.jpg"],
  price: { amount: "49.99", currency: "USD" },
  stockCap: 20,
  maxStockCap: 50,
  ...over,
});

afterEach(cleanup);

describe("候选详情部件", () => {
  it("toForm：品牌缺省 Generic、价格转数字、空卖点给一个空行", () => {
    const f = toForm(preview({ content: { ...preview().content, features: [] }, price: null }));
    expect(f.brand).toBe("Generic");
    expect(f.price).toBeNull();
    expect(f.features).toEqual([""]);
    expect(toForm(preview()).price).toBe(49.99);
  });

  it("toContent：图片按货源顺序、去空卖点、无合规项时不带确认", () => {
    const p = preview();
    const c = toContent(
      { ...toForm(p), imageUrls: ["https://img/b.jpg", "https://img/a.jpg"], features: [" x ", ""], brand: " ", categoryId: " " },
      p,
    );
    expect(c.imageUrls).toEqual(["https://img/a.jpg", "https://img/b.jpg"]);
    expect(c.features).toEqual(["x"]);
    expect(c.brand).toBe("Generic");
    expect(c.categoryId).toBeNull();
    expect(c.complianceConfirmed).toBe(false);
    expect(toContent(toForm(p), { ...p, complianceFlags: ["PROP65"] }).complianceConfirmed).toBe(true);
  });

  it("parse：空、非法、非对象与对象", () => {
    expect(parse(null)).toBeNull();
    expect(parse("{")).toBe("invalid");
    expect(parse("1")).toBe("invalid");
    expect(parse('{"a":1}')).toEqual({ a: 1 });
  });

  it("AiReport：未生成、无法解析与完整报告", () => {
    render(<AiReport json={null} />);
    expect(screen.getByText("AI 报告未生成")).toBeTruthy();
    cleanup();
    render(<AiReport json="not json" />);
    expect(screen.getByText("not json")).toBeTruthy();
    cleanup();
    render(
      <AiReport
        json={JSON.stringify({
          outlook: "STRONG",
          outlookSummary: "Good outlook",
          recommendation: { action: "LIST", reason: "demand" },
          price: { low: "10", high: "20", recommended: "15", rationale: "market" },
          trend: { stage: "RISING", seasonality: "Q4" },
          expectation: { sales30dLow: 5, sales30dHigh: 9 },
          risks: [{ type: "IP", severity: "HIGH", description: "brand" }],
          citations: [{ url: "https://example.com/x", excerpt: "quote" }, { url: "http://insecure" }],
        })}
      />,
    );
    expect(screen.getByText("Good outlook")).toBeTruthy();
    expect(screen.getByText("Q4")).toBeTruthy();
    expect(screen.getByText("https://example.com/x")).toBeTruthy();
    expect(screen.queryByText("http://insecure")).toBeNull();
  });
});
