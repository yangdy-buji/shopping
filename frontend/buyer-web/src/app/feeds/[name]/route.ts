import { merchantFeedResponse } from "@/lib/merchant-feed";

export const dynamic = "force-dynamic";

/** /feeds/google-merchant.xml：Google Merchant Center 商品 feed，由后端读对象存储（平台 SPI 计划 K4）。 */
export async function GET(_: Request, { params }: { params: Promise<{ name: string }> }) {
  const { name } = await params;
  return merchantFeedResponse(name);
}
