import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, resolve } from "node:path";
import { describe, expect, it } from "vitest";

/**
 * 客户端边界守护（变更 iteration-5 #694）：服务端模块（没有 "use client"）不能调用 "use client" 文件导出的普通函数——
 * 构建与 jsdom 单测都不报错，运行时服务端渲染直接抛 “Attempted to call X() from the server”，整页降级。
 * 规则：服务端文件从客户端文件只能导入组件（大写开头）与类型；小写开头的值导出要挪到普通模块。
 */
const SRC = resolve(__dirname);

function files(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) return files(p);
    return /\.(ts|tsx)$/.test(name) && !/\.test\.tsx?$/.test(name) && !name.endsWith(".fixture.ts") ? [p] : [];
  });
}

const isClient = (code: string) => /^\s*["']use client["']/.test(code);

function resolveImport(from: string, spec: string): string | null {
  const base = spec.startsWith("@/") ? join(SRC, spec.slice(2)) : spec.startsWith(".") ? resolve(from, "..", spec) : null;
  if (!base) return null;
  for (const c of [base, `${base}.ts`, `${base}.tsx`, join(base, "index.ts"), join(base, "index.tsx")]) {
    try {
      if (statSync(c).isFile()) return c;
    } catch {
      // 继续试下一个
    }
  }
  return null;
}

describe("客户端边界", () => {
  it("服务端模块不从 \"use client\" 文件导入非组件的值", () => {
    const all = files(SRC);
    const violations: string[] = [];
    for (const file of all) {
      const code = readFileSync(file, "utf8");
      if (isClient(code)) continue;
      for (const m of code.matchAll(/import\s+(?!type\b)\{([^}]*)\}\s+from\s+["']([^"']+)["']/g)) {
        const target = resolveImport(file, m[2]);
        if (!target || !isClient(readFileSync(target, "utf8"))) continue;
        const names = m[1]
          .split(",")
          .map((n) => n.trim())
          .filter((n) => n && !n.startsWith("type "))
          .map((n) => n.split(/\s+as\s+/)[0].trim());
        for (const n of names) {
          if (/^[a-z]/.test(n)) violations.push(`${relative(SRC, file)} → ${n}（${relative(SRC, target)}）`);
        }
      }
    }
    expect(violations).toEqual([]);
  });
});
