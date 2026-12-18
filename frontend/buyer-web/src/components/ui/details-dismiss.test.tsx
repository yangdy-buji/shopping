import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { DetailsDismiss } from "./details-dismiss";

describe("DetailsDismiss", () => {
  afterEach(cleanup);

  it("Esc 与点击外部收起 details，Esc 后焦点回到 summary", () => {
    render(
      <div>
        <button type="button">outside</button>
        <details open data-testid="d">
          <summary>Filters</summary>
          <DetailsDismiss />
          <p>panel</p>
        </details>
      </div>,
    );
    const d = screen.getByTestId("d") as HTMLDetailsElement;
    fireEvent.mouseDown(screen.getByText("panel"));
    expect(d.open).toBe(true);
    fireEvent.keyDown(document, { key: "Escape" });
    expect(d.open).toBe(false);
    expect(document.activeElement?.textContent).toBe("Filters");
    d.open = true;
    fireEvent.mouseDown(screen.getByText("outside"));
    expect(d.open).toBe(false);
  });
});
