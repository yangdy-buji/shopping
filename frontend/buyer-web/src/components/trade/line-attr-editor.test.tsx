import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { LineAttrEditor, type AttrChoice } from "./line-attr-editor";

const slip: AttrChoice = {
  code: "plat.packing_slip",
  label: "Packing slip",
  required: true,
  values: [
    { value: "STANDARD", label: "Standard" },
    { value: "GIFT", label: "Gift" },
  ],
};

afterEach(cleanup);

describe("LineAttrEditor（变更 iteration-5 #410）", () => {
  it("有待处理属性：展开并提示，选齐必选才能保存，保存只带选中的值", async () => {
    const onSave = vi.fn(async () => undefined);
    render(<LineAttrEditor title="Mug" options={[slip]} values={{}} unresolved={["plat.packing_slip"]} onSave={onSave} />);
    expect(screen.getByRole("alert").textContent).toBe("Please select options");
    const save = screen.getByRole("button", { name: "Save options" }) as HTMLButtonElement;
    expect(save.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("Mug Packing slip"), { target: { value: "GIFT" } });
    expect(save.disabled).toBe(false);
    fireEvent.click(save);
    await waitFor(() => expect(onSave).toHaveBeenCalledWith({ "plat.packing_slip": "GIFT" }));
  });

  it("已选的值被撤下：下拉回到未选，不把失效值提交回去", () => {
    const onSave = vi.fn();
    render(<LineAttrEditor title="Mug" options={[{ ...slip, required: false, values: [{ value: "STANDARD", label: "Standard" }] }]} values={{ "plat.packing_slip": "GIFT" }} unresolved={["plat.packing_slip"]} onSave={onSave} />);
    expect((screen.getByLabelText("Mug Packing slip") as HTMLSelectElement).value).toBe("");
    fireEvent.click(screen.getByRole("button", { name: "Save options" }));
    expect(onSave).toHaveBeenCalledWith({});
  });

  it("整个属性被撤下：没有下拉也能保存，清掉失效值", () => {
    const onSave = vi.fn();
    render(<LineAttrEditor title="Mug" options={[]} values={{ "plat.packing_slip": "GIFT" }} unresolved={["plat.packing_slip"]} onSave={onSave} />);
    fireEvent.click(screen.getByRole("button", { name: "Save options" }));
    expect(onSave).toHaveBeenCalledWith({});
  });

  it("没有待处理：收起成 Edit options，可展开与取消；没有可选属性时什么都不显示", () => {
    const { rerender, container } = render(<LineAttrEditor title="Mug" options={[slip]} values={{ "plat.packing_slip": "GIFT" }} onSave={vi.fn()} />);
    expect(screen.queryByRole("alert")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Edit options" }));
    expect((screen.getByLabelText("Mug Packing slip") as HTMLSelectElement).value).toBe("GIFT");
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.getByRole("button", { name: "Edit options" })).toBeTruthy();
    rerender(<LineAttrEditor title="Mug" options={[]} values={{}} onSave={vi.fn()} />);
    expect(container.textContent).toBe("");
  });
});
