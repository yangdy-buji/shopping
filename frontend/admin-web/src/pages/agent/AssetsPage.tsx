import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, Form, Input, Modal, Select, Space, Switch, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { type Asset, type ContentCheck, LICENSE_SCOPES, type LicenseScope, agentApi } from "./agentApi";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string) => (v ? formatSiteTime(v) : "-");

/** 来源筛选：值是后端的来源前缀（以“:”结尾按前缀匹配，否则精确匹配，见 AssetApi 的 SOURCE_*）。 */
const SOURCE_OPTIONS = [
  { value: "SUPPLIER:", label: t("供应商") },
  { value: "OWN", label: t("自有") },
  { value: "PARTNER", label: t("合作方") },
  { value: "UGC:", label: t("用户内容") },
];

const scopeLabel = (s: string) =>
  ({ SITE: t("站内商品页"), SOCIAL_ORGANIC: t("社媒发帖"), SOCIAL_PAID: t("社媒广告"), FEED: t("商品 feed") })[s] ?? s;

/** 内容红线检查：粘贴文案，列出命中位置与原因（违禁词、功效宣称；开关 agent.content-guard 打开时加内容红线）。 */
function ContentCheckCard() {
  const { message } = App.useApp();
  const [text, setText] = useState("");
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<ContentCheck | null>(null);
  const run = async () => {
    setBusy(true);
    try {
      setResult(await agentApi.contentCheck(text));
    } catch (e) {
      message.error(errorMessage(e, t("检查失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Card size="small" title={t("内容红线检查")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        <Input.TextArea
          aria-label={t("要检查的文案")}
          rows={3}
          value={text}
          maxLength={20000}
          onChange={(e) => setText(e.target.value)}
          placeholder="Made in USA, FDA approved, today only..."
        />
        <Button type="primary" loading={busy} disabled={!text.trim()} onClick={run}>
          {t("检查")}
        </Button>
        {result && (
          <Space direction="vertical" style={{ width: "100%" }}>
            {result.passed ? (
              <Tag color="green">{t("通过")}</Tag>
            ) : (
              <Tag color="red">{t("未通过：{{value}} 处", { value: result.violations?.length ?? 0 })}</Tag>
            )}
            {!result.redLinesApplied && (
              <Typography.Text type="secondary">{t("内容红线未开启（开关 agent.content-guard），只查了违禁词与功效宣称。")}</Typography.Text>
            )}
            {(result.violations ?? []).map((v, i) => (
              <Typography.Text key={`${v.start}-${i}`}>
                <Tag>{v.code}</Tag>
                <Typography.Text mark>{v.matched}</Typography.Text> {v.message}
              </Typography.Text>
            ))}
          </Space>
        )}
      </Space>
    </Card>
  );
}

type LicenseForm = { licenseScopes: LicenseScope[]; licenseNote?: string; revoked: boolean };

/** 改授权范围：涉及版权，提交前二次确认；返回受影响的引用（帖子变体等）。 */
function LicenseModal({ asset, onClose, onDone }: { asset: Asset | null; onClose: () => void; onDone: () => void }) {
  const { message, modal } = App.useApp();
  const [form] = Form.useForm<LicenseForm>();
  const [busy, setBusy] = useState(false);
  const save = async (v: LicenseForm) => {
    if (!asset) return;
    setBusy(true);
    try {
      const r = await agentApi.setLicense(asset.assetId ?? "", {
        licenseScopes: v.licenseScopes ?? [],
        licenseNote: v.licenseNote,
        revoked: v.revoked ?? false,
        version: asset.version ?? 0,
      });
      const n = r.affected?.length ?? 0;
      message.success(n > 0 ? t("已保存，{{value}} 处引用不再被授权", { value: n }) : t("已保存"));
      onDone();
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    } finally {
      setBusy(false);
    }
  };
  const submit = async () => {
    const v = await form.validateFields();
    modal.confirm({
      title: t("确认修改授权范围？"),
      content: t("授权范围涉及版权：请确认已核实供应商协议或授权依据，并写在授权依据里。"),
      okText: t("确认修改"),
      onOk: () => save(v),
    });
  };
  return (
    <Modal
      open={asset !== null}
      title={t("修改授权范围")}
      okText={t("保存")}
      okButtonProps={{ loading: busy }}
      onOk={submit}
      onCancel={onClose}
      destroyOnHidden
    >
      {asset && (
        <Form
          form={form}
          layout="vertical"
          initialValues={{ licenseScopes: asset.licenseScopes ?? [], licenseNote: asset.licenseNote, revoked: asset.status === "REVOKED" }}
        >
          <Form.Item name="licenseScopes" label={t("授权范围")}>
            <Checkbox.Group options={LICENSE_SCOPES.map((s) => ({ value: s, label: scopeLabel(s) }))} />
          </Form.Item>
          <Form.Item name="licenseNote" label={t("授权依据")} rules={[{ max: 512 }]}>
            <Input.TextArea rows={2} />
          </Form.Item>
          <Form.Item name="revoked" label={t("撤销授权")} valuePropName="checked">
            <Switch />
          </Form.Item>
        </Form>
      )}
    </Modal>
  );
}

/**
 * 营销与导购 / 素材库（平台 SPI 计划 G1；引流页「AI 内容生成」素材授权、评审页 A8）：供应链入库的货源图片缺省只许站内（待定 G1-2），
 * 运营确认授权后改授权范围；帖子只能引用授权含社媒的素材。上方是内容红线检查。
 */
export function AssetsPage() {
  const qc = useQueryClient();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canEdit = perms.has("*") || perms.has("agent:asset");
  const [source, setSource] = useState("");
  const [status, setStatus] = useState<string | undefined>();
  const [scope, setScope] = useState<string | undefined>();
  const [page, setPage] = useState(1);
  const [editing, setEditing] = useState<Asset | null>(null);
  const key = ["agent-assets", source, status, scope, page];
  const list = useQuery({ meta: { silentError: true }, queryKey: key, queryFn: () => agentApi.assets({ source, status, scope, page, size: 20 }) });
  return (
    <Card title={t("素材库")}>
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <FeatureOffNotice
          items={[
            { flags: ["agent.assets"], message: t("素材库未开启（开关 agent.assets）：素材照常登记与编辑，但发帖等引用素材时一律不可用") },
          ]}
        />
        <ContentCheckCard />
        <Space wrap>
          <Select
            aria-label={t("来源")}
            allowClear
            placeholder={t("全部来源")}
            style={{ width: 200 }}
            value={source || undefined}
            onChange={(v?: string) => {
              setSource(v ?? "");
              setPage(1);
            }}
            options={SOURCE_OPTIONS}
          />
          <Select
            aria-label={t("状态")}
            allowClear
            placeholder={t("状态")}
            style={{ width: 200 }}
            value={status}
            onChange={(v) => {
              setStatus(v);
              setPage(1);
            }}
            options={[
              { value: "ACTIVE", label: t("有效") },
              { value: "REVOKED", label: t("已撤销") },
            ]}
          />
          <Select
            aria-label={t("授权范围")}
            allowClear
            placeholder={t("授权范围")}
            style={{ width: 200 }}
            value={scope}
            onChange={(v) => {
              setScope(v);
              setPage(1);
            }}
            options={LICENSE_SCOPES.map((s) => ({ value: s, label: scopeLabel(s) }))}
          />
        </Space>
        {list.error && <Alert type="error" showIcon message={errorMessage(list.error, t("加载失败"))} />}
        <Table<Asset>
          size="middle"
          sticky={{ offsetHeader: 56 }}
          rowKey="assetId"
          loading={list.isLoading}
          dataSource={list.data?.items ?? []}
          pagination={{ current: page, pageSize: 20, total: list.data?.total ?? 0, onChange: setPage, showTotal: (n) => t("共 {{n}} 条", { n }) }}
          scroll={{ x: "max-content", y: "calc(100vh - 530px)" }}
          columns={[
            { title: "ID", dataIndex: "assetId" },
            {
              title: t("素材"),
              render: (_, a) =>
                a.sourceUrl ? (
                  <Typography.Link href={a.sourceUrl} target="_blank" rel="noreferrer" ellipsis style={{ maxWidth: 260 }}>
                    {a.sourceUrl}
                  </Typography.Link>
                ) : (
                  <Typography.Text code>{a.s3Key}</Typography.Text>
                ),
            },
            { title: t("来源"), render: (_, a) => (a.sourceRef ? `${a.source} · ${a.sourceRef}` : a.source) },
            {
              title: t("授权范围"),
              render: (_, a) => (a.licenseScopes ?? []).map((s) => <Tag key={s}>{scopeLabel(s)}</Tag>),
            },
            {
              title: t("状态"),
              render: (_, a) => (a.status === "ACTIVE" ? <Tag color="green">{t("有效")}</Tag> : <Tag color="red">{t("已撤销")}</Tag>),
            },
            { title: t("引用"), dataIndex: "usageCount", align: "right" as const },
            { title: t("登记时间"), render: (_, a) => time(a.createdAt) },
            {
              title: t("操作"),
              render: (_, a) =>
                canEdit ? (
                  <Button type="link" size="small" onClick={() => setEditing(a)}>
                    {t("改授权")}
                  </Button>
                ) : null,
            },
          ]}
        />
        <LicenseModal
          asset={editing}
          onClose={() => setEditing(null)}
          onDone={() => {
            setEditing(null);
            void qc.invalidateQueries({ queryKey: ["agent-assets"] });
          }}
        />
      </Space>
    </Card>
  );
}
