import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Button, Input, Space, Table } from "antd";
import { useState } from "react";
import { COUPON_SOURCE, COUPON_STATUS, COUPON_TYPE, errorText, money, promotionApi, type CouponItem } from "./promotionApi";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

/** 券查询（客服补发核对、作废入口）：按买家 id 查，已使用或锁定中的券不能作废。 */
export function CouponsTab() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [input, setInput] = useState("");
  const [buyerId, setBuyerId] = useState<string>();
  const list = useQuery({
    queryKey: ["admin-coupons", buyerId],
    queryFn: () => promotionApi.coupons({ buyerId }),
    enabled: !!buyerId,
  });

  const voidCoupon = (c: CouponItem) =>
    modal.confirm({
      title: t("作废券「{{name}}」？", { name: c.name }),
      content: t("作废后买家不能再使用；赔付券作废请改走人工打款。"),
      onOk: async () => {
        try {
          await promotionApi.voidCoupon(c.couponId!, "VOIDED_BY_OPS");
          message.success(t("已作废"));
          qc.invalidateQueries({ queryKey: ["admin-coupons"] });
        } catch (e) {
          message.error(errorText(e, t("作废失败")));
        }
      },
    });

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Input aria-label={t("买家 ID 查询")} placeholder={t("买家 ID")} value={input} onChange={(e) => setInput(e.target.value)} />
        <Button type="primary" disabled={input.trim() === ""} onClick={() => setBuyerId(input.trim())}>
          {t("查询")}</Button>
      </Space>
      <Table<CouponItem>
        rowKey="couponId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 384px)" }}
        loading={!!buyerId && list.isPending}
        dataSource={list.data?.items}
        pagination={false}
        columns={[
          { title: t("券 ID"), dataIndex: "couponId" },
          { title: t("名称"), dataIndex: "name" },
          { title: t("类型"), dataIndex: "type", render: (v: string) => COUPON_TYPE[v] ?? v },
          { title: t("面额"), render: (_, c) => money(c.faceValue) },
          { title: t("来源"), dataIndex: "source", render: (v: string) => COUPON_SOURCE[v] ?? v },
          { title: t("到期"), render: (_, c) => (c.validTo ? formatSiteTime(c.validTo, undefined, "date") : "") },
          { title: t("状态"), dataIndex: "status", render: (v: string) => COUPON_STATUS[v] ?? v },
          { title: t("使用订单"), dataIndex: "usedOrderNo" },
          {
            title: t("操作"),
            render: (_, c) =>
              (c.status === "AVAILABLE" || c.status === "EXPIRED") && (
                <Button type="link" size="small" danger onClick={() => voidCoupon(c)}>
                  {t("作废")}</Button>
              ),
          },
        ]}
      />
    </>
  );
}
