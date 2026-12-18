import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { renderPage, serve } from "../../test-utils";
import { ProductScopeSelect } from "./PromotionsPage";

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("活动圈选商品", () => {
  it("输入标题后列出搜到的商品", async () => {
    serve({ path: "/api/admin/v1/offers", body: { items: [{ offerId: "1", productId: "77", title: "Ceramic Mug" }], total: 1, page: 1, size: 20 } });
    renderPage(<ProductScopeSelect value={[]} onChange={() => undefined} />);
    const input = screen.getByLabelText("圈选商品");
    fireEvent.mouseDown(input.closest(".ant-select")!.querySelector(".ant-select-selector, .ant-select-content") ?? input);
    fireEvent.change(input, { target: { value: "Mug" } });
    await waitFor(() => expect(document.querySelectorAll(".ant-select-item-option").length).toBe(1));
  });
});
