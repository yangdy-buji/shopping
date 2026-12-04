// 找 Playwright：先本仓库 frontend/node_modules，再主仓库（worktree 里通常没装依赖），再 PLAYWRIGHT_DIR
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const here = path.dirname(fileURLToPath(import.meta.url));
const candidates = [
  process.env.PLAYWRIGHT_DIR,
  path.resolve(here, '../../frontend/node_modules/playwright'),
  path.join(process.env.HOME, 'works/shopping/frontend/node_modules/playwright'),
].filter(Boolean);
const dir = candidates.find((d) => fs.existsSync(path.join(d, 'index.mjs')));
if (!dir) { console.error('找不到 Playwright：先 cd frontend && npm ci，或设 PLAYWRIGHT_DIR'); process.exit(3); }
export const { chromium } = await import(path.join(dir, 'index.mjs'));
