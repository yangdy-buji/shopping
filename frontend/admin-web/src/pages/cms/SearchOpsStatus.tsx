import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  App,
  Alert,
  Descriptions,
  Input,
  Popconfirm,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { adminApi } from "../../api";
import { t } from "../../i18n";
import { dateInput } from "./searchOpsShared";

/** 搜索运营“状态与报表”页签（从 SearchOpsPage 拆出）。 */
/** 熔断状态（后端 CLOSED / OPEN / HALF_OPEN，见 SearchOpsAdminApi.OpsStatusView）。 */
export function BreakerTag({ state }: { state?: string }) {
  if (!state) return <>—</>;
  const map: Record<string, [string, string]> = {
    CLOSED: [t("正常（未熔断）"), "green"],
    OPEN: [t("已熔断"), "red"],
    HALF_OPEN: [t("半开（试探恢复）"), "orange"],
  };
  const m = map[state];
  return m ? <Tag color={m[1]}>{m[0]}</Tag> : <Tag>{state}</Tag>;
}

export function StatusPanel() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const { data, isError } = useQuery({ queryKey: ["search-ops-status"], queryFn: () => adminApi.searchOpsStatus() });
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canRebuild = perms.has("*") || perms.has("system:config");
  if (isError) return <Alert type="error" message={t("运行状态加载失败")} />;
  const degraded = data && (data.forcedDegraded || data.breakerState !== "CLOSED" || !data.indexAvailable);
  return (
    <Space direction="vertical" size={16} style={{ width: "100%" }}>
      {degraded && (
        <Alert
          type="warning"
          showIcon
          message={t("搜索正在降级或索引不可用")}
          description={t("买家搜索走 MySQL 简单查询（无分面、结果可能不完整），联想词暂停。处置见 docs/runbook/incidents.md。")}
        />
      )}
      <Descriptions size="small" bordered column={{ xs: 1, md: 3 }}>
        <Descriptions.Item label="OpenSearch">{data ? (data.indexAvailable ? <Tag color="green">{t("可用")}</Tag> : <Tag color="red">{t("不可用")}</Tag>) : "—"}</Descriptions.Item>
        <Descriptions.Item label={t("熔断（本实例）")}>
          <BreakerTag state={data?.breakerState} />
        </Descriptions.Item>
        <Descriptions.Item label={t("强制降级开关")}>{data ? (data.forcedDegraded ? <Tag color="orange">{t("开启")}</Tag> : t("关闭")) : "—"}</Descriptions.Item>
        <Descriptions.Item label={t("sitemap 在售款")}>{data?.sitemapActive ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={t("sitemap 停产保留款")}>{data?.sitemapRetired ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={t("sitemap 文件")}>
          <Space>
            {data ? (data.sitemapPublished ? t("已生成") : t("未生成")) : "—"}
            <Button
              size="small"
              onClick={async () => {
                try {
                  await adminApi.searchOpsRegenerateSitemap();
                  message.success(t("sitemap 已重新生成"));
                  void qc.invalidateQueries({ queryKey: ["search-ops-status"] });
                } catch (e) {
                  message.error(errorMessage(e, t("操作失败")));
                }
              }}
            >
              {t("立即生成")}</Button>
          </Space>
        </Descriptions.Item>
      </Descriptions>
      {canRebuild && (
        <Space>
          <Popconfirm
            title={t("全量重建搜索索引？重建期间搜索照常，完成后切换。")}
            onConfirm={async () => {
              try {
                await adminApi.searchIndexRebuild();
                message.success(t("已开始重建"));
              } catch (e) {
                message.error(errorMessage(e, t("操作失败")));
              }
            }}
          >
            <Button>{t("全量重建索引")}</Button>
          </Popconfirm>
          <Input.Search
            aria-label={t("按产品 ID 重建")}
            placeholder={t("产品 ID")}
            enterButton={t("重建单个产品")}
            style={{ width: 320 }}
            onSearch={async (id) => {
              if (!id.trim()) return;
              try {
                await adminApi.searchIndexReindex(id.trim());
                message.success(t("已重建"));
              } catch (e) {
                message.error(errorMessage(e, t("操作失败")));
              }
            }}
          />
        </Space>
      )}
    </Space>
  );
}

export function ReportTab() {
  const [from, setFrom] = useState(() => dateInput(new Date(Date.now() - 7 * 86400000)));
  const [to, setTo] = useState(() => dateInput(new Date()));
  const [zeroOnly, setZeroOnly] = useState(true);
  const [page, setPage] = useState(1);
  const { data, isLoading, isError, error } = useQuery({
    queryKey: ["search-ops-report", from, to, zeroOnly, page],
    queryFn: () => adminApi.searchOpsQueryReport({ from, to, zeroOnly, page, size: 20 }),
  });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">
        {t("只统计无筛选的关键词首屏；零结果指减词重试后仍无结果；疑似个人信息的词不入库。统计每 30 秒写入一次。")}</Typography.Text>
      <Space wrap>
        <Input
          type="date"
          aria-label={t("开始日期")}
          value={from}
          onChange={(e) => {
            setFrom(e.target.value);
            setPage(1);
          }}
        />
        <Input
          type="date"
          aria-label={t("结束日期")}
          value={to}
          onChange={(e) => {
            setTo(e.target.value);
            setPage(1);
          }}
        />
        <Select
          value={zeroOnly}
          style={{ width: 160 }}
          aria-label={t("报表范围")}
          onChange={(v) => {
            setZeroOnly(v);
            setPage(1);
          }}
          options={[
            { value: true, label: t("只看零结果词") },
            { value: false, label: t("全部查询词") },
          ]}
        />
      </Space>
      {isError && <Alert type="error" message={errorMessage(error, t("加载失败"))} />}
      <Table
        rowKey="query"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 404px)" }}
        loading={isLoading}
        dataSource={data?.items ?? []}
        pagination={{ current: page, pageSize: 20, total: data?.total ?? 0, onChange: setPage, showSizeChanger: false, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          // 长查询词截断（悬停看全文），不再把右侧列挤出屏幕（后台验收 2026-12-18）
          { title: t("查询词"), dataIndex: "query", width: 360, ellipsis: { showTitle: true } },
          { title: t("搜索次数"), dataIndex: "searchCount", width: 110 },
          { title: t("零结果次数"), dataIndex: "zeroResultCount", width: 120 },
          { title: t("点击次数"), dataIndex: "clickCount", width: 110 },
        ]}
      />
    </Space>
  );
}
