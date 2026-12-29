import { useQuery } from "@tanstack/react-query";
import {
  Card,
  Input,
  Space,
  Table,
  Tabs,
  Tag,
} from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import {
  AFS_REASON,
  AFS_STATUS,
  AFS_TYPE,
  RISK_FLAG,
  label,
  QUEUES,
  aftersaleAdminApi,
  fmt,
  type AfsSummary,
} from "./aftersaleApi";
import { ForceRefundReviews } from "./ForceRefundReviews";
import { t } from "../../i18n";
import { FORCE_REVIEW_TAB } from "./aftersaleShared";
import { AftersaleDrawer } from "./AftersaleDrawer";
import { CreateModal } from "./AftersaleCreateModal";
import { pageOf, pageParam, useUrlState } from "../../ui/useUrlState";
import { formatSiteTime } from "../../siteTime";
import { SellerSelect, useSellerOptions } from "../merchant/sellerOptions";

/** 地址栏参数：队列页签（缺省政策外待审核）、关键字、商家、页码、打开的售后单详情。 */
const URL_DEFAULTS = { queue: "POLICY_REVIEW", keyword: undefined, seller: undefined, page: undefined, detail: undefined };

/**
 * 售后处理（异常队列，管理后台 #11）：政策内的退货与退款由系统自动批准，本页只处理例外——政策外与未收到货待审核、到仓验收（成色分级、
 * 按行调低金额、残次不回补可售）、补发、拦截失败与退款失败；审核前看退款试算（按件上限、行可退余额、运费余额、拆分）；代客创建与强制退款、
 * 卖家主动退款（缺货）。可执行动作原样来自后端 AftersaleActionPolicy。
 */
export function AftersalePage() {
  // 队列、关键字、页码、打开的详情都在地址栏（刷新、发链接不丢；外部 review 2026-12-19）
  const [q, setQ] = useUrlState(URL_DEFAULTS);
  const queue = q.queue ?? "POLICY_REVIEW";
  const keyword = q.keyword;
  const page = pageOf(q.page);
  const open = q.detail;
  const { hasSellers, sellers, nameOf } = useSellerOptions();
  const setOpen = (aftersaleNo?: string) => setQ({ detail: aftersaleNo });
  const [create, setCreate] = useState<"onBehalf" | "sellerRefund">();
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canForce = perms.has("*") || perms.has("aftersale:force_refund");
  const reviewing = queue === FORCE_REVIEW_TAB;
  const list = useQuery({
    queryKey: ["aftersales", queue, keyword, page, q.seller],
    queryFn: () => aftersaleAdminApi.list(queue, keyword, page, q.seller),
    enabled: !reviewing,
  });
  const tabs: [string, string][] = canForce ? [...QUEUES, [FORCE_REVIEW_TAB, t("强制退款复核")]] : QUEUES;
  return (
    <Card
      title={t("售后处理")}
      extra={
        <Space>
          <Button onClick={() => setCreate("onBehalf")}>{t("代客创建")}</Button>
          <Button onClick={() => setCreate("sellerRefund")}>{t("缺货退款")}</Button>
        </Space>
      }
    >
      <Tabs
        activeKey={queue}
        onChange={(k) => setQ({ queue: k, page: undefined })}
        items={tabs.map(([key, label]) => ({ key, label }))}
      />
      {reviewing ? <ForceRefundReviews /> : null}
      <Space style={{ marginBottom: 12, display: reviewing ? "none" : undefined }} wrap>
        <Input.Search
          aria-label={t("售后单号或订单号")}
          placeholder={t("售后单号 / 订单号")}
          allowClear
          defaultValue={keyword}
          style={{ width: 320 }}
          onSearch={(v) => setQ({ keyword: v.trim() || undefined, page: undefined })}
        />
        {hasSellers && <SellerSelect sellers={sellers} value={q.seller} onChange={(v) => setQ({ seller: v, page: undefined })} />}
      </Space>
      <Table<AfsSummary>
        style={reviewing ? { display: "none" } : undefined}
        rowKey="aftersaleNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 344px)" }}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: (p) => setQ({ page: pageParam(p) }), showSizeChanger: false, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          // 单号固定宽度不换行：链接按钮会溢出压到订单号列（后台验收 2026-12-18）
          {
            title: t("售后单号"),
            dataIndex: "aftersaleNo",
            width: 210,
            render: (v: string) => (
              <Button type="link" style={{ padding: 0 }} onClick={() => setOpen(v)}>
                {v}
              </Button>
            ),
          },
          { title: t("订单号"), dataIndex: "orderNo", width: 190 },
          ...(hasSellers ? [{ title: t("商家"), dataIndex: "sellerId", width: 140, ellipsis: true, render: nameOf }] : []),
          { title: t("类型"), dataIndex: "type", render: (v: string) => AFS_TYPE[v] ?? v },
          {
            title: t("状态"),
            dataIndex: "status",
            render: (v: string, r) => (
              <Space size={4}>
                <Tag color={AFS_STATUS[v]?.color}>{AFS_STATUS[v]?.label ?? v}</Tag>
                {r.refundStatus === "FAILED" || r.refundStatus === "OFFLINE_PENDING" ? <Tag color="red">{t("退款失败")}</Tag> : null}
                {r.riskFlag ? <Tag color="volcano">{label(RISK_FLAG, r.riskFlag)}</Tag> : null}
              </Space>
            ),
          },
          { title: t("原因"), dataIndex: "reasonCode", render: (v?: string) => label(AFS_REASON, v) },
          { title: t("商品"), dataIndex: "firstItemTitle" },
          { title: t("申请金额"), dataIndex: "applyAmount", render: fmt },
          { title: t("节点截止"), dataIndex: "nodeDeadlineAt", render: (v: string) => (v ? formatSiteTime(v) : "—") },
        ]}
      />
      {open && <AftersaleDrawer aftersaleNo={open} onClose={() => setOpen(undefined)} />}
      {create && (
        <CreateModal
          mode={create}
          onClose={() => setCreate(undefined)}
          // 新建的单常不在当前队列里（如自动同意后不在“政策外待审核”）：切到“全部”并打开详情（后台验收 2026-12-18）
          onCreated={(no) => setQ({ page: undefined, keyword: undefined, queue: "ALL", detail: no })}
        />
      )}
    </Card>
  );
}
