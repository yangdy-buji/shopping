import { describe, expect, it } from "vitest";
import { ApiError, errorMessage } from "../src";

describe("errorMessage", () => {
  it("展示后端错误体的 message，其他异常用兜底文案", () => {
    const api = new ApiError(422, { code: "TRADE_X", message: "Out of stock." });
    expect(errorMessage(api, "fallback")).toBe("Out of stock.");
    expect(errorMessage(new Error("internal detail"), "fallback")).toBe("fallback");
    expect(errorMessage(undefined, "fallback")).toBe("fallback");
  });
});
