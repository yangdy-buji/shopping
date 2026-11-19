import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, Form, Input, InputNumber, Modal, Select, Space, Switch, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { selectionApi, type CollectRunView, type SignalView, type SourceView, type UpdateSourceRequest } from "./selectionApi";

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

const time = (v?: string | null) => (v ? new Date(v).toLocaleString("zh-CN") : "-");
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
  const [form] = Form.useForm<{ contractNo?: string; contractExpiresAt?: string }>();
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
          ...(licensed ? { contractNo: v.contractNo?.trim() ?? null, contractExpiresAt: v.contractExpiresAt ?? null } : {}),
        }),
      );
      if (ok) close();
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open={!!source}
      title={t("启用热度来源")}
      okText={t("启用")}
      okButtonProps={{ loading: busy, disabled: !confirmed }}
      onOk={submit}
      onCancel={close}
      destroyOnHidden
    >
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
              initialValues={{ contractNo: source.contractNo ?? undefined, contractExpiresAt: source.contractExpiresAt ?? undefined }}
            >
              <Form.Item name="contractNo" label={t("合同编号")} rules={[{ required: true, whitespace: true, message: t("请填写合同编号") }]}>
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

/** 人工导入线索：粘贴 CSV（关键词,链接,备注；首行可以是表头 keyword,link,note）。 */
function ImportCard({ canManage, readOnly, onDone }: { canManage: boolean; readOnly: boolean; onDone: () => void }) {
  const { message } = App.useApp();
  const [csv, setCsv] = useState("");
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    setBusy(true);
    try {
      const r = await selectionApi.importSignals({ csv });
      message.success(t("新增 {{imported}} 条，重复 {{duplicates}} 条，丢弃 {{rejected}} 条", { imported: r.imported, duplicates: r.duplicates, rejected: r.rejected }));
      setCsv("");
      onDone();
    } catch (e) {
      message.error(errorMessage(e, t("导入失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Card size="small" title={t("人工导入线索")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        <Typography.Text type="secondary">
          {t("每行：关键词,链接,备注；首行可以是表头 keyword,link,note。关键词必填，链接须 https，同一行导入两次只入一次，最多 500 行。")}
        </Typography.Text>
        <Input.TextArea
          aria-label={t("线索 CSV")}
          rows={5}
          value={csv}
          onChange={(e) => setCsv(e.target.value)}
          disabled={!canManage || readOnly}
          placeholder={"keyword,link,note\nstanding desk,https://example.com/a,"}
        />
        {canManage && (
          <Button type="primary" loading={busy} disabled={readOnly || !csv.trim()} onClick={submit}>
            {t("导入")}
          </Button>
        )}
      </Space>
    </Card>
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
  const sources = useQuery({ queryKey: ["selection-sources"], queryFn: selectionApi.sources });
  const runs = useQuery({ queryKey: ["selection-runs"], queryFn: () => selectionApi.runs(50) });
  const signals = useQuery({ queryKey: ["selection-signals", signalSource], queryFn: () => selectionApi.signals(signalSource, 50) });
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
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Typography.Title level={4} style={{ margin: 0 }}>
        {t("热度来源")}
      </Typography.Title>
      {sources.data && !sources.data.enabled && <Alert type="warning" showIcon message={t("智能选品未开启（开关 selection.enabled），本页只读")} />}
      {error && <Alert type="error" showIcon message={errorMessage(error, t("加载失败"))} />}
      <Card size="small" title={t("来源")}>
        <Table<SourceView>
          size="small"
          rowKey="code"
          loading={sources.isLoading}
          dataSource={sources.data?.sources ?? []}
          pagination={false}
          scroll={{ x: true }}
          columns={[
            { title: "code", dataIndex: "code" },
            { title: t("名称"), dataIndex: "name" },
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
                    <Tag key={c}>{c}</Tag>
                  ))}
                </Space>
              ),
            },
            { title: t("合规等级"), render: (_, s) => COMPLIANCE_LABEL[s.compliance] ?? s.compliance },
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
              render: (_, s) => <WeightCell key={`${s.code}-${s.version}`} source={s} disabled={!writable} onSave={(src, weight) => void update(src, updateBody(src, { weight }))} />,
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
      </Card>
      <Card size="small" title={t("采集记录")}>
        <Table<CollectRunView>
          size="small"
          rowKey={(r) => `${r.bizDate}|${r.sourceCode}|${r.phase}`}
          loading={runs.isLoading}
          dataSource={runs.data ?? []}
          pagination={{ pageSize: 20, hideOnSinglePage: true }}
          scroll={{ x: true }}
          columns={[
            { title: t("业务日"), dataIndex: "bizDate" },
            { title: t("来源"), dataIndex: "sourceCode" },
            { title: t("阶段"), dataIndex: "phase" },
            { title: t("状态"), render: (_, r) => <RunStatusTag status={r.status} /> },
            { title: t("条数"), dataIndex: "signalCount", align: "right" as const },
            { title: t("失败分类"), render: (_, r) => dash(r.errorKind) },
            { title: t("次数"), dataIndex: "attempts", align: "right" as const },
            { title: t("完成时间"), render: (_, r) => time(r.finishedAt) },
          ]}
        />
      </Card>
      <Card
        size="small"
        title={t("最近信号")}
        extra={
          <Select
            aria-label={t("按来源筛选")}
            allowClear
            placeholder={t("全部来源")}
            value={signalSource}
            onChange={(v) => setSignalSource(v)}
            options={(sources.data?.sources ?? []).map((s) => ({ value: s.code, label: s.code }))}
            style={{ width: 180 }}
          />
        }
      >
        <Table<SignalView>
          size="small"
          rowKey="id"
          loading={signals.isLoading}
          dataSource={signals.data ?? []}
          pagination={{ pageSize: 20, hideOnSinglePage: true }}
          scroll={{ x: true }}
          columns={[
            { title: t("主题"), dataIndex: "subject" },
            { title: t("来源"), dataIndex: "sourceCode" },
            { title: t("类别"), dataIndex: "kind" },
            { title: t("口径"), dataIndex: "metricType" },
            { title: t("原始值"), render: (_, s) => dash(s.rawValue), align: "right" as const },
            { title: t("证据链接"), render: (_, s) => <EvidenceLinks urls={s.evidenceUrls ?? []} /> },
            { title: t("观察时间"), render: (_, s) => time(s.observedAt) },
          ]}
        />
      </Card>
      <ImportCard canManage={canManage} readOnly={readOnly} onDone={() => void qc.invalidateQueries({ queryKey: ["selection-signals"] })} />
      <EnableModal source={enabling} onClose={() => setEnabling(null)} onSubmit={update} />
    </Space>
  );
}
