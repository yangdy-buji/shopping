import { useQuery } from "@tanstack/react-query";
import { Button, Card, Form, Input, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { Link, useSearchParams } from "react-router";
import { adminApi, type ListingSubmission, type SubmissionFilter } from "../../api";
import { CLIENT, STATUS, StatusTag } from "./listing";
import { t } from "../../i18n";

/** 发品 / 提交记录：全部发品协议提交（开放接口、MCP、站内助手、导入），按单号、款编号、状态、来源筛选。 */
export function SubmissionsPage() {
  const [page, setPage] = useState(1);
  const [params, setParams] = useSearchParams();
  const overdue = params.get("overdue") === "1";
  const [filter, setFilter] = useState<SubmissionFilter>({});
  const list = useQuery({
    queryKey: ["listing-submissions", page, filter, overdue],
    queryFn: () => adminApi.listingSubmissions(page, 20, overdue ? { ...filter, overdue } : filter),
  });
  return (
    <Card
      title={t("发品提交记录")}
      extra={
        overdue ? (
          <Tag color="red" closable onClose={() => setParams({})}>
            {t("只看审核已超时")}</Tag>
        ) : (
          <Button size="small" onClick={() => setParams({ overdue: "1" })}>{t("只看审核已超时")}</Button>
        )
      }
    >
      <Form
        layout="inline"
        style={{ marginBottom: 16, rowGap: 12 }}
        onFinish={(v: SubmissionFilter) => {
          setPage(1);
          setFilter(v);
        }}
      >
        <Form.Item name="submissionNo" label={t("提交单号")}>
          <Input allowClear placeholder="LS…" style={{ width: 200 }} />
        </Form.Item>
        <Form.Item name="externalRef" label={t("款编号")}>
          <Input allowClear placeholder={t("发品方的款编号")} style={{ width: 200 }} />
        </Form.Item>
        <Form.Item name="status" label={t("状态")}>
          <Select allowClear placeholder={t("全部")} style={{ width: 200 }} options={Object.entries(STATUS).map(([value, s]) => ({ value, label: s.label }))} />
        </Form.Item>
        <Form.Item name="clientType" label={t("来源")}>
          <Select allowClear placeholder={t("全部")} style={{ width: 200 }} options={Object.entries(CLIENT).map(([value, label]) => ({ value, label }))} />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit">{t("查询")}</Button>
        </Form.Item>
      </Form>
      <Table<ListingSubmission>
        rowKey="submissionNo"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1200, y: "calc(100vh - 420px)" }}
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          { title: t("提交单号"), dataIndex: "submissionNo", width: 190, render: (no: string) => <Link to={`/listing/submissions/${no}`}>{no}</Link> },
          { title: t("款编号"), render: (_, s) => t("{{externalRef}} · 第 {{revision}} 版", { externalRef: s.externalRef, revision: s.revision }) },
          { title: t("类目 ID"), dataIndex: "categoryId", width: 100 },
          { title: t("来源"), dataIndex: "clientType", width: 130, render: (c: string) => CLIENT[c] ?? c },
          { title: t("状态"), dataIndex: "status", width: 120, render: (s: string) => <StatusTag status={s} /> },
          {
            title: t("问题"),
            render: (_, s) => (
              <Space size={4}>
                {s.errorCount ? <Tag color="red">{s.errorCount} {" "}{t("个错误")}</Tag> : null}
                {s.warningCount ? <Tag color="gold">{s.warningCount} {" "}{t("个提示")}</Tag> : null}
                {!s.errorCount && !s.warningCount ? t("无") : null}
              </Space>
            ),
          },
          { title: t("商品"), width: 90, align: "right", render: (_, s) => t("{{value}} 个商品", { value: s.offers?.length ?? 0 }) },
          { title: t("提交时间"), dataIndex: "createdAt", width: 170, render: (v: string) => (v ? new Date(v).toLocaleString("zh-CN") : "") },
        ]}
      />
    </Card>
  );
}
