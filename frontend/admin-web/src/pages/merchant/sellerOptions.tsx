import { useQuery } from "@tanstack/react-query";
import { request, type AdminComponents } from "@yuanyuan/api-client";
import { Select } from "antd";
import { t } from "../../i18n";

/** 自营商家 id（后端 MerchantApi.SELF_SELLER_ID）。 */
const SELF = "1";

type SellerOption = AdminComponents["schemas"]["SellerOption"];

/** 订单、售后页的商家名称与筛选项（iteration-5 #1067）；还没有第三方商家时 hasSellers = false，页面不显示商家列。 */
export function useSellerOptions() {
  const q = useQuery({
    queryKey: ["seller-options"],
    queryFn: () => request<SellerOption[]>("/api/admin/v1/merchant/seller-options"),
    staleTime: 60_000,
    retry: false,
  });
  const sellers = Array.isArray(q.data) ? q.data : [];
  const nameOf = (id?: string) => {
    if (!id || id === SELF) return t("自营");
    return sellers.find((s) => s.sellerId === id)?.name ?? t("商家 {{id}}", { id });
  };
  return { hasSellers: sellers.length > 0, sellers, nameOf };
}

/** 商家筛选（可作 Form.Item 的子控件）。 */
export function SellerSelect({ sellers, value, onChange }: { sellers: SellerOption[]; value?: string; onChange?: (v?: string) => void }) {
  return (
    <Select
      allowClear
      showSearch={{ optionFilterProp: "label" }}
      aria-label={t("商家")}
      placeholder={t("全部商家")}
      style={{ width: 180 }}
      value={value}
      onChange={(v?: string) => onChange?.(v || undefined)}
      options={[{ value: SELF, label: t("自营") }, ...sellers.map((s) => ({ value: s.sellerId ?? "", label: s.name }))]}
    />
  );
}
