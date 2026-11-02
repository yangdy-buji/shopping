import { PageSkeleton } from "@/components/ui/states";

/**
 * 路由级加载态：骨架屏，不用全屏转圈（错误与加载状态规范见 frontend/README.md）。
 * 占满一屏高度：动态页先流式输出骨架、再替换为内容，骨架太矮会让页脚先进入视口再被推下去（Lighthouse 测得 CLS 0.23）。
 */
export default function Loading() {
  return (
    <div className="min-h-screen" data-testid="route-loading">
      <PageSkeleton />
    </div>
  );
}
