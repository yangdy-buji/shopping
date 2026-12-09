import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { Input } from "antd";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Button, Form, Modal } from "./async";

function deferred() {
  let resolve!: () => void;
  const promise = new Promise<void>((r) => (resolve = r));
  return { promise, resolve };
}

const loading = (name: RegExp) => screen.getByRole("button", { name }).classList.contains("ant-btn-loading");

/** 提交中自动加载（变更 iteration-5 #861）。 */
describe("async Button / Modal / Form", () => {
  afterEach(() => cleanup());

  it("Button 在 onClick 的 Promise 结束前加载且不重复触发", async () => {
    const d = deferred();
    const onClick = vi.fn(() => d.promise);
    render(<Button onClick={onClick}>Save</Button>);
    fireEvent.click(screen.getByRole("button", { name: /Save/ }));
    expect(loading(/Save/)).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: /Save/ }));
    expect(onClick).toHaveBeenCalledTimes(1);
    await act(async () => d.resolve());
    expect(loading(/Save/)).toBe(false);
  });

  it("Button 失败后同样恢复；同步处理函数不加载；显式 loading 优先", async () => {
    let fail!: (e: Error) => void;
    const p = new Promise<void>((_, reject) => (fail = reject));
    p.catch(() => undefined);
    render(
      <>
        <Button onClick={() => p}>Fail</Button>
        <Button onClick={() => undefined}>Sync</Button>
        <Button loading={false} onClick={() => new Promise(() => undefined)}>
          Explicit
        </Button>
      </>,
    );
    fireEvent.click(screen.getByRole("button", { name: /Fail/ }));
    fireEvent.click(screen.getByRole("button", { name: /Sync/ }));
    fireEvent.click(screen.getByRole("button", { name: /Explicit/ }));
    expect(loading(/Fail/)).toBe(true);
    expect(loading(/Sync/)).toBe(false);
    expect(loading(/Explicit/)).toBe(false);
    await act(async () => fail(new Error("x")));
    expect(loading(/Fail/)).toBe(false);
  });

  it("Modal 的确定在 onOk 的 Promise 结束前加载", async () => {
    const d = deferred();
    const onOk = vi.fn(() => d.promise);
    render(
      <Modal open title="Confirm it" okText="Go" onOk={onOk}>
        body
      </Modal>,
    );
    fireEvent.click(screen.getByRole("button", { name: /Go/ }));
    expect(loading(/Go/)).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: /Go/ }));
    expect(onOk).toHaveBeenCalledTimes(1);
    await act(async () => d.resolve());
    expect(loading(/Go/)).toBe(false);
    expect(typeof Modal.confirm).toBe("function");
  });

  it("Form 的提交按钮跟随 onFinish 的 Promise", async () => {
    const d = deferred();
    const onFinish = vi.fn(() => d.promise);
    render(
      <Form onFinish={onFinish}>
        <Form.Item name="name" initialValue="a">
          <Input aria-label="name" />
        </Form.Item>
        <Button htmlType="submit">Submit</Button>
      </Form>,
    );
    fireEvent.click(screen.getByRole("button", { name: /Submit/ }));
    await vi.waitFor(() => expect(onFinish).toHaveBeenCalledTimes(1));
    await vi.waitFor(() => expect(loading(/Submit/)).toBe(true));
    await act(async () => d.resolve());
    expect(loading(/Submit/)).toBe(false);
  });
});
