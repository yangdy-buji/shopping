import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Button, Input, Space, Table } from "antd";
import { useState } from "react";
import { COUPON_STATUS, COUPON_TYPE, errorText, money, promotionApi, type CouponItem } from "./promotionApi";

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
      title: `作废券「${c.name}」？`,
      content: "作废后买家不能再使用；赔付券作废请改走人工打款。",
      onOk: async () => {
        try {
          await promotionApi.voidCoupon(c.couponId!, "VOIDED_BY_OPS");
          message.success("已作废");
          qc.invalidateQueries({ queryKey: ["admin-coupons"] });
        } catch (e) {
          message.error(errorText(e, "作废失败"));
        }
      },
    });

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Input aria-label="买家 ID 查询" placeholder="买家 ID" value={input} onChange={(e) => setInput(e.target.value)} />
        <Button type="primary" disabled={input.trim() === ""} onClick={() => setBuyerId(input.trim())}>
          查询
        </Button>
      </Space>
      <Table<CouponItem>
        rowKey="couponId"
        loading={!!buyerId && list.isPending}
        dataSource={list.data?.items}
        pagination={false}
        columns={[
          { title: "券 ID", dataIndex: "couponId" },
          { title: "名称", dataIndex: "name" },
          { title: "类型", dataIndex: "type", render: (v: string) => COUPON_TYPE[v] ?? v },
          { title: "面额", render: (_, c) => money(c.faceValue) },
          { title: "来源", dataIndex: "source" },
          { title: "到期", render: (_, c) => (c.validTo ? new Date(c.validTo).toLocaleDateString() : "") },
          { title: "状态", dataIndex: "status", render: (v: string) => COUPON_STATUS[v] ?? v },
          { title: "使用订单", dataIndex: "usedOrderNo" },
          {
            title: "操作",
            render: (_, c) =>
              (c.status === "AVAILABLE" || c.status === "EXPIRED") && (
                <Button size="small" danger onClick={() => voidCoupon(c)}>
                  作废
                </Button>
              ),
          },
        ]}
      />
    </>
  );
}
