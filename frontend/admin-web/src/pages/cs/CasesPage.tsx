import { useQuery } from "@tanstack/react-query";
import { Button, Card, Checkbox, Form, Input, Select, Table, Tag } from "antd";
import { useState } from "react";
import { Link, useSearchParams } from "react-router";
import { CASE_CHANNEL, CASE_STATUS, CASE_TYPE, csApi, slaState, time, type CaseFilter, type CaseItem } from "./csApi";
import { t } from "../../i18n";

/** 投诉与举报（迭代 5 切片 5D）：同一统一队列，只看投诉、举报与侵权通知。 */
export function ComplaintsPage() {
  return <CasesPage title={t("投诉与举报")} types={["COMPLAINT", "REPORT", "IP_NOTICE"]} />;
}

/**
 * 客服队列（管理后台 #24 统一队列）：按处理时限剩余时间排序（后端排序），按状态、类型、时限、我的工单与关键字（工单号、订单号、售后单号、主题）筛选。
 */
export function CasesPage({ title = t("客服队列"), types }: { title?: string; types?: string[] } = {}) {
  // 工作台待办跳转带 ?sla=ESCALATED
  const [params] = useSearchParams();
  const initialSla = params.get("sla") ?? undefined;
  const [filter, setFilter] = useState<CaseFilter>(initialSla ? { sla: initialSla } : {});
  const [page, setPage] = useState(1);
  const effective = { ...filter, types: filter.types ?? types?.join(",") };
  const cases = useQuery({ queryKey: ["cs-cases", effective, page], queryFn: () => csApi.cases(effective, page) });
  const typeOptions = Object.entries(CASE_TYPE).filter(([value]) => !types || types.includes(value));
  return (
    <Card title={title}>
      <Form
        layout="inline"
        style={{ marginBottom: 16, rowGap: 8 }}
        initialValues={initialSla ? { sla: initialSla } : undefined}
        onFinish={(v: CaseFilter) => {
          setPage(1);
          setFilter({ ...v });
        }}
      >
        <Form.Item name="statuses" label={t("状态")}>
          <Select
            allowClear
            aria-label={t("状态")}
            style={{ width: 200 }}
            options={Object.entries(CASE_STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
        </Form.Item>
        <Form.Item name="types" label={t("类型")}>
          <Select
            allowClear
            aria-label={t("类型")}
            style={{ width: 200 }}
            options={typeOptions.map(([value, label]) => ({ value, label }))}
          />
        </Form.Item>
        <Form.Item name="sla" label={t("时限")}>
          <Select
            allowClear
            aria-label={t("时限")}
            style={{ width: 200 }}
            options={[
              { value: "BREACHING", label: t("即将超时") },
              { value: "BREACHED", label: t("已超时") },
              { value: "ESCALATED", label: t("已升级") },
            ]}
          />
        </Form.Item>
        <Form.Item name="keyword" label={t("关键字")}>
          <Input allowClear aria-label={t("关键字")} placeholder={t("工单号 / 订单号 / 主题")} style={{ width: 240 }} />
        </Form.Item>
        <Form.Item name="mine" valuePropName="checked">
          <Checkbox>{t("只看我的")}</Checkbox>
        </Form.Item>
        <Button type="primary" htmlType="submit">
          {t("查询")}</Button>
      </Form>
      <Table<CaseItem>
        rowKey="caseNo"
        loading={cases.isPending}
        dataSource={cases.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 344px)" }}
        pagination={{ current: page, pageSize: 20, total: cases.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          { title: t("工单号"), dataIndex: "caseNo", render: (v: string) => <Link to={`/cs/cases/${v}`}>{v}</Link> },
          { title: t("类型"), dataIndex: "type", render: (v: string) => CASE_TYPE[v] ?? v },
          { title: t("主题"), dataIndex: "subject" },
          { title: t("渠道"), dataIndex: "channel", render: (v?: string) => CASE_CHANNEL[v ?? ""] ?? v ?? "—" },
          { title: t("优先级"), dataIndex: "priority" },
          {
            title: t("状态"),
            dataIndex: "status",
            render: (v: string) => <Tag color={CASE_STATUS[v]?.color}>{CASE_STATUS[v]?.label ?? v}</Tag>,
          },
          {
            title: t("时限"),
            key: "sla",
            render: (_: unknown, r: CaseItem) => {
              const s = slaState(r);
              return (
                <>
                  <Tag color={s.color}>{s.label}</Tag>
                  {(r.escalationLevel ?? 0) > 0 && <Tag color="red">{t("已升级 L")}{r.escalationLevel}</Tag>}
                </>
              );
            },
          },
          { title: t("订单"), dataIndex: "orderNo" },
          { title: t("处理人"), dataIndex: "assigneeId", render: (v?: string) => v ?? t("未分派") },
          { title: t("创建时间"), dataIndex: "createdAt", render: time },
        ]}
      />
    </Card>
  );
}
