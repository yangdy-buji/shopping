import { headers } from "next/headers";
import { Suspense, type ReactNode } from "react";
import { PageSkeleton } from "@/components/ui/states";
import { inMiniProgramWebView } from "@/lib/device";

/**
 * 只留正文：根布局里 main 以外的都不显示（公告、页头、页脚、标签栏、Cookie 横幅）。Cookie 横幅不显示时没有同意记录，
 * 分析脚本不加载（先同意制），所以藏起来不影响合规。
 */
export const CONTENT_ONLY_CSS = "body>:not(#main){display:none!important}";

/**
 * 小程序用 web-view 打开政策页与营业执照页时只显示正文（用户 2026-12-28，cn-#138）；小程序自己有导航栏，网站的页头页脚多余。
 * 放在这些路由的 layout：它们本来就是动态渲染，在这里读请求头不会让全站页面变成动态。普通浏览器不受影响。
 */
export async function MiniProgramContentOnly({ children }: { children: ReactNode }) {
  const embedded = inMiniProgramWebView((await headers()).get("user-agent"));
  if (!embedded) {
    return children;
  }
  // 正文单独挂起：样式先随页面外壳到达，不等正文接口，否则接口慢时会先闪出页头
  return (
    <>
      <style data-testid="content-only">{CONTENT_ONLY_CSS}</style>
      <Suspense fallback={<PageSkeleton />}>{children}</Suspense>
    </>
  );
}
