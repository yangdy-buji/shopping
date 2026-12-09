import { keepPreviousData, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, Form, Input, Modal, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router";
import { label } from "../../dict";
import { t } from "../../i18n";
import { CreateOpportunityDrawer } from "./CreateOpportunityDrawer";
import { LoadError } from "./LoadError";
import { CONFLICT_TEXT, b2bApi, isConflict, time, useAttempt, useB2bPerms } from "./b2bApi";
import { downloadFile } from "./download";
import {
  OPP_LIMITS,
  OPP_QUEUE,
  OPP_SOURCE,
  OPP_STATUS,
  OPP_STATUS_COLOR,
  OPP_TYPE,
  filterOf,
  isClosed,
  isGone,
  oppApi,
  urlParams,
  type OpportunityFilter,
  type OpportunityItem,
} from "./opportunityApi";

const SIZE = 20;
const nowrap = () => ({ style: { whiteSpace: "nowrap" as const } });
const options = (dict: Record<string, string>) => Object.entries(dict).map(([value, l]) => ({ value, label: l }));

/** 商机列表（权限 b2b:opportunity 或 b2b:opportunity-lead）。筛选以地址栏为准：待办卡片的链接、浏览器返回、刷新都保持一致。 */
export function OpportunitiesPage() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const qc = useQueryClient();
  const perms = useB2bPerms();
  const attempt = useAttempt();
  const [params, setParams] = useSearchParams();
  const filter = filterOf(params);
  const [creating, setCreating] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const [claiming, setClaiming] = useState<string>();

  const change = (patch: Partial<OpportunityFilter>) => setParams(urlParams({ ...filter, page: 1, ...patch }));
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["b2b-opportunities", urlParams(filter).toString()],
    queryFn: () => oppApi.list(filter, SIZE),
    placeholderData: keepPreviousData,
    staleTime: 0,
  });
  // 类目接口要 b2b:listing；没有的只显示编号
  const categories = useQuery({ queryKey: ["b2b-categories"], queryFn: b2bApi.categories, enabled: perms.canListing });
  const staff = useQuery({ queryKey: ["b2b-assignable-staff"], queryFn: oppApi.assignableStaff, enabled: perms.isLead });

  const claim = async (r: OpportunityItem) => {
    setClaiming(r.opportunityNo);
    try {
      await attempt(`claim-${r.opportunityNo}`, r.version, (key) => oppApi.claim(r.opportunityNo!, r.version!, key));
      message.success(t("已领取 {{no}}，负责人是你", { no: r.opportunityNo ?? "" }));
    } catch (e) {
      message.error(isGone(e) ? t("已被其他人领取") : isConflict(e) ? CONFLICT_TEXT() : errorMessage(e, t("操作失败")));
    } finally {
      setClaiming(undefined);
      void qc.invalidateQueries({ queryKey: ["b2b-opportunities"] });
    }
  };

  const exportCsv = async (reason?: string) => {
    setDownloading(true);
    try {
      if (reason) await downloadFile(oppApi.exportUrl, "b2b-opportunities.csv", oppApi.exportBody(filter, reason));
      else await downloadFile(oppApi.csvUrl(filter), "b2b-opportunities.csv");
      setExporting(false);
    } catch (e) {
      message.error(errorMessage(e, t("导出失败")));
    } finally {
      setDownloading(false);
    }
  };

  const ownerOptions = [
    { value: "mine", label: t("我负责的") },
    { value: "unassigned", label: t("未分派") },
    ...(perms.isLead ? (staff.data ?? []).map((s) => ({ value: s.id!, label: s.name ?? s.id! })) : []),
  ];

  return (
    <Card
      title={t("商机")}
      extra={
        <Space wrap>
          <Button loading={downloading} disabled={!perms.loaded} onClick={() => (perms.canContact ? setExporting(true) : void exportCsv())}>
            {t("导出 CSV")}
          </Button>
          <Button type="primary" disabled={!perms.loaded} onClick={() => setCreating(true)}>
            {t("手工建商机")}
          </Button>
        </Space>
      }
    >
      <Space wrap size={[16, 12]} align="center" style={{ marginBottom: 16 }}>
        <Input.Search
          key={`kw-${filter.keyword ?? ""}`}
          allowClear
          aria-label={t("关键词")}
          placeholder={t("商机号、询盘号或公司名开头")}
          defaultValue={filter.keyword}
          onSearch={(v) => change({ keyword: v.trim() || undefined })}
          style={{ width: 200 }}
          maxLength={OPP_LIMITS.keyword}
        />
        <Select
          mode="multiple"
          maxTagCount="responsive"
          allowClear
          aria-label={t("状态")}
          placeholder={t("状态")}
          style={{ width: 200 }}
          value={filter.statuses}
          options={options(OPP_STATUS)}
          onChange={(v: OpportunityFilter["statuses"]) => change({ statuses: v })}
        />
        <Select
          allowClear
          showSearch
          optionFilterProp="label"
          aria-label={t("负责人")}
          placeholder={t("负责人")}
          style={{ width: 200 }}
          value={filter.owner}
          options={ownerOptions}
          onChange={(v?: string) => change({ owner: v })}
        />
        <Select
          allowClear
          aria-label={t("队列")}
          placeholder={t("队列")}
          style={{ width: 200 }}
          value={filter.queue}
          options={options(OPP_QUEUE)}
          onChange={(v?: OpportunityFilter["queue"]) => change({ queue: v })}
        />
        {perms.canListing && (
          <Select
            allowClear
            aria-label={t("展示类目")}
            placeholder={t("展示类目")}
            style={{ width: 200 }}
            value={filter.categoryId}
            options={(categories.data ?? []).map((c) => ({ value: c.id!, label: c.name?.zh || c.name?.en || c.slug }))}
            onChange={(v?: string) => change({ categoryId: v })}
          />
        )}
        <Input.Search
          key={`mk-${filter.market ?? ""}`}
          allowClear
          aria-label={t("市场")}
          placeholder={t("市场（开头匹配）")}
          defaultValue={filter.market}
          onSearch={(v) => change({ market: v.trim() || undefined })}
          style={{ width: 200 }}
          maxLength={OPP_LIMITS.market}
        />
        <Select
          allowClear
          aria-label={t("来源")}
          placeholder={t("来源")}
          style={{ width: 200 }}
          value={filter.source}
          options={options(OPP_SOURCE)}
          onChange={(v?: OpportunityFilter["source"]) => change({ source: v })}
        />
        <Select
          allowClear
          aria-label={t("类型")}
          placeholder={t("类型")}
          style={{ width: 200 }}
          value={filter.type}
          options={options(OPP_TYPE)}
          onChange={(v?: OpportunityFilter["type"]) => change({ type: v })}
        />
        <Checkbox checked={filter.followDue} onChange={(e) => change({ followDue: e.target.checked })}>
          {t("只看跟进到期")}
        </Checkbox>
        <Checkbox checked={filter.includeMerged} onChange={(e) => change({ includeMerged: e.target.checked })}>
          {t("包含已合并的")}
        </Checkbox>
        {urlParams({ ...filter, page: 1 }).size > 0 && <Button onClick={() => setParams(new URLSearchParams())}>{t("清空筛选")}</Button>}
      </Space>
      {list.isError && <LoadError error={list.error} onRetry={() => void list.refetch()} />}
      <Table<OpportunityItem>
        rowKey="opportunityNo"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        loading={list.isPending}
        dataSource={list.data?.items ?? []}
        scroll={{ x: 1980, y: "calc(100vh - 400px)" }}
        locale={{ emptyText: list.isError ? " " : t("没有符合条件的商机") }}
        pagination={{
          current: filter.page,
          pageSize: SIZE,
          total: list.data?.total ?? 0,
          showSizeChanger: false,
          showTotal: (n) => t("共 {{n}} 条", { n }),
          onChange: (page) => change({ page }),
        }}
        columns={[
          {
            title: t("商机号"),
            width: 220,
            render: (_, r) => (
              <Space wrap>
                <Link to={`/b2b/opportunities/${r.opportunityNo}`}>{r.opportunityNo}</Link>
                {r.queue === "OTHER" && <Tag color="orange">{label(OPP_QUEUE, r.queue)}</Tag>}
                {r.mergedInto && <Tag>{t("已合并到 {{no}}", { no: r.mergedInto })}</Tag>}
              </Space>
            ),
          },
          {
            title: t("公司 / 联系人"),
            width: 220,
            render: (_, r) => (
              <div>
                <div>{r.company || "—"}</div>
                <div style={{ color: "var(--ant-color-text-secondary, #666)" }}>{r.contactName || "—"}</div>
              </div>
            ),
          },
          {
            title: t("商品"),
            width: 220,
            render: (_, r) => {
              const titles = (r.itemTitles ?? []).map((x) => x.zh || x.en || "").filter(Boolean);
              return titles.length ? `${titles.slice(0, 2).join("、")}${titles.length > 2 ? t(" 等 {{n}} 个", { n: titles.length }) : ""}` : "—";
            },
          },
          { title: t("市场"), width: 130, dataIndex: "market", render: (v?: string) => v || "—" },
          {
            title: t("状态"),
            width: 190,
            render: (_, r) => (
              <Space>
                <Tag color={OPP_STATUS_COLOR[r.status ?? ""]}>{label(OPP_STATUS, r.status)}</Tag>
                {r.firstFollowOverdue && <Tag color="red">{t("超时未跟进")}</Tag>}
              </Space>
            ),
          },
          { title: t("负责人"), width: 150, render: (_, r) => r.owner?.name ?? r.owner?.id ?? t("未分派") },
          {
            title: t("来源 / 类型"),
            width: 120,
            render: (_, r) => (
              <div>
                <div>{label(OPP_SOURCE, r.source)}</div>
                <div style={{ color: "var(--ant-color-text-secondary, #666)" }}>{label(OPP_TYPE, r.type)}</div>
              </div>
            ),
          },
          {
            title: t("下次跟进"),
            width: 230,
            render: (_, r) => (
              <Space>
                {time(r.nextFollowAt)}
                {r.followDue && <Tag color="red">{t("已到期")}</Tag>}
              </Space>
            ),
          },
          { title: t("最近往来"), width: 180, onCell: nowrap, dataIndex: "lastActivityAt", render: time },
          { title: t("创建时间"), width: 180, onCell: nowrap, dataIndex: "createdAt", render: time },
          {
            title: t("操作"),
            width: 140,
            fixed: "right" as const,
            render: (_, r) => (
              <Space size={0}>
                <Button type="link" size="small" onClick={() => navigate(`/b2b/opportunities/${r.opportunityNo}`)}>
                  {t("查看")}
                </Button>
                {!r.owner && !r.mergedInto && !isClosed(r.status) && (
                  <Button type="link" size="small" loading={claiming === r.opportunityNo} aria-label={t("领取 {{no}}", { no: r.opportunityNo ?? "" })} onClick={() => claim(r)}>
                    {t("领取")}
                  </Button>
                )}
              </Space>
            ),
          },
        ]}
      />
      {creating && (
        <CreateOpportunityDrawer
          onClose={() => setCreating(false)}
          onCreated={(no) => {
            setCreating(false);
            void qc.invalidateQueries({ queryKey: ["b2b-opportunities"] });
            navigate(`/b2b/opportunities/${no}`);
          }}
        />
      )}
      {exporting && <ExportModal busy={downloading} onClose={() => setExporting(false)} onExport={exportCsv} />}
    </Card>
  );
}

/** 导出选项：默认联系方式掩码；要明文（b2b:contact）须填理由，留痕。 */
function ExportModal({ busy, onClose, onExport }: { busy: boolean; onClose: () => void; onExport: (reason?: string) => Promise<void> }) {
  const [plain, setPlain] = useState(false);
  const [reason, setReason] = useState("");
  return (
    <Modal
      open
      destroyOnHidden
      title={t("导出商机 CSV")}
      okText={t("导出")}
      cancelText={t("取消")}
      confirmLoading={busy}
      okButtonProps={{ disabled: plain && !reason.trim() }}
      onOk={() => onExport(plain ? reason.trim() : undefined)}
      onCancel={() => !busy && onClose()}
    >
      <Typography.Paragraph>{t("按当前筛选导出，最多 10000 行；联系方式默认掩码。")}</Typography.Paragraph>
      <Checkbox checked={plain} onChange={(e) => setPlain(e.target.checked)}>
        {t("包含联系方式明文")}
      </Checkbox>
      {plain && (
        <Form layout="vertical" component="div" style={{ marginTop: 12 }}>
          <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t("明文导出会记录操作人、时间与理由，文件请妥善保管、用后删除。")} />
          <Form.Item label={t("导出理由")} required extra={t("不要在理由里写客户的姓名、邮箱或电话")}>
            <Input.TextArea aria-label={t("导出理由")} rows={3} maxLength={OPP_LIMITS.revealReason} showCount value={reason} onChange={(e) => setReason(e.target.value)} />
          </Form.Item>
        </Form>
      )}
    </Modal>
  );
}
