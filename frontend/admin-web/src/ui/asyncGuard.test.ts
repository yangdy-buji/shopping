import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative } from "node:path";
import { describe, expect, it } from "vitest";

/**
 * 守护（变更 iteration-5 #861）：异步的提交按钮 / 弹窗确定 / 表单提交要有加载态。判定与改造时用的扫描相同：
 * - Modal 的 onOk 是 async 且没传 confirmLoading；
 * - Button 没传 loading，onClick 是 async、调用本文件的 async 函数或 mutate；
 * - Form 的 onFinish 是 async，提交按钮没传 loading。
 * 这些位置所在文件须从 src/ui/async 引入对应组件（Button / Modal / Form），onClick 须把 Promise 返回出去（不写 void、用 mutateAsync）。
 */
const SRC = join(__dirname, "..");

/** 还没改造的目录（逐批清空）。 */
const PENDING = [
  "pages/fulfillment/",
  "pages/product/",
  "pages/cs/",
  "pages/listing/",
  "pages/growth/",
  "pages/cms/",
  "pages/system/",
  "pages/b2b/",
  "pages/agent/",
  "pages/chat/",
  "layout/",
  "pages/ChangePasswordPage.tsx",
];

function files(dir: string): string[] {
  return readdirSync(dir).flatMap((n) => {
    const p = join(dir, n);
    if (statSync(p).isDirectory()) return files(p);
    return p.endsWith(".tsx") && !p.endsWith(".test.tsx") ? [p] : [];
  });
}

/** JSX 开始标签（按花括号与引号配对找结束的 >）。 */
function tags(s: string, name: string): { at: number; text: string }[] {
  const out: { at: number; text: string }[] = [];
  const re = new RegExp(`<${name}\\b`, "g");
  for (let m = re.exec(s); m; m = re.exec(s)) {
    let depth = 0;
    let quote: string | null = null;
    for (let i = m.index + m[0].length; i < s.length; i++) {
      const c = s[i];
      if (quote) {
        if (c === "\\") i++;
        else if (c === quote) quote = null;
      } else if (c === '"' || c === "'" || c === "`") quote = c;
      else if (c === "{") depth++;
      else if (c === "}") depth--;
      else if (c === ">" && depth === 0) {
        out.push({ at: m.index, text: s.slice(m.index, i + 1) });
        break;
      }
    }
  }
  return out;
}

function problems(s: string): string[] {
  const out: string[] = [];
  const line = (at: number) => s.slice(0, at).split("\n").length;
  const imported = (name: string) => new RegExp(`import \\{[^}]*\\b${name}\\b[^}]*\\} from "[./]*ui/async"`).test(s);
  for (const t of tags(s, "Modal")) {
    if (/onOk=\{async/.test(t.text) && !t.text.includes("confirmLoading") && !imported("Modal")) out.push(`${line(t.at)} Modal onOk`);
  }
  const fns = new Set([...s.matchAll(/const (\w+) = async\b/g), ...s.matchAll(/async function (\w+)/g)].map((m) => m[1]));
  for (const t of tags(s, "Button")) {
    if (/\bloading\b/.test(t.text) || t.text.includes("disabled={busy")) continue;
    const called = /onClick=\{(?:\(\) => (?:void )?)?(\w+)\b/.exec(t.text)?.[1];
    const isAsync =
      /onClick=\{async/.test(t.text) || /onClick=\{\(\) => (?:void )?\w+\.mutate(Async)?\(/.test(t.text) || (called !== undefined && fns.has(called));
    if (!isAsync) continue;
    if (!imported("Button")) out.push(`${line(t.at)} Button onClick`);
    else if (/onClick=\{\(\) => void /.test(t.text) || /\.mutate\(/.test(t.text)) out.push(`${line(t.at)} Button onClick 没有返回 Promise`);
  }
  for (const t of tags(s, "Form")) {
    if (!/onFinish=\{async/.test(t.text)) continue;
    const end = s.indexOf("</Form>", t.at);
    const submits = tags(s.slice(t.at, end), "Button").filter((b) => b.text.includes('htmlType="submit"'));
    if (submits.length && !submits.some((b) => /\bloading\b/.test(b.text)) && !(imported("Form") && imported("Button"))) {
      out.push(`${line(t.at)} Form onFinish`);
    }
  }
  return out;
}

describe("异步提交的加载态", () => {
  it("改造过的目录没有遗漏，新写的页面也要遵守", () => {
    const found = files(SRC)
      .map((f) => relative(SRC, f))
      .filter((rel) => !rel.startsWith("ui/") && !PENDING.some((p) => rel.startsWith(p)))
      .flatMap((rel) => problems(readFileSync(join(SRC, rel), "utf8")).map((p) => `${rel}:${p}`));
    expect(found).toEqual([]);
  });

  it("扫描能认出三种写法", () => {
    expect(problems(`<Modal open onOk={async () => save()}>`)).toHaveLength(1);
    expect(problems(`const save = async () => {};\n<Button onClick={() => void save()}>`)).toHaveLength(1);
    expect(problems(`<Form onFinish={async (v) => go(v)}><Button htmlType="submit">OK</Button></Form>`)).toHaveLength(1);
    expect(problems(`import { Button } from "../../ui/async";\nconst save = async () => {};\n<Button onClick={save}>`)).toEqual([]);
    expect(problems(`import { Button } from "../../ui/async";\n<Button onClick={() => m.mutate()}>`)).toHaveLength(1);
  });
});
