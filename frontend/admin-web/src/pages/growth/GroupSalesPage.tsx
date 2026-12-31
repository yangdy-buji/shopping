import { useQuery } from "@tanstack/react-query";
import { Button, Card, Table, Tag } from "antd";
import { Link, useNavigate } from "react-router";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { currencyPrefix } from "../../site";
import { groupSaleApi, groupSaleStatus, groupSaleStatusColor, type GroupSaleSummary } from "./groupSaleApi";
import { time } from "./labels";

/** 营销与导购 / 群选活动（cn-#167）：每期挑几件在售商品，做成小程序卡片发到微信群。 */
export function GroupSalesPage() {
  const nav = useNavigate();
  const { data: session } = useStaffSession();
  const canEdit = (session?.permissions ?? []).some((p) => p === "*" || p === "growth:edit");
  const list = useQuery({ queryKey: ["group-sales"], queryFn: groupSaleApi.list });
  return (
    <Card
      title={t("群选活动")}
      extra={
        canEdit ? (
          <Button type="primary" onClick={() => nav("/growth/group-sales/new")}>
            {t("新建群选")}
          </Button>
        ) : null
      }
    >
      <Table<GroupSaleSummary>
        size="middle"
        scroll={{ x: "max-content" }}
        rowKey="saleId"
        loading={list.isLoading}
        dataSource={list.data ?? []}
        pagination={false}
        columns={[
          { title: t("标题"), dataIndex: "title", render: (v: string, r) => <Link to={`/growth/group-sales/${r.saleId}`}>{v}</Link> },
          { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag color={groupSaleStatusColor(s)}>{groupSaleStatus(s)}</Tag> },
          { title: t("商品数"), dataIndex: "itemCount" },
          { title: t("截止时间"), dataIndex: "endsAt", render: time },
          { title: t("打开次数"), dataIndex: ["stats", "opens"] },
          { title: t("付款订单"), dataIndex: ["stats", "orders"] },
          { title: t("成交金额（已减退款）"), key: "sales", render: (_, r) => currencyPrefix(r.stats.currency) + r.stats.sales },
        ]}
      />
    </Card>
  );
}
