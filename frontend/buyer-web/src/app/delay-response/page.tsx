import type { Metadata } from "next";
import { DelayResponse } from "@/components/trade/delay-response";

export const metadata: Metadata = { title: "Your delayed order", robots: { index: false } };

/** FTC 延迟通知邮件的免登录回复页（签名令牌；迭代 6 切片 6C）。路径在 PRIVATE_TOKEN_ROUTES：不加载分析脚本，令牌不进第三方。 */
export default async function DelayResponsePage({ searchParams }: { searchParams: Promise<{ token?: string | string[] }> }) {
  const { token } = await searchParams;
  return (
    <div className="mx-auto max-w-xl">
      <DelayResponse token={typeof token === "string" ? token : ""} />
    </div>
  );
}
