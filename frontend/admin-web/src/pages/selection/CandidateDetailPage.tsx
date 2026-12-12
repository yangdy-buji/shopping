import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  Alert,
  App,
  Button,
  Card,
  Checkbox,
  Col,
  Form,
  Input,
  InputNumber,
  Result,
  Row,
  Space,
  Spin,
  Table,
  Tabs,
  Tag,
  Tooltip,
  Typography,
} from "antd";
import { useRef, useState } from "react";
import { Link, useParams } from "react-router";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import {
  selectionApi,
  type CandidateWorkspace,
  type DecideRequest,
  type EvidenceView,
  type ListingPreview,
  type SiblingView,
} from "./selectionApi";
import {
  DECISION,
  Dimensions,
  FILTER,
  https,
  LabelTag,
  METRIC_TYPE,
  money,
  NOTE,
  pct,
  REJECT_REASONS,
  score,
  Thumb,
  time,
} from "./selectionUi";
import {
  COMPLIANCE_FLAG,
  PRICE_DEBOUNCE_MS,
  type PreviewForm,
  toForm,
  toContent,
  CANDIDATE_STATUS,
  CategoryPicker,
  Links,
  PriceCheckPanel,
  RejectModal,
  ListingProgress,
  CostBreakdown,
  AiReport,
} from "./candidateParts";

function Workspace({ candidateId, ws, canManage }: { candidateId: string; ws: CandidateWorkspace; canManage: boolean }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [form] = Form.useForm<PreviewForm>();
  const [preview, setPreview] = useState<ListingPreview>(ws.preview);
  const currency = preview.price?.currency ?? "USD";
  const initial = toForm(ws.preview);
  const [checkAmount, setCheckAmount] = useState<string | null>(initial.price ? initial.price.toFixed(2) : null);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const [busy, setBusy] = useState<string | null>(null);
  const [rejecting, setRejecting] = useState(false);
  const confirmed = Form.useWatch("complianceConfirmed", form);
  const images = Form.useWatch("imageUrls", form) as string[] | undefined;
  const flags = preview.complianceFlags ?? [];
  const d = ws.detail;
  const r = d.latest;

  const refresh = () => qc.invalidateQueries({ queryKey: ["selection-candidate", candidateId] });

  const onPrice = (v: number | null) => {
    clearTimeout(timer.current);
    timer.current = setTimeout(() => setCheckAmount(v !== null && v !== undefined && v > 0 ? Number(v).toFixed(2) : null), PRICE_DEBOUNCE_MS);
  };

  const draft = async () => {
    setBusy("draft");
    try {
      const p = await selectionApi.generateDraft(candidateId);
      setPreview(p);
      const v = toForm(p);
      form.setFieldsValue(v);
      setCheckAmount(v.price ? v.price.toFixed(2) : null);
      message.success(t("已生成文案草稿"));
    } catch (e) {
      message.error(errorMessage(e, t("生成失败")));
    } finally {
      setBusy(null);
    }
  };

  const decide = async (body: DecideRequest, key: string) => {
    setBusy(key);
    try {
      const res = await selectionApi.decide(candidateId, body);
      if (res.submission && res.submission.status !== "EXECUTED") {
        message.success(t("已提交到「待我处理」，批准后开始上架"));
      } else {
        message.success(t("已提交：{{decision}}", { decision: DECISION[body.decision] ?? body.decision }));
      }
      setRejecting(false);
      void refresh();
      void qc.invalidateQueries({ queryKey: ["selection-today"] });
      void qc.invalidateQueries({ queryKey: ["selection-listings"] });
    } catch (e) {
      message.error(errorMessage(e, t("提交失败")));
    } finally {
      setBusy(null);
    }
  };

  const list = async () => {
    let v: PreviewForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    if (v.price === null || v.price === undefined) return;
    await decide({ decision: "LIST", content: toContent(v, preview), price: { amount: Number(v.price).toFixed(2), currency }, stockCap: v.stockCap }, "LIST");
  };

  const retry = async (decisionId: string, withContent: boolean) => {
    try {
      const content = withContent ? toContent(await form.validateFields(), preview) : null;
      await selectionApi.retry(decisionId, { content });
      message.success(t("已重新提交上架流程"));
      void refresh();
      void qc.invalidateQueries({ queryKey: ["selection-listings"] });
    } catch (e) {
      if (e && typeof e === "object" && "errorFields" in e) return;
      message.error(errorMessage(e, t("重试失败")));
    }
  };

  const listBlocked = !ws.listingEnabled
    ? t("一键上架未开启，只能观察 / 驳回")
    : !ws.gatewayEnabled
      ? t("动作网关未开启，「通过并上架」暂不可用")
      : ws.pendingInboxItemId
        ? t("已提交到「待我处理」，等待批准")
        : !ws.decidable
          ? t("该候选已有进行中的决定或不能上架")
          : flags.length && !confirmed
            ? t("请先勾选合规确认")
            : null;
  const decided = !ws.decidable;
  const evidenceTable = (
    <Table<EvidenceView>
      size="small"
      rowKey={(e) => `${e.sourceCode}|${e.bizDate}|${e.subject}|${e.metricType}`}
      dataSource={ws.evidence ?? []}
      pagination={{ pageSize: 10, hideOnSinglePage: true }}
      scroll={{ x: true }}
      columns={[
        { title: t("来源"), dataIndex: "sourceCode" },
        { title: t("业务日"), dataIndex: "bizDate" },
        { title: t("主题"), dataIndex: "subject" },
        { title: t("口径"), render: (_, e) => METRIC_TYPE[e.metricType] ?? e.metricType },
        { title: t("强度"), render: (_, e) => score(e.strength), align: "right" as const },
        { title: t("证据链接"), render: (_, e) => <Links urls={e.evidenceUrls ?? []} /> },
      ]}
    />
  );
  const siblingTable = (
    <Table<SiblingView>
      size="small"
      rowKey="candidateId"
      dataSource={ws.siblings ?? []}
      pagination={false}
      scroll={{ x: true }}
      columns={[
        { title: t("名次"), render: (_, s) => s.rank ?? "-" },
        { title: t("货源图"), render: (_, s) => <Thumb url={s.imageUrl} /> },
        { title: t("标题"), render: (_, s) => s.title ?? "-" },
        { title: t("货源价"), render: (_, s) => money(s.sourceCost), align: "right" as const },
        { title: t("运费"), render: (_, s) => money(s.shippingCost), align: "right" as const },
        { title: t("建议价"), render: (_, s) => money(s.suggestedPrice), align: "right" as const },
        { title: t("毛利率"), render: (_, s) => pct(s.marginRate), align: "right" as const },
        { title: t("综合分"), render: (_, s) => score(s.total), align: "right" as const },
        { title: t("状态"), render: (_, s) => <LabelTag map={CANDIDATE_STATUS} value={s.status} /> },
      ]}
    />
  );

  return (
    <Card
      title={
        <Space wrap>
          {r?.title ?? t("候选详情")}
          {d.topicName && <Tag color="blue">{d.topicName}</Tag>}
          <LabelTag map={CANDIDATE_STATUS} value={d.status} />
          {r && <Typography.Text type="secondary">{t("名次 {{rank}} · 综合分 {{score}}", { rank: r.rank, score: score(r.total) })}</Typography.Text>}
        </Space>
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {!ws.listingEnabled && <Alert type="info" showIcon message={t("一键上架未开启，只能观察 / 驳回")} />}
        {ws.pendingInboxItemId && <Alert type="info" showIcon message={t("已提交到「待我处理」，等待批准")} action={<Link to="/agent/inbox">{t("去处理")}</Link>} />}
        {ws.lastDecision && (
          <Alert
            type={ws.lastDecision.decision === "REJECT" ? "warning" : "info"}
            showIcon
            message={t("最近一次决定：{{decision}}（{{time}}）", { decision: DECISION[ws.lastDecision.decision] ?? ws.lastDecision.decision, time: time(ws.lastDecision.decidedAt) })}
            description={
              [
                ws.lastDecision.reasonCode ? (REJECT_REASONS.find((x) => x.value === ws.lastDecision?.reasonCode)?.label ?? ws.lastDecision.reasonCode) : null,
                ws.lastDecision.note,
                ws.lastDecision.watchUntil ? t("观察到 {{date}}", { date: ws.lastDecision.watchUntil }) : null,
              ]
                .filter(Boolean)
                .join(" · ") || undefined
            }
          />
        )}

        <Card
          size="small"
          title={t("上架预览")}
          extra={
            canManage && (
              <Button loading={busy === "draft"} disabled={!!busy || decided} onClick={() => void draft()}>
                {t("生成 AI 文案")}
              </Button>
            )
          }
        >
          <Form<PreviewForm> form={form} layout="vertical" initialValues={initial} disabled={!canManage}>
            <Row gutter={16}>
              <Col xs={24} lg={14}>
                <Form.Item name="title" label={t("标题")} rules={[{ required: true, whitespace: true, message: t("请填写标题") }]}>
                  <Input maxLength={200} showCount />
                </Form.Item>
                <Form.List
                  name="features"
                  rules={[
                    {
                      validator: async (_, v: string[] | undefined) => {
                        const n = (v ?? []).filter((x) => x?.trim()).length;
                        if (n < 3 || n > 7) throw new Error(t("卖点须 3–7 条"));
                      },
                    },
                  ]}
                >
                  {(fields, { add, remove }, { errors }) => (
                    <Form.Item label={t("卖点（3–7 条）")} required>
                      {fields.map((f, i) => (
                        <Space key={f.key} style={{ display: "flex", marginBottom: 8 }} align="start">
                          <Form.Item name={f.name} noStyle>
                            <Input aria-label={t("卖点 {{n}}", { n: i + 1 })} style={{ width: 460, maxWidth: "70vw" }} maxLength={250} />
                          </Form.Item>
                          <Button onClick={() => remove(f.name)} disabled={fields.length <= 1}>
                            {t("删除")}
                          </Button>
                        </Space>
                      ))}
                      <Button type="dashed" onClick={() => add("")} disabled={fields.length >= 7}>
                        {t("添加卖点")}
                      </Button>
                      <Form.ErrorList errors={errors} />
                    </Form.Item>
                  )}
                </Form.List>
                <Form.Item name="description" label={t("描述")} rules={[{ required: true, whitespace: true, message: t("请填写描述") }]}>
                  <Input.TextArea rows={5} />
                </Form.Item>
                <Form.Item name="imageUrls" label={t("图片（勾选顺序按货源图，第一张为主图）")} rules={[{ required: true, type: "array", min: 1, message: t("至少选一张图片") }]}>
                  <Checkbox.Group style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
                    {(preview.sourceImages ?? []).filter(https).map((u) => (
                      <Checkbox key={u} value={u}>
                        <Space direction="vertical" size={0} align="center">
                          <Thumb url={u} size={72} />
                          {images?.length && preview.sourceImages.filter((x) => images.includes(x))[0] === u ? <Tag color="blue">{t("主图")}</Tag> : null}
                        </Space>
                      </Checkbox>
                    ))}
                  </Checkbox.Group>
                </Form.Item>
              </Col>
              <Col xs={24} lg={10}>
                <Form.Item label={t("类目")} extra={preview.categoryPath ?? undefined}>
                  <Form.Item name="categoryId" noStyle>
                    <CategoryPicker />
                  </Form.Item>
                </Form.Item>
                <Form.Item name="brand" label={t("品牌")} extra={t("没有品牌填 Generic")}>
                  <Input placeholder="Generic" />
                </Form.Item>
                <Form.Item name="price" label={t("售价（{{currency}}）", { currency })} rules={[{ required: true, message: t("请填写售价") }]}>
                  <InputNumber aria-label={t("售价")} min={0.01} step={0.5} precision={2} style={{ width: 160 }} onChange={(v) => onPrice(v as number | null)} />
                </Form.Item>
                <div style={{ marginBottom: 16 }}>
                  <PriceCheckPanel candidateId={candidateId} amount={checkAmount} currency={currency} />
                </div>
                <Form.Item name="stockCap" label={t("库存上限（1–{{max}}）", { max: preview.maxStockCap })} rules={[{ required: true, message: t("请填写库存上限") }]}>
                  <InputNumber aria-label={t("库存上限")} min={1} max={Math.max(1, preview.maxStockCap)} precision={0} style={{ width: 160 }} />
                </Form.Item>
                <Form.Item label={t("预计送达")}>
                  <Typography.Text>
                    {preview.deliveryMinDays !== null && preview.deliveryMinDays !== undefined && preview.deliveryMaxDays !== null && preview.deliveryMaxDays !== undefined
                      ? t("{{min}}–{{max}} 天", { min: preview.deliveryMinDays, max: preview.deliveryMaxDays })
                      : "-"}
                  </Typography.Text>
                </Form.Item>
                {flags.length > 0 && (
                  <Form.Item
                    name="complianceConfirmed"
                    valuePropName="checked"
                    extra={t("本类目要求申报：{{flags}}", { flags: flags.map((f) => COMPLIANCE_FLAG[f] ?? f).join(" / ") })}
                  >
                    <Checkbox>{t("我确认：无需 Prop 65 警示、非危险品、不含电池（带电或危险品请改走供应链后台的发品草稿）")}</Checkbox>
                  </Form.Item>
                )}
              </Col>
            </Row>
          </Form>
          {canManage && (
            <Space wrap>
              <Tooltip title={listBlocked ?? undefined}>
                <Button type="primary" loading={busy === "LIST"} disabled={!!listBlocked || !!busy} onClick={() => void list()}>
                  {t("通过并上架")}
                </Button>
              </Tooltip>
              <Button loading={busy === "WATCH"} disabled={decided || !!busy} onClick={() => void decide({ decision: "WATCH" }, "WATCH")}>
                {t("观察")}
              </Button>
              <Button danger disabled={decided || !!busy} onClick={() => setRejecting(true)}>
                {t("驳回")}
              </Button>
              {listBlocked && <Typography.Text type="secondary">{listBlocked}</Typography.Text>}
            </Space>
          )}
        </Card>

        {ws.listing && <ListingProgress listing={ws.listing} canManage={canManage} onRetry={retry} />}

        <Tabs
          items={[
            {
              key: "ai",
              label: t("AI 报告与硬过滤"),
              forceRender: true,
              children: (
                <Space direction="vertical" size={16} style={{ width: "100%" }}>
                  <AiReport json={d.reportJson} />

                  <Card size="small" title={t("硬过滤与提示")}>
                    <Space direction="vertical" style={{ width: "100%" }}>
                      {(d.filterHits ?? []).length ? (
                        (d.filterHits ?? []).map((h, i) => (
                          <span key={`${h.code}-${i}`}>
                            <Tag color="red">{FILTER[h.code] ?? h.code}</Tag>
                            {h.detail && <Typography.Text type="secondary">{h.detail}</Typography.Text>}
                          </span>
                        ))
                      ) : (
                        <Typography.Text type="secondary">{t("未命中硬过滤")}</Typography.Text>
                      )}
                      {(d.notes ?? []).map((n) => (
                        <Typography.Text key={n} type="warning">
                          {NOTE[n] ?? n}
                        </Typography.Text>
                      ))}
                    </Space>
                  </Card>
                </Space>
              ),
            },
            {
              key: "cost",
              label: t("成本与评分"),
              forceRender: true,
              children: (
                <Space direction="vertical" size={16} style={{ width: "100%" }}>
                  <CostBreakdown ws={ws} />

                  {r?.dimensions?.length ? (
                    <Card size="small" title={t("各维度分")}>
                      <Dimensions dims={r.dimensions} />
                    </Card>
                  ) : null}
                </Space>
              ),
            },
            {
              key: "evidence",
              label: t("信号证据（{{n}}）", { n: ws.evidence?.length ?? 0 }),
              forceRender: true,
              children: evidenceTable,
            },
            {
              key: "siblings",
              label: t("同主题货源（{{n}}）", { n: ws.siblings?.length ?? 0 }),
              forceRender: true,
              children: siblingTable,
            },
          ]}
        />

        <RejectModal
          open={rejecting}
          busy={busy === "REJECT"}
          onClose={() => setRejecting(false)}
          onSubmit={(reasonCode, note) => void decide({ decision: "REJECT", reasonCode: reasonCode as DecideRequest["reasonCode"], note: note ?? null }, "REJECT")}
        />
      </Space>
    </Card>
  );
}

/**
 * 智能选品 / 候选详情（平台 SPI 计划 X3 步骤 2–3；选品页「人工确认与一键上架」）：上方可编辑的上架预览（改价经服务端试算毛利），
 * 决策「通过并上架 / 观察 / 驳回（必选原因）」；下方信号证据、同主题货源对比、成本拆解、AI 报告与硬过滤；有上架流程时显示七步进度与重试。
 * 查看 selection:read，写操作 selection:manage（没有时不显示按钮）。
 */
export function CandidateDetailPage() {
  const { candidateId = "" } = useParams();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canManage = perms.has("*") || perms.has("selection:manage");
  const ws = useQuery({ meta: { silentError: true }, queryKey: ["selection-candidate", candidateId], queryFn: () => selectionApi.candidate(candidateId) });
  if (ws.error) return <Result status="404" title={t("找不到该候选")} subTitle={errorMessage(ws.error, t("加载失败"))} />;
  if (!ws.data) return <Spin />;
  return <Workspace key={candidateId} candidateId={candidateId} ws={ws.data} canManage={canManage} />;
}
