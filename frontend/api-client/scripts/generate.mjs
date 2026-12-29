// 由后端 springdoc 生成的 OpenAPI 文档生成 TypeScript 类型（API 与鉴权规范 §2：前端不手写接口定义）。
// 推荐：仓库根目录 ./mvnw -pl app verify -Dtest=AppIntegrationTest -Dopenapi.write=true（在 Testcontainers 中启动后端写出 openapi/*.json），
//       再 `npm run api:types` 只从文件生成类型（--from-files）。不要为生成文档把后端连到共享的 dev 库。
// 也可后端本地启动后 `npm run api:generate` 直接拉取；或设 OPENAPI_URL 指向其他环境。
// 生成的 openapi/*.json 一并提交，CI 用它与上一版比对破坏性变更。
import { execFileSync } from "node:child_process";
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";

const base = process.env.OPENAPI_URL ?? "http://localhost:8080/v3/api-docs";
const groups = ["buyer", "admin", "seller"];
// open（开放接口）与 b2b（B2B 贸易站，站点在另一个仓库）是对外契约：只提交 JSON 供契约比对，前端不生成类型
const contractOnly = ["open", "b2b"];
mkdirSync("openapi", { recursive: true });
const fromFiles = process.argv.includes("--from-files");
for (const group of groups) {
  if (!fromFiles) {
    const res = await fetch(`${base}/${group}`);
    if (!res.ok) throw new Error(`fetch ${group} spec failed: ${res.status}`);
    const spec = await res.json();
    delete spec.servers; // 与环境相关，去掉以免契约比对出现无意义差异
    writeFileSync(`openapi/${group}.json`, JSON.stringify(spec, null, 2) + "\n");
  } else {
    // 统一为 JSON.stringify 格式，避免后端写出的缩进风格造成无意义的 diff
    const spec = JSON.parse(readFileSync(`openapi/${group}.json`, "utf8"));
    delete spec.servers;
    writeFileSync(`openapi/${group}.json`, JSON.stringify(spec, null, 2) + "\n");
  }
  execFileSync("npx", ["openapi-typescript", `openapi/${group}.json`, "-o", `src/generated/${group}.ts`], {
    stdio: "inherit",
  });
}
for (const group of contractOnly) {
  const spec = fromFiles
    ? JSON.parse(readFileSync(`openapi/${group}.json`, "utf8"))
    : await (await fetch(`${base}/${group}`)).json();
  delete spec.servers;
  writeFileSync(`openapi/${group}.json`, JSON.stringify(spec, null, 2) + "\n");
}
