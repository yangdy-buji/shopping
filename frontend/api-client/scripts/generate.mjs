// 由后端 springdoc 生成的 OpenAPI 文档生成 TypeScript 类型（API 与鉴权规范 §2：前端不手写接口定义）。
// 用法：后端本地启动后 `npm run api:generate`；或设 OPENAPI_URL 指向其他环境。
// 生成的 openapi/*.json 一并提交，CI 用它与上一版比对破坏性变更。
import { execFileSync } from "node:child_process";
import { writeFileSync, mkdirSync } from "node:fs";

const base = process.env.OPENAPI_URL ?? "http://localhost:8080/v3/api-docs";
const groups = ["buyer", "admin"];
mkdirSync("openapi", { recursive: true });
for (const group of groups) {
  const res = await fetch(`${base}/${group}`);
  if (!res.ok) throw new Error(`fetch ${group} spec failed: ${res.status}`);
  const spec = await res.json();
  delete spec.servers; // 与环境相关，去掉以免契约比对出现无意义差异
  writeFileSync(`openapi/${group}.json`, JSON.stringify(spec, null, 2) + "\n");
  execFileSync("npx", ["openapi-typescript", `openapi/${group}.json`, "-o", `src/generated/${group}.ts`], {
    stdio: "inherit",
  });
}
