import { readdirSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

/**
 * antd 的 message.xxx() 返回 thenable（提示关闭时才 resolve）。箭头函数直接返回它时，
 * TanStack Query 会 await onError / onSuccess 的返回值，mutation 一直 pending：按钮转圈、
 * 弹窗关不掉，直到提示消失（验证修复 iteration-5 #605）。回调里要写 `=> void message.xxx(...)` 或用花括号。
 */
const ROOT = join(__dirname);
const BAD = /=>\s*message\.(error|success|warning|info|loading|open)\(/;

function files(dir: string): string[] {
  return readdirSync(dir).flatMap((n) => {
    const p = join(dir, n);
    if (statSync(p).isDirectory()) return files(p);
    return /\.(ts|tsx)$/.test(n) && !/\.test\.tsx?$/.test(n) ? [p] : [];
  });
}

describe("回调不返回 antd message 的 thenable", () => {
  it("源码里没有 `=> message.xxx(`", () => {
    const hits = files(ROOT).flatMap((f) =>
      readFileSync(f, "utf8")
        .split("\n")
        .map((line, i) => [line, i + 1] as const)
        .filter(([line]) => BAD.test(line))
        .map(([line, n]) => `${f.slice(ROOT.length + 1)}:${n}: ${line.trim()}`),
    );
    expect(hits).toEqual([]);
  });
});
