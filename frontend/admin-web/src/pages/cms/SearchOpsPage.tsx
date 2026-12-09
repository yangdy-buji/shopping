import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Alert, Card, Descriptions, Drawer, Input, InputNumber, Popconfirm, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { toLocalInput } from "./HomeConfigPage";
import { adminApi, type SearchOpsHotTerm, type SearchOpsSuggestTerm, type SearchOpsSynonym, type SearchOpsTermRule } from "../../api";
import { t } from "../../i18n";

/**
 * 搜索运营（管理后台 #4）：同义词、搜索词干预、热搜词、联想词干预、零结果报表与运行状态。
 * 保存后的生效时间写在每个页签上：干预规则最迟 1 分钟，联想词最迟 5 分钟，同义词要重建索引（几分钟）。
 */
const ACTIONS = [
  { value: "PIN", label: t("置顶") },
  { value: "BLOCK", label: t("屏蔽") },
  { value: "REDIRECT", label: t("跳转") },
  { value: "BOOST", label: t("提权") },
  { value: "BURY", label: t("降权") },
];
const ACTION_LABEL = Object.fromEntries(ACTIONS.map((a) => [a.value, a.label]));
const BOOST_FIELDS = [
  { value: "brand_id", label: t("品牌 ID") },
  { value: "category_ids", label: t("后台类目 ID") },
  { value: "tags", label: t("活动标签") },
  { value: "family_id", label: t("款 ID") },
  { value: "product_id", label: t("产品 ID") },
];

function statusTag(status?: string) {
  return status === "ACTIVE" ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("已下线")}</Tag>;
}

function nextStatus(status?: string) {
  return status === "ACTIVE" ? "OFFLINE" : "ACTIVE";
}

function fmt(iso?: string | null) {
  return iso ? new Date(iso).toLocaleString() : "—";
}

/** 本地日期 yyyy-MM-dd（报表按业务日查询，输入框用原生 date）。 */
export function dateInput(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

/** datetime-local 的值 → ISO；空为 undefined（不限时）。 */
export function windowIso(local?: string): string | undefined {
  return local ? new Date(local).toISOString() : undefined;
}

/** 表单里的 "1, 2" → ["1","2"]。 */
export function parseIds(raw?: string): string[] | undefined {
  const ids = (raw ?? "")
    .split(/[\s,，]+/)
    .map((s) => s.trim())
    .filter(Boolean);
  return ids.length ? ids : undefined;
}

export function SearchOpsPage() {
  return (
    <Card title={t("搜索运营")}>
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <StatusPanel />
      <Tabs
        destroyInactiveTabPane
        items={[
          { key: "report", label: t("零结果报表"), children: <ReportTab /> },
          { key: "synonyms", label: t("同义词"), children: <SynonymsTab /> },
          { key: "rules", label: t("搜索词干预"), children: <RulesTab /> },
          { key: "hot", label: t("热搜词"), children: <HotTab /> },
          { key: "suggest", label: t("联想词干预"), children: <SuggestTab /> },
          ]}
        />
      </Space>
    </Card>
  );
}

/** 熔断状态（后端 CLOSED / OPEN / HALF_OPEN，见 SearchOpsAdminApi.OpsStatusView）。 */
function BreakerTag({ state }: { state?: string }) {
  if (!state) return <>—</>;
  const map: Record<string, [string, string]> = {
    CLOSED: [t("正常（未熔断）"), "green"],
    OPEN: [t("已熔断"), "red"],
    HALF_OPEN: [t("半开（试探恢复）"), "orange"],
  };
  const m = map[state];
  return m ? <Tag color={m[1]}>{m[0]}</Tag> : <Tag>{state}</Tag>;
}

function StatusPanel() {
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

function ReportTab() {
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
          { title: t("查询词"), dataIndex: "query" },
          { title: t("搜索次数"), dataIndex: "searchCount", width: 110 },
          { title: t("零结果次数"), dataIndex: "zeroResultCount", width: 120 },
          { title: t("点击次数"), dataIndex: "clickCount", width: 110 },
        ]}
      />
    </Space>
  );
}

/** 列表 + 抽屉表单的共用保存逻辑。 */
function useSave(queryKey: string) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  return async (save: () => Promise<unknown>, ok = t("已保存")) => {
    try {
      await save();
      message.success(ok);
      await qc.invalidateQueries({ queryKey: [queryKey] });
      return true;
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
      return false;
    }
  };
}

function SynonymsTab() {
  const save = useSave("search-ops-synonyms");
  const { data, isLoading } = useQuery({ queryKey: ["search-ops-synonyms"], queryFn: () => adminApi.searchOpsListSynonyms() });
  const [editing, setEditing] = useState<SearchOpsSynonym | "new" | null>(null);
  const [form] = Form.useForm<{ terms: string }>();
  const open = (r: SearchOpsSynonym | "new") => {
    setEditing(r);
    form.setFieldsValue({ terms: r === "new" ? "" : r.terms });
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{t("一组等价词，逗号分隔。保存后要重建索引才生效：每天 04:20（洛杉矶）自动重建，或点“立即生效”（几分钟）。")}</Typography.Text>
      <Space>
        <Button type="primary" onClick={() => open("new")}>
          {t("新建同义词")}</Button>
        <Button onClick={() => void save(() => adminApi.searchOpsApplySynonyms(), t("已开始重建索引，几分钟后生效"))}>{t("立即生效（重建索引）")}</Button>
      </Space>
      <Table
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 404px)" }}
        loading={isLoading}
        dataSource={data ?? []}
        pagination={false}
        columns={[
          { title: t("等价词"), dataIndex: "terms" },
          { title: t("状态"), dataIndex: "status", width: 100, render: statusTag },
          { title: t("更新时间"), dataIndex: "updatedAt", width: 170, render: fmt },
          {
            title: t("操作"),
            width: 150,
            render: (_, r) => (
              <Space>
                <Button type="link" size="small" onClick={() => open(r)}>
                  {t("编辑")}</Button>
                <Button
                  type="link"
                  size="small"
                  onClick={() =>
                    void save(() => adminApi.searchOpsUpdateSynonym(r.id as string, { terms: r.terms, status: nextStatus(r.status), version: r.version }))
                  }
                >
                  {r.status === "ACTIVE" ? t("下线") : t("启用")}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <Drawer title={editing === "new" ? t("新建同义词") : t("编辑同义词")} open={editing !== null} onClose={() => setEditing(null)} destroyOnClose>
        <Form
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            const row = editing;
            const ok = await save(() =>
              row === "new" || row === null
                ? adminApi.searchOpsCreateSynonym({ terms: v.terms, status: "ACTIVE" })
                : adminApi.searchOpsUpdateSynonym(row.id as string, { terms: v.terms, status: row.status, version: row.version }),
            );
            if (ok) setEditing(null);
          }}
        >
          <Form.Item name="terms" label={t("等价词")} rules={[{ required: true, message: t("请填写至少两个词") }]} extra={t("如 tumbler, travel mug")}>
            <Input />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("保存")}</Button>
        </Form>
      </Drawer>
    </Space>
  );
}

interface RuleForm {
  query: string;
  action: string;
  productIds?: string;
  url?: string;
  field?: string;
  value?: string;
  factor?: number;
  startAt?: string;
  endAt?: string;
}

/** 表单值 → 接口请求：只带当前动作用到的字段。 */
export function toRuleRequest(v: RuleForm) {
  const base = { query: v.query, action: v.action as SearchOpsTermRule["action"], startAt: windowIso(v.startAt), endAt: windowIso(v.endAt) };
  switch (v.action) {
    case "PIN":
    case "BLOCK":
      return { ...base, productIds: parseIds(v.productIds) };
    case "REDIRECT":
      return { ...base, url: v.url };
    default:
      return { ...base, field: v.field, value: v.value, factor: v.factor };
  }
}

function ruleDetail(r: SearchOpsTermRule) {
  switch (r.action) {
    case "PIN":
      return t("产品 {{value}}", { value: (r.productIds ?? []).join(", ") });
    case "BLOCK":
      return r.productIds?.length ? t("隐藏产品所在款 {{value}}", { value: r.productIds.join(", ") }) : t("屏蔽整个词（零结果）");
    case "REDIRECT":
      return r.url;
    default:
      return `${r.field} = ${r.value} × ${r.factor}`;
  }
}

function RulesTab() {
  const save = useSave("search-ops-rules");
  const { data, isLoading } = useQuery({ queryKey: ["search-ops-rules"], queryFn: () => adminApi.searchOpsListTermRules() });
  const [editing, setEditing] = useState<SearchOpsTermRule | "new" | null>(null);
  const [form] = Form.useForm<RuleForm>();
  const action = Form.useWatch("action", form);
  const open = (r: SearchOpsTermRule | "new") => {
    setEditing(r);
    form.setFieldsValue(
      r === "new"
        ? { query: "", action: "PIN", productIds: "", url: "", field: "brand_id", value: "", factor: undefined, startAt: "", endAt: "" }
        : { query: r.query, action: r.action, productIds: (r.productIds ?? []).join(", "), url: r.url ?? "", field: r.field ?? "brand_id", value: r.value ?? "", factor: r.factor, startAt: toLocalInput(r.startAt) ?? "", endAt: toLocalInput(r.endAt) ?? "" },
    );
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{t("按查询词精确匹配（忽略大小写与多余空格），保存后最迟 1 分钟生效。置顶、提权、降权只在综合排序生效；跳转只允许站内路径。")}</Typography.Text>
      <Button type="primary" onClick={() => open("new")}>
        {t("新建干预")}</Button>
      <Table
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 404px)" }}
        loading={isLoading}
        dataSource={data ?? []}
        pagination={false}
        columns={[
          { title: t("查询词"), dataIndex: "query" },
          { title: t("动作"), dataIndex: "action", width: 90, render: (a: string) => ACTION_LABEL[a] ?? a },
          { title: t("内容"), render: (_, r) => ruleDetail(r) },
          { title: t("状态"), dataIndex: "status", width: 100, render: statusTag },
          {
            title: t("操作"),
            width: 150,
            render: (_, r) => (
              <Space>
                <Button type="link" size="small" onClick={() => open(r)}>
                  {t("编辑")}</Button>
                <Button
                  type="link"
                  size="small"
                  onClick={() =>
                    void save(() =>
                      adminApi.searchOpsUpdateTermRule(r.id as string, {
                        query: r.query,
                        action: r.action,
                        productIds: r.productIds,
                        url: r.url,
                        field: r.field,
                        value: r.value,
                        factor: r.factor,
                        startAt: r.startAt,
                        endAt: r.endAt,
                        status: nextStatus(r.status),
                        version: r.version,
                      }),
                    )
                  }
                >
                  {r.status === "ACTIVE" ? t("下线") : t("启用")}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <Drawer title={editing === "new" ? t("新建搜索词干预") : t("编辑搜索词干预")} open={editing !== null} onClose={() => setEditing(null)} destroyOnClose forceRender>
        <Form
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            const row = editing;
            const ok = await save(() =>
              row === "new" || row === null
                ? adminApi.searchOpsCreateTermRule({ ...toRuleRequest(v), status: "ACTIVE" })
                : adminApi.searchOpsUpdateTermRule(row.id as string, { ...toRuleRequest(v), status: row.status, version: row.version }),
            );
            if (ok) setEditing(null);
          }}
        >
          <Form.Item name="query" label={t("查询词")} rules={[{ required: true, message: t("请填写查询词") }]}>
            <Input />
          </Form.Item>
          <Form.Item name="action" label={t("动作")} rules={[{ required: true }]}>
            <Select options={ACTIONS} aria-label={t("动作")} />
          </Form.Item>
          {(action === "PIN" || action === "BLOCK") && (
            <Form.Item
              name="productIds"
              label={t("产品 ID（逗号分隔，最多 20 个）")}
              rules={action === "PIN" ? [{ required: true, message: t("请填写产品 ID") }] : []}
              extra={action === "BLOCK" ? t("留空表示屏蔽整个词：零结果，不进联想和热搜。填写时对该词隐藏这些产品所在的款。") : t("按填写顺序排在最前面。")}
            >
              <Input />
            </Form.Item>
          )}
          {action === "REDIRECT" && (
            <Form.Item name="url" label={t("跳转地址（站内路径）")} rules={[{ required: true, message: t("请填写站内路径，如 /c/mugs-12") }]}>
              <Input placeholder="/c/mugs-12" />
            </Form.Item>
          )}
          {(action === "BOOST" || action === "BURY") && (
            <>
              <Form.Item name="field" label={t("字段")} rules={[{ required: true }]}>
                <Select options={BOOST_FIELDS} aria-label={t("字段")} />
              </Form.Item>
              <Form.Item name="value" label={t("字段值")} rules={[{ required: true, message: t("请填写字段值") }]}>
                <Input />
              </Form.Item>
              <Form.Item name="factor" label={action === "BOOST" ? t("系数（大于 1，最大 10）") : t("系数（0 到 1 之间）")} rules={[{ required: true, message: t("请填写系数") }]}>
                <InputNumber min={0.01} max={10} step={0.1} style={{ width: "100%" }} />
              </Form.Item>
            </>
          )}
          <Form.Item name="startAt" label={t("开始时间（可选）")}>
            <Input type="datetime-local" />
          </Form.Item>
          <Form.Item name="endAt" label={t("结束时间（可选）")}>
            <Input type="datetime-local" />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("保存")}</Button>
        </Form>
      </Drawer>
    </Space>
  );
}

function HotTab() {
  const save = useSave("search-ops-hot");
  const { data, isLoading } = useQuery({ queryKey: ["search-ops-hot"], queryFn: () => adminApi.searchOpsListHotTerms() });
  const [editing, setEditing] = useState<SearchOpsHotTerm | "new" | null>(null);
  const [form] = Form.useForm<{ term: string; sort: number; startAt?: string; endAt?: string }>();
  const open = (r: SearchOpsHotTerm | "new") => {
    setEditing(r);
    form.setFieldsValue(r === "new" ? { term: "", sort: 100, startAt: "", endAt: "" } : { term: r.term, sort: r.sort, startAt: toLocalInput(r.startAt) ?? "", endAt: toLocalInput(r.endAt) ?? "" });
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{t("运营配置的词排在前面（排序值小的优先）；统计合成的词每天 03:40（洛杉矶）按近 7 天更新，只能上下线，下线后不会被重新启用。")}</Typography.Text>
      <Button type="primary" onClick={() => open("new")}>
        {t("新建热搜词")}</Button>
      <Table
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 404px)" }}
        loading={isLoading}
        dataSource={data ?? []}
        pagination={false}
        columns={[
          { title: t("词"), dataIndex: "term" },
          { title: t("来源"), dataIndex: "source", width: 100, render: (s: string) => (s === "STAT" ? <Tag color="blue">{t("统计")}</Tag> : <Tag>{t("运营")}</Tag>) },
          { title: t("排序"), dataIndex: "sort", width: 80 },
          { title: t("状态"), dataIndex: "status", width: 100, render: statusTag },
          {
            title: t("操作"),
            width: 150,
            render: (_, r) => (
              <Space>
                {r.source !== "STAT" && (
                  <Button type="link" size="small" onClick={() => open(r)}>
                    {t("编辑")}</Button>
                )}
                <Button
                  type="link"
                  size="small"
                  onClick={() =>
                    void save(() =>
                      adminApi.searchOpsUpdateHotTerm(r.id as string, { term: r.term, sort: r.sort, startAt: r.startAt, endAt: r.endAt, status: nextStatus(r.status), version: r.version }),
                    )
                  }
                >
                  {r.status === "ACTIVE" ? t("下线") : t("启用")}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <Drawer title={editing === "new" ? t("新建热搜词") : t("编辑热搜词")} open={editing !== null} onClose={() => setEditing(null)} destroyOnClose>
        <Form
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            const row = editing;
            const ok = await save(() =>
              row === "new" || row === null
                ? adminApi.searchOpsCreateHotTerm({ term: v.term, sort: v.sort, startAt: windowIso(v.startAt), endAt: windowIso(v.endAt), status: "ACTIVE" })
                : adminApi.searchOpsUpdateHotTerm(row.id as string, { term: v.term, sort: v.sort, startAt: windowIso(v.startAt), endAt: windowIso(v.endAt), status: row.status, version: row.version }),
            );
            if (ok) setEditing(null);
          }}
        >
          <Form.Item name="term" label={t("词")} rules={[{ required: true, message: t("请填写词") }]}>
            <Input />
          </Form.Item>
          <Form.Item name="sort" label={t("排序（小的优先）")} rules={[{ required: true, message: t("请填写排序") }]}>
            <InputNumber min={0} max={999} style={{ width: "100%" }} />
          </Form.Item>
          <Form.Item name="startAt" label={t("开始时间（可选）")}>
            <Input type="datetime-local" />
          </Form.Item>
          <Form.Item name="endAt" label={t("结束时间（可选）")}>
            <Input type="datetime-local" />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("保存")}</Button>
        </Form>
      </Drawer>
    </Space>
  );
}

function SuggestTab() {
  const save = useSave("search-ops-suggest");
  const { data, isLoading } = useQuery({ queryKey: ["search-ops-suggest"], queryFn: () => adminApi.searchOpsListSuggestTerms() });
  const [editing, setEditing] = useState<SearchOpsSuggestTerm | "new" | null>(null);
  const [form] = Form.useForm<{ term: string; action: string; targetCategoryId?: string; weight: number }>();
  const open = (r: SearchOpsSuggestTerm | "new") => {
    setEditing(r);
    form.setFieldsValue(
      r === "new" ? { term: "", action: "ADD", targetCategoryId: "", weight: 100 } : { term: r.term, action: r.action, targetCategoryId: r.targetCategoryId ?? "", weight: r.weight },
    );
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{t("“增加”的词每 5 分钟同步到联想索引（可立即同步），排在商品标题联想之前；“隐藏”最迟 1 分钟生效，也作用于商品标题产生的联想与热搜。")}</Typography.Text>
      <Space>
        <Button type="primary" onClick={() => open("new")}>
          {t("新建联想词")}</Button>
        <Button onClick={() => void save(() => adminApi.searchOpsSyncSuggestTerms(), t("已同步"))}>{t("立即同步")}</Button>
      </Space>
      <Table
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 404px)" }}
        loading={isLoading}
        dataSource={data ?? []}
        pagination={false}
        columns={[
          { title: t("词"), dataIndex: "term" },
          { title: t("动作"), dataIndex: "action", width: 90, render: (a: string) => (a === "HIDE" ? <Tag color="red">{t("隐藏")}</Tag> : <Tag color="blue">{t("增加")}</Tag>) },
          { title: t("直达前台类目"), dataIndex: "targetCategoryId", width: 140, render: (v?: string | null) => v ?? "—" },
          { title: t("权重"), dataIndex: "weight", width: 80 },
          { title: t("状态"), dataIndex: "status", width: 100, render: statusTag },
          {
            title: t("操作"),
            width: 150,
            render: (_, r) => (
              <Space>
                <Button type="link" size="small" onClick={() => open(r)}>
                  {t("编辑")}</Button>
                <Button
                  type="link"
                  size="small"
                  onClick={() =>
                    void save(() =>
                      adminApi.searchOpsUpdateSuggestTerm(r.id as string, { term: r.term, action: r.action, targetCategoryId: r.targetCategoryId, weight: r.weight, status: nextStatus(r.status), version: r.version }),
                    )
                  }
                >
                  {r.status === "ACTIVE" ? t("下线") : t("启用")}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <Drawer title={editing === "new" ? t("新建联想词") : t("编辑联想词")} open={editing !== null} onClose={() => setEditing(null)} destroyOnClose>
        <Form
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            const row = editing;
            const body = { term: v.term, action: v.action, targetCategoryId: v.targetCategoryId || undefined, weight: v.weight };
            const ok = await save(() =>
              row === "new" || row === null
                ? adminApi.searchOpsCreateSuggestTerm({ ...body, status: "ACTIVE" })
                : adminApi.searchOpsUpdateSuggestTerm(row.id as string, { ...body, status: row.status, version: row.version }),
            );
            if (ok) setEditing(null);
          }}
        >
          <Form.Item name="term" label={t("词")} rules={[{ required: true, message: t("请填写词") }]}>
            <Input />
          </Form.Item>
          <Form.Item name="action" label={t("动作")} rules={[{ required: true }]}>
            <Select
              aria-label={t("联想动作")}
              options={[
                { value: "ADD", label: t("增加") },
                { value: "HIDE", label: t("隐藏") },
              ]}
            />
          </Form.Item>
          <Form.Item name="targetCategoryId" label={t("直达前台类目 ID（可选）")}>
            <Input />
          </Form.Item>
          <Form.Item name="weight" label={t("权重（1–1000，越大越靠前）")} rules={[{ required: true, message: t("请填写权重") }]}>
            <InputNumber min={1} max={1000} style={{ width: "100%" }} />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("保存")}</Button>
        </Form>
      </Drawer>
    </Space>
  );
}
