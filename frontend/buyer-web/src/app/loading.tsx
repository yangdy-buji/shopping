import { PageSkeleton } from "@/components/ui/states";

/** 路由级加载态：骨架屏，不用全屏转圈（错误与加载状态规范见 frontend/README.md）。 */
export default function Loading() {
  return <PageSkeleton />;
}
