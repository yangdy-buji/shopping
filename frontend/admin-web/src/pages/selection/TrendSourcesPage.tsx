import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, Form, Input, InputNumber, Modal, Segmented, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { METRIC_TYPE } from "./selectionUi";
import { selectionApi, type CollectRunView, type ImportRow, type SignalView, type SourceView, type UpdateSourceRequest } from "./selectionApi";
import { formatSiteTime } from "../../siteTime";

const COMPLIANCE_LABEL: Record<string, string> = {
  OFFICIAL_API: t("官方接口"),
  LICENSED_VENDOR: t("授权数据服务商"),
  OPERATOR_IMPORT: t("人工导入"),
};

const RUN_STATUS: Record<string, { color?: string; label: string }> = {
  SUCCEEDED: { color: "green", label: t("成功") },
  FAILED: { color: "red", label: t("失败") },
  SKIPPED: { color: "orange", label: t("跳过") },
};

/** 能力、采集阶段、信号类别、口径、失败分类：显示中文，未知值原样显示。 */
const CAPABILITY: Record<string, string> = {
  DISCOVER: t("发现新品"),
  VERIFY: t("热度验证"),
  TIME_SERIES: t("趋势曲线"),
  PRODUCT_HINTS: t("带商品线索"),
  INBOUND: t("人工导入"),
};
const SIGNAL_KIND: Record<string, string> = {
  KEYWORD: t("关键词"),
  PRODUCT_MENTION: t("商品提及"),
  VIDEO: t("测评视频"),
  RANKING_ITEM: t("榜单条目"),
  SEARCH_QUERY: t("站内搜索词"),
};
const ERROR_KIND: Record<string, string> = {
  FLAG_OFF: t("开关未开"),
  QUOTA_EXCEEDED: t("配额用尽"),
};
const lbl = (map: Record<string, string>, v?: string | null) => (v ? (map[v] ?? v) : "-");

/** 列表在视口内滚动、表头吸顶（页头 + 页签 + 分页约占 330px）。 */
const LIST_SCROLL = { x: "max-content", y: "calc(100vh - 314px)" } as const;
const listPagination = {
  pageSize: 20,
  showSizeChanger: true,
  hideOnSinglePage: false,
  showTotal: (n: number) => t("共 {{n}} 条", { n }),
};

const time = (v?: string | null) => (v ? formatSiteTime(v) : "-");
const dash = (v?: string | number | null) => (v === null || v === undefined || v === "" ? "-" : String(v));

function RunStatusTag({ status }: { status?: string | null }) {
  if (!status) return <>-</>;
  const s = RUN_STATUS[status];
  return <Tag color={s?.color}>{s?.label ?? status}</Tag>;
}

/** 只放行 https 证据链接（新窗口打开、不带来源页）。 */
function EvidenceLinks({ urls }: { urls: string[] }) {
  const safe = urls.filter((u) => /^https:\/\//i.test(u));
  if (!safe.length) return <>-</>;
  return (
    <Space direction="vertical" size={0}>
      {safe.map((u) => (
        <Typography.Link key={u} href={u} target="_blank" rel="noopener noreferrer" ellipsis style={{ maxWidth: 280 }}>
          {u}
        </Typography.Link>
      ))}
    </Space>
  );
}

/** 当前配置原样带回（合同字段不传会被清空），只改 patch 里的字段。 */
function updateBody(s: SourceView, patch: Partial<UpdateSourceRequest>): UpdateSourceRequest {
  return {
    version: s.version,
    enabled: s.enabled,
    complianceConfirmed: false,
    weight: s.weight,
    settings: null,
    contractNo: s.contractNo ?? null,
    contractExpiresAt: s.contractExpiresAt ?? null,
    ...patch,
  };
}

/** 启用确认：须勾选合规确认；授权数据服务商另须合同编号与到期日。 */
function EnableModal({ source, onClose, onSubmit }: { source: SourceView | null; onClose: () => void; onSubmit: (s: SourceView, body: UpdateSourceRequest) => Promise<boolean> }) {
  const [form] = Form.useForm<{
    contractNo?: string;
    contractExpiresAt?: string;
  }>();
  const [confirmed, setConfirmed] = useState(false);
  const [busy, setBusy] = useState(false);
  const licensed = source?.compliance === "LICENSED_VENDOR";
  const close = () => {
    setConfirmed(false);
    form.resetFields();
    onClose();
  };
  const submit = async () => {
    if (!source) return;
    const v = licensed ? await form.validateFields() : {};
    setBusy(true);
    try {
      const ok = await onSubmit(
        source,
        updateBody(source, {
          enabled: true,
          complianceConfirmed: true,
          ...(licensed
            ? {
                contractNo: v.contractNo?.trim() ?? null,
                contractExpiresAt: v.contractExpiresAt ?? null,
              }
            : {}),
        }),
      );
      if (ok) close();
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open={!!source} title={t("启用热度来源")} okText={t("启用")} okButtonProps={{ loading: busy, disabled: !confirmed }} onOk={submit} onCancel={close} destroyOnHidden>
      {source && (
        <Space direction="vertical" style={{ width: "100%" }}>
          <Typography.Text>
            {t("{{name}}（{{code}}）· 合规等级：{{compliance}}", {
              name: source.name,
              code: source.code,
              compliance: COMPLIANCE_LABEL[source.compliance] ?? source.compliance,
            })}
          </Typography.Text>
          <Typography.Text type="secondary">
            {t("数据最长保留 {{days}} 天", { days: source.dataRetentionDays })}
            {source.attributionRequired ? ` · ${t("展示须标注来源")}` : ""}
          </Typography.Text>
          {licensed && (
            <Form
              form={form}
              layout="vertical"
              initialValues={{
                contractNo: source.contractNo ?? undefined,
                contractExpiresAt: source.contractExpiresAt ?? undefined,
              }}
            >
              <Form.Item
                name="contractNo"
                label={t("合同编号")}
                rules={[
                  {
                    required: true,
                    whitespace: true,
                    message: t("请填写合同编号"),
                  },
                ]}
              >
                <Input />
              </Form.Item>
              <Form.Item name="contractExpiresAt" label={t("合同到期日")} rules={[{ required: true, message: t("请填写合同到期日") }]}>
                <Input type="date" />
              </Form.Item>
            </Form>
          )}
          <Checkbox checked={confirmed} onChange={(e) => setConfirmed(e.target.checked)}>
            {t("我已确认该来源的合规等级与数据使用条款")}
          </Checkbox>
        </Space>
      )}
    </Modal>
  );
}

/** 权重（0–10）：失焦或回车时保存。 */
function WeightCell({ source, disabled, onSave }: { source: SourceView; disabled: boolean; onSave: (s: SourceView, weight: number) => void }) {
  const [value, setValue] = useState<number | null>(source.weight);
  const commit = () => {
    if (value === null || Number(value) === Number(source.weight)) return;
    onSave(source, value);
  };
  return (
    <InputNumber
      size="small"
      aria-label={t("权重 {{code}}", { code: source.code })}
      min={0}
      max={10}
      step={0.1}
      value={value}
      disabled={disabled}
      onChange={(v) => setValue(v)}
      onBlur={commit}
      onPressEnter={commit}
      style={{ width: 80 }}
    />
  );
}

const HTTPS = /^https:\/\/\S+$/i;
const MAX_ROWS = 500;
type ImportMode = "rows" | "csv";

/**
 * 人工导入线索：默认逐行填写（关键词必填、链接须 https、备注可选，前端组装为 rows 提交）；
 * 成批的可切到「粘贴 CSV」（关键词,链接,备注；首行可以是表头 keyword,link,note）。同一行导入两次只入一次，最多 500 行。
 */
function ImportModal({ open, onClose, onDone }: { open: boolean; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ rows: ImportRow[] }>();
  const [mode, setMode] = useState<ImportMode>("rows");
  const [csv, setCsv] = useState("");
  const [busy, setBusy] = useState(false);
  const close = () => {
    form.resetFields();
    setCsv("");
    setMode("rows");
    onClose();
  };
  const submit = async () => {
    let body: { rows: ImportRow[] } | { csv: string };
    if (mode === "rows") {
      let v: { rows?: ImportRow[] };
      try {
        v = await form.validateFields();
      } catch {
        return;
      }
      const rows = (v.rows ?? [])
        .map((r) => ({
          keyword: (r?.keyword ?? "").trim(),
          link: r?.link?.trim() || null,
          note: r?.note?.trim() || null,
        }))
        .filter((r) => r.keyword);
      if (!rows.length) {
        message.warning(t("至少填写一行关键词"));
        return;
      }
      body = { rows };
    } else {
      body = { csv };
    }
    setBusy(true);
    try {
      const r = await selectionApi.importSignals(body);
      message.success(
        t("新增 {{imported}} 条，重复 {{duplicates}} 条，丢弃 {{rejected}} 条", {
          imported: r.imported,
          duplicates: r.duplicates,
          rejected: r.rejected,
        }),
      );
      onDone();
      close();
    } catch (e) {
      message.error(errorMessage(e, t("导入失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open={open}
      title={t("导入线索")}
      width={860}
      okText={t("导入")}
      okButtonProps={{ loading: busy, disabled: mode === "csv" && !csv.trim() }}
      onOk={() => void submit()}
      onCancel={close}
      destroyOnHidden
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <Segmented<ImportMode>
          value={mode}
          onChange={setMode}
          options={[
            { value: "rows", label: t("逐行填写") },
            { value: "csv", label: t("粘贴 CSV") },
          ]}
        />
        <Typography.Text type="secondary">{t("关键词必填，链接须 https；同一行导入两次只入一次，一次最多 500 行。")}</Typography.Text>
        {mode === "rows" ? (
          <Form form={form} layout="vertical" initialValues={{ rows: [{ keyword: "" }] }}>
            <Form.List name="rows">
              {(fields, { add, remove }) => (
                <>
                  <div
                    style={{
                      maxHeight: "50vh",
                      overflowY: "auto",
                      overflowX: "hidden",
                    }}
                  >
                    {fields.map((f, i) => (
                      <Space key={f.key} align="start" style={{ display: "flex" }}>
                        <Form.Item
                          name={[f.name, "keyword"]}
                          rules={[
                            {
                              required: true,
                              whitespace: true,
                              message: t("请填写关键词"),
                            },
                          ]}
                          style={{ marginBottom: 12 }}
                        >
                          <Input aria-label={t("关键词 {{n}}", { n: i + 1 })} placeholder={t("关键词")} maxLength={200} style={{ width: 220 }} />
                        </Form.Item>
                        <Form.Item
                          name={[f.name, "link"]}
                          rules={[
                            {
                              pattern: HTTPS,
                              message: t("链接须以 https:// 开头"),
                            },
                          ]}
                          style={{ marginBottom: 12 }}
                        >
                          <Input aria-label={t("链接 {{n}}", { n: i + 1 })} placeholder="https://" maxLength={1000} style={{ width: 300 }} />
                        </Form.Item>
                        <Form.Item name={[f.name, "note"]} style={{ marginBottom: 12 }}>
                          <Input aria-label={t("备注 {{n}}", { n: i + 1 })} placeholder={t("备注（可选）")} maxLength={500} style={{ width: 180 }} />
                        </Form.Item>
                        <Button type="link" danger onClick={() => remove(f.name)} disabled={fields.length <= 1}>
                          {t("删除")}
                        </Button>
                      </Space>
                    ))}
                  </div>
                  <Button type="dashed" block onClick={() => add({ keyword: "" })} disabled={fields.length >= MAX_ROWS}>
                    {t("+ 添加一行")}
                  </Button>
                </>
              )}
            </Form.List>
          </Form>
        ) : (
          <Space direction="vertical" size={8} style={{ width: "100%" }}>
            <Typography.Text type="secondary">{t("每行：关键词,链接,备注；首行可以是表头 keyword,link,note。")}</Typography.Text>
            <Input.TextArea
              aria-label={t("线索 CSV")}
              rows={10}
              value={csv}
              onChange={(e) => setCsv(e.target.value)}
              placeholder={"keyword,link,note\nstanding desk,https://example.com/a,"}
            />
          </Space>
        )}
      </Space>
    </Modal>
  );
}

/**
 * 智能选品 / 热度来源（平台 SPI 计划 X1 步骤 8，变更 platform-spi #614；选品页「注册与契约测试」）：自动列出已装配的提供方（平台默认与接入包）、
 * 合规等级与调度状态；启用须确认合规等级（授权数据服务商另须合同），可调权重；查看最近的采集记录与信号；人工导入线索。
 * 查看 selection:read，写操作 selection:manage；总开关 selection.enabled 关闭时只读。
 */
export function TrendSourcesPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canManage = perms.has("*") || perms.has("selection:manage");
  const [enabling, setEnabling] = useState<SourceView | null>(null);
  const [signalSource, setSignalSource] = useState<string | undefined>();
  const [importing, setImporting] = useState(false);
  const sources = useQuery({ meta: { silentError: true },
    queryKey: ["selection-sources"],
    queryFn: selectionApi.sources,
  });
  const runs = useQuery({ meta: { silentError: true },
    queryKey: ["selection-runs"],
    queryFn: () => selectionApi.runs(50),
  });
  const signals = useQuery({ meta: { silentError: true },
    queryKey: ["selection-signals", signalSource],
    queryFn: () => selectionApi.signals(signalSource, 50),
  });
  const readOnly = !sources.data?.enabled;
  const writable = canManage && !readOnly;
  const error = sources.error ?? runs.error ?? signals.error;

  const update = async (s: SourceView, body: UpdateSourceRequest) => {
    try {
      await selectionApi.updateSource(s.code, body);
      message.success(t("已保存"));
      return true;
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
      return false;
    } finally {
      void qc.invalidateQueries({ queryKey: ["selection-sources"] });
    }
  };

  const toggle = (s: SourceView, on: boolean) => {
    if (on) setEnabling(s);
    else void update(s, updateBody(s, { enabled: false }));
  };

  return (
    <Card
      title={t("热度来源")}
      extra={
        canManage && (
          <Button type="primary" disabled={readOnly} onClick={() => setImporting(true)}>
            {t("导入线索")}
          </Button>
        )
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {sources.data && !sources.data.enabled && <Alert type="warning" showIcon message={t("智能选品未开启（开关 selection.enabled），本页只读")} />}
        {error && <Alert type="error" showIcon message={errorMessage(error, t("加载失败"))} />}
        <Tabs
          items={[
            {
              key: "sources",
              label: t("来源"),
              forceRender: true,
              children: (
                <Table<SourceView>
                  size="small"
                  rowKey="code"
                  loading={sources.isLoading}
                  dataSource={sources.data?.sources ?? []}
                  pagination={false}
                  scroll={{ x: true }}
                  columns={[
                    {
                      title: t("来源"),
                      render: (_, s) => (
                        <Space direction="vertical" size={0}>
                          <span>{s.name}</span>
                          <Typography.Text type="secondary">{s.code}</Typography.Text>
                        </Space>
                      ),
                    },
                    {
                      title: t("类型"),
                      render: (_, s) => (
                        <Space size={4}>
                          <span>{s.platformDefault ? t("平台默认") : t("接入包")}</span>
                          {!s.installed && <Tag color="red">{t("未装配")}</Tag>}
                        </Space>
                      ),
                    },
                    {
                      title: t("能力"),
                      render: (_, s) => (
                        <Space size={[4, 4]} wrap>
                          {(s.capabilities ?? []).map((c) => (
                            <Tag key={c}>{CAPABILITY[c] ?? c}</Tag>
                          ))}
                        </Space>
                      ),
                    },
                    {
                      title: t("合规等级"),
                      render: (_, s) => COMPLIANCE_LABEL[s.compliance] ?? s.compliance,
                    },
                    {
                      title: t("可调度"),
                      render: (_, s) =>
                        s.compliance === "OPERATOR_IMPORT" ? (
                          <Typography.Text type="secondary">{t("不参与定时采集")}</Typography.Text>
                        ) : s.schedulable ? (
                          <Tag color="green">{t("是")}</Tag>
                        ) : (
                          <Tag>{t("否")}</Tag>
                        ),
                    },
                    {
                      title: t("权重"),
                      render: (_, s) => (
                        <WeightCell key={`${s.code}-${s.version}`} source={s} disabled={!writable} onSave={(src, weight) => void update(src, updateBody(src, { weight }))} />
                      ),
                    },
                    {
                      title: t("最近运行"),
                      render: (_, s) =>
                        s.lastRunAt || s.lastStatus ? (
                          <Space direction="vertical" size={0}>
                            <span>
                              {time(s.lastRunAt)} <RunStatusTag status={s.lastStatus} />
                            </span>
                            {s.lastError && <Typography.Text type="danger">{s.lastError}</Typography.Text>}
                          </Space>
                        ) : (
                          "-"
                        ),
                    },
                    {
                      title: t("合同到期"),
                      render: (_, s) =>
                        s.contractExpiresAt ? (
                          <Space direction="vertical" size={0}>
                            <Typography.Text type={s.contractExpiringSoon ? "danger" : undefined}>
                              {s.contractExpiresAt}
                              {s.contractExpiringSoon ? ` ${t("（30 天内到期）")}` : ""}
                            </Typography.Text>
                            {s.contractNo && <Typography.Text type="secondary">{s.contractNo}</Typography.Text>}
                          </Space>
                        ) : (
                          "-"
                        ),
                    },
                    {
                      title: t("启用"),
                      render: (_, s) => (
                        <Switch
                          size="small"
                          aria-label={t("启用 {{code}}", { code: s.code })}
                          checked={s.enabled}
                          disabled={!writable || (!s.enabled && !s.installed)}
                          onChange={(on) => toggle(s, on)}
                        />
                      ),
                    },
                  ]}
                />
              ),
            },
            {
              key: "runs",
              label: t("采集记录"),
              forceRender: true,
              children: (
                <Table<CollectRunView>
                  size="middle"
                  sticky={{ offsetHeader: 56 }}
                  rowKey={(r) => `${r.bizDate}|${r.sourceCode}|${r.phase}`}
                  loading={runs.isLoading}
                  dataSource={runs.data ?? []}
                  pagination={listPagination}
                  scroll={LIST_SCROLL}
                  columns={[
                    { title: t("业务日"), dataIndex: "bizDate" },
                    { title: t("来源"), dataIndex: "sourceCode" },
                    {
                      title: t("阶段"),
                      render: (_, r) => lbl(CAPABILITY, r.phase),
                    },
                    {
                      title: t("状态"),
                      render: (_, r) => <RunStatusTag status={r.status} />,
                    },
                    {
                      title: t("条数"),
                      dataIndex: "signalCount",
                      align: "right" as const,
                    },
                    {
                      title: t("失败分类"),
                      render: (_, r) => lbl(ERROR_KIND, r.errorKind),
                    },
                    {
                      title: t("次数"),
                      dataIndex: "attempts",
                      align: "right" as const,
                    },
                    {
                      title: t("完成时间"),
                      render: (_, r) => time(r.finishedAt),
                    },
                  ]}
                />
              ),
            },
            {
              key: "signals",
              label: t("最近信号"),
              forceRender: true,
              children: (
                <Space direction="vertical" size={16} style={{ width: "100%" }}>
                  <Select
                    aria-label={t("按来源筛选")}
                    allowClear
                    placeholder={t("全部来源")}
                    value={signalSource}
                    onChange={(v) => setSignalSource(v)}
                    options={(sources.data?.sources ?? []).map((s) => ({
                      value: s.code,
                      label: `${s.name}（${s.code}）`,
                    }))}
                    style={{ width: 200 }}
                  />
                  <Table<SignalView>
                    size="middle"
                    sticky={{ offsetHeader: 56 }}
                    rowKey="id"
                    loading={signals.isLoading}
                    dataSource={signals.data ?? []}
                    pagination={listPagination}
                    scroll={{ x: "max-content", y: "calc(100vh - 364px)" }}
                    columns={[
                      { title: t("主题"), dataIndex: "subject" },
                      { title: t("来源"), dataIndex: "sourceCode" },
                      {
                        title: t("类别"),
                        render: (_, s) => lbl(SIGNAL_KIND, s.kind),
                      },
                      {
                        title: t("口径"),
                        render: (_, s) => lbl(METRIC_TYPE, s.metricType),
                      },
                      {
                        title: t("原始值"),
                        render: (_, s) => dash(s.rawValue),
                        align: "right" as const,
                      },
                      {
                        title: t("证据链接"),
                        render: (_, s) => <EvidenceLinks urls={s.evidenceUrls ?? []} />,
                      },
                      {
                        title: t("观察时间"),
                        render: (_, s) => time(s.observedAt),
                      },
                    ]}
                  />
                </Space>
              ),
            },
          ]}
        />
        <ImportModal open={importing} onClose={() => setImporting(false)} onDone={() => void qc.invalidateQueries({ queryKey: ["selection-signals"] })} />
        <EnableModal source={enabling} onClose={() => setEnabling(null)} onSubmit={update} />
      </Space>
    </Card>
  );
}
