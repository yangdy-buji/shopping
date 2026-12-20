import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, AutoComplete, Descriptions, Drawer, Form, Input, InputNumber, Select, Space, Table, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { label } from "../../dict";
import { t } from "../../i18n";
import { ListingPicker } from "./ListingPicker";
import { CONFLICT_TEXT, isConflict, time, useAttempt, useB2bPerms } from "./b2bApi";
import { MAX_QUANTITY, formatCents, lineCents, totalCents, validPrice } from "./quoteMath";
import { formatQuoteTotal, latestDraft, type LineValues } from "./quoteLines";
import { LANGUAGE, OPP_LIMITS, QUOTE_FIELD, businessToday, errorField, hasCode, isGone, missingFields, oppApi, type ContactCardData, type Quote, type QuoteSave } from "./opportunityApi";
import { useCloseGuard, useUnloadGuard } from "../../ui/useCloseGuard";
import { usePdf } from "./usePdf";
import { useBusinessZone } from "../../site";

interface FormValues {
  contactId?: string;
  tradeTerms?: string;
  validUntil?: string;
  leadTime?: string;
  paymentTerms?: string;
  remark?: string;
  lines: LineValues[];
}

type Failure = { kind: "conflict" | "draft" | "gone" | "deleted" | "other"; text: string };

const TRADE_TERMS = ["EXW", "FOB", "CIF", "DAP", "DDP"].map((value) => ({ value }));

const valuesOf = (q: Quote): FormValues => ({
  contactId: q.contactId,
  tradeTerms: q.tradeTerms,
  validUntil: q.validUntil,
  leadTime: q.leadTime,
  paymentTerms: q.paymentTerms,
  remark: q.remark,
  lines: (q.lines ?? []).map((l) => ({ listingId: l.listingId, refNo: l.refNo, title: l.title, quantity: l.quantity, unit: l.unit, unitPrice: l.unitPrice, belowFloor: l.belowFloor, savedPrice: l.unitPrice })),
});

/** 由已发送的版本新建：带过来全部内容，过期的有效期不带。 */
function copyOf(q: Quote, zone: string): FormValues {
  const v = valuesOf(q);
  return { ...v, validUntil: v.validUntil && v.validUntil >= businessToday(zone) ? v.validUntil : undefined };
}

const text = (v?: string | null) => v?.trim() || undefined;

/** 接口字段名（如 lines[0].unitPrice）→ 表单字段路径。 */
function fieldPath(field: string): (string | number)[] {
  const m = field.match(/^lines\[(\d+)\]\.(\w+)$/);
  return m ? ["lines", Number(m[1]), m[2]!] : [field];
}

/**
 * 报价编辑：草稿可改、可预览、可发送；发送后锁定只读，可“基于此新建版本”。
 * 页面上的小计、总计只是预估，以系统计算为准；预览与发送都用已保存的内容，有未保存修改时置灰。
 */
export function QuoteEditor({ no, contacts, quote, from, inquiryLines, canQuote, hasDraft, onClose, onChanged, onGone, reload: reloadDetail, onNewVersion }: {
  no: string;
  contacts: ContactCardData[];
  /** 打开已有的；不给为新建。 */
  quote?: Quote;
  /** 新建时从哪一版复制。 */
  from?: Quote;
  /** 新建时按询盘带出的明细。 */
  inquiryLines: LineValues[];
  canQuote: boolean;
  hasDraft: boolean;
  onClose: () => void;
  onChanged: () => void;
  onGone: () => void;
  /** 重新取商机详情；看不到了抛 404。 */
  reload: () => Promise<unknown>;
  onNewVersion: (from: Quote) => void;
}) {
  const { message, modal } = App.useApp();
  const perms = useB2bPerms();
  const zone = useBusinessZone();
  const attempt = useAttempt();
  const [form] = Form.useForm<FormValues>();
  // 内容与版本号来自同一份：打开时的、保存后返回的，或冲突后用户选择载入的；后台刷新不静默替换
  const [snap, setSnap] = useState(quote);
  const [dirty, setDirty] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<Failure>();
  const [missing, setMissing] = useState<string[]>([]);
  const active = contacts.filter((c) => !c.anonymized);
  // 收件人已匿名化的不带进表单，要重新选
  const usable = (v: FormValues): FormValues => ({ ...v, contactId: active.some((c) => c.contactId === v.contactId) ? v.contactId : undefined });
  const [initial] = useState<FormValues>(() =>
    quote
      ? usable(valuesOf(quote))
      : from
        ? usable(copyOf(from, zone))
        : { contactId: (active.find((c) => c.primary) ?? active[0])?.contactId, lines: inquiryLines },
  );
  const lines = Form.useWatch("lines", form) ?? initial.lines;
  const close = useCloseGuard(dirty, onClose);
  const readOnly = snap ? !snap.editable : !canQuote;
  const chosenId = Form.useWatch("contactId", form);
  const recipientId = readOnly ? snap?.contactId : (chosenId ?? initial.contactId);
  const recipient = contacts.find((c) => c.contactId === recipientId);

  useUnloadGuard(dirty);
  const openPdf = usePdf(no);

  const load = (q: Quote) => {
    setSnap(q);
    form.setFieldsValue(usable(valuesOf(q)));
    setDirty(false);
    setFailure(undefined);
    setMissing([]);
  };

  /** 404：商机看不到了，还是只有这份报价没了（草稿被删、随匿名化清除）——两者同一个码，重新取商机分辨。 */
  const failMissing = async () => {
    try {
      await reloadDetail();
      setFailure(
        snap
          ? { kind: "deleted", text: t("这份报价已不存在（可能被其他人删除）。你的输入还在页面上，可以另存为新草稿。") }
          : { kind: "other", text: t("没有找到这份报价，请关闭后刷新页面") },
      );
    } catch (e) {
      if (isGone(e)) setFailure({ kind: "gone", text: t("这条商机已不可见（可能被领取或转走），需要的内容请先复制。") });
      else setFailure({ kind: "other", text: errorMessage(e, t("操作失败")) });
    }
  };

  const fail = async (e: unknown) => {
    if (isGone(e)) await failMissing();
    else if (hasCode(e, "B2B_CONTACT_ANONYMIZED")) {
      const m = errorMessage(e, t("操作失败"));
      setFailure({ kind: "other", text: m });
      form.setFieldsValue({ contactId: undefined });
      form.setFields([{ name: "contactId", errors: [m] }]);
      onChanged();
    }
    else if (isConflict(e)) setFailure({ kind: "conflict", text: CONFLICT_TEXT() });
    else if (hasCode(e, "B2B_QUOTE_LOCKED")) setFailure({ kind: "conflict", text: errorMessage(e, t("操作失败")) });
    else if (hasCode(e, "B2B_QUOTE_DRAFT_EXISTS")) setFailure({ kind: "draft", text: errorMessage(e, t("操作失败")) });
    else {
      setFailure({ kind: "other", text: errorMessage(e, t("操作失败")) });
      const field = errorField(e);
      if (field) form.setFields([{ name: fieldPath(field) as never, errors: [errorMessage(e, t("操作失败"))] }]);
    }
  };

  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const body: QuoteSave = {
      version: snap?.version,
      contactId: v.contactId,
      currency: "USD",
      tradeTerms: text(v.tradeTerms),
      validUntil: text(v.validUntil),
      leadTime: text(v.leadTime),
      paymentTerms: text(v.paymentTerms),
      remark: text(v.remark),
      lines: (v.lines ?? []).map((l) => ({
        listingId: l.listingId || undefined,
        refNo: text(l.refNo),
        title: l.title!.trim(),
        quantity: l.quantity!,
        unit: text(l.unit),
        unitPrice: l.unitPrice!.trim(),
      })),
    };
    setBusy(true);
    try {
      load(
        snap
          ? await attempt(`update-${snap.quoteNo}`, body, (key) => oppApi.updateQuote(no, snap.quoteNo!, body, key))
          : await attempt("create", body, (key) => oppApi.createQuote(no, body, key)),
      );
      message.success(t("草稿已保存"));
      onChanged();
    } catch (e) {
      await fail(e);
    } finally {
      setBusy(false);
    }
  };

  const send = async (q: Quote) => {
    setBusy(true);
    try {
      load(await attempt(`send-${q.quoteNo}`, q.version, (key) => oppApi.sendQuote(no, q.quoteNo!, q.version!, key)));
      message.success(t("已发送给买家，此版本已锁定"));
      onChanged();
    } catch (e) {
      const fields = missingFields(e);
      if (hasCode(e, "B2B_QUOTE_INCOMPLETE") && fields.length) {
        setMissing(fields);
        setFailure({ kind: "other", text: errorMessage(e, t("操作失败")) });
        form.setFields(
          fields.filter((f) => f !== "lines").map((f) => ({ name: f as keyof FormValues, errors: [t("发送前须填写：{{field}}", { field: label(QUOTE_FIELD, f) })] })),
        );
      } else await fail(e);
    } finally {
      setBusy(false);
    }
  };

  const confirmSend = () => {
    const q = snap!;
    modal.confirm({
      title: t("发送报价给买家？"),
      content: (
        <div>
          <p>
            {t("收件人：{{name}} {{email}}；{{no}} 第 {{n}} 版，总计 {{total}}", {
              name: recipient?.name ?? "",
              email: recipient?.email ?? "—",
              no: q.quoteNo ?? "",
              n: q.versionNo ?? "",
              total: formatQuoteTotal(q),
            })}
          </p>
          <p>{t("发送后此版本锁定不能再改，买家会收到邮件；要改只能新建版本。")}</p>
          {recipient && !recipient.verified && <p>{t("该联系人的邮箱还没验证，验证后才能在站点上看到报价。")}</p>}
        </div>
      ),
      okText: t("确认发送"),
      cancelText: t("取消"),
      onOk: () => send(q),
    });
  };

  const confirmDelete = () => {
    const q = snap!;
    modal.confirm({
      title: t("删除这份草稿？"),
      content: t("{{no}} 第 {{n}} 版还没发给买家，删除后不能恢复。", { no: q.quoteNo ?? "", n: q.versionNo ?? "" }),
      okText: t("删除草稿"),
      okButtonProps: { danger: true },
      cancelText: t("取消"),
      onOk: async () => {
        setBusy(true);
        try {
          await oppApi.deleteQuote(no, q.quoteNo!, q.version!);
        } catch (e) {
          await fail(e);
          return;
        } finally {
          setBusy(false);
        }
        message.success(t("草稿已删除"));
        onChanged();
        onClose();
      },
    });
  };

  /** 载入服务端现在的内容（丢弃本地修改）：本单的最新版本，或已有的那份草稿。 */
  const reload = async () => {
    setBusy(true);
    try {
      const all = await oppApi.quotes(no);
      const hit = failure?.kind === "draft" ? latestDraft(all) : all.find((q) => q.quoteNo === snap?.quoteNo);
      if (hit) load(hit);
      else await failMissing();
      onChanged();
    } catch (e) {
      await fail(e);
    } finally {
      setBusy(false);
    }
  };

  const addLine = (l: LineValues) => {
    const cur = form.getFieldValue("lines") ?? [];
    if (cur.length >= OPP_LIMITS.quoteLines) {
      message.warning(t("最多 {{n}} 行", { n: OPP_LIMITS.quoteLines }));
      return;
    }
    form.setFieldsValue({ lines: [...cur, l] });
    setDirty(true);
  };

  /** 原来那份没了：保留输入，下次保存建新草稿。 */
  const saveAsNew = () => {
    setSnap(undefined);
    setFailure(undefined);
    setMissing([]);
    setDirty(true);
  };
  const blocked = failure?.kind === "conflict" || failure?.kind === "draft" || failure?.kind === "gone" || failure?.kind === "deleted";

  return (
    <Drawer
      open
      width={1080}
      destroyOnHidden
      maskClosable={!busy}
      onClose={() => !busy && close()}
      title={
        <Space wrap>
          {snap ? t("报价 {{no}} 第 {{n}} 版", { no: snap.quoteNo ?? "", n: snap.versionNo ?? "" }) : from ? t("新建报价（基于 {{no}}）", { no: from.quoteNo ?? "" }) : t("新建报价")}
          {snap && (snap.sent ? <Tag color="green">{t("已发送，已锁定")}</Tag> : <Tag>{t("草稿")}</Tag>)}
        </Space>
      }
      footer={
        <Space wrap>
          {!readOnly && (
            <Button loading={busy} disabled={blocked} onClick={save}>
              {t("保存草稿")}
            </Button>
          )}
          {snap && (
            <Button disabled={dirty || busy || failure?.kind === "deleted"} onClick={() => void openPdf(snap.quoteNo!)}>
              {t("预览 PDF")}
            </Button>
          )}
          {!readOnly && snap && (
            <Button type="primary" loading={busy} disabled={dirty || blocked} onClick={confirmSend}>
              {t("发送给买家")}
            </Button>
          )}
          {!readOnly && snap && (
            <Button danger disabled={busy || blocked} onClick={confirmDelete}>
              {t("删除草稿")}
            </Button>
          )}
          {!readOnly && (dirty || !snap) && <Typography.Text type="secondary">{t("先保存草稿，才能预览和发送")}</Typography.Text>}
          {snap?.sent && canQuote && (
            <Button type="primary" disabled={hasDraft} onClick={() => onNewVersion(snap)}>
              {t("基于此新建版本")}
            </Button>
          )}
          {snap?.sent && canQuote && hasDraft && <Typography.Text type="secondary">{t("已有一份草稿，请先修改或发送它")}</Typography.Text>}
        </Space>
      }
    >
      {failure && (
        <Alert
          type={failure.kind === "other" ? "error" : "warning"}
          showIcon
          style={{ marginBottom: 16 }}
          message={failure.text}
          description={
            missing.length > 0
              ? t("还缺：{{fields}}", { fields: missing.map((f) => label(QUOTE_FIELD, f)).join("、") })
              : failure.kind === "conflict" || failure.kind === "draft"
                ? t("你的输入还在页面上，没有丢。可以先把需要的内容复制出来，再载入最新版本。")
                : undefined
          }
          action={
            failure.kind === "conflict" ? (
              <Button size="small" onClick={reload}>
                {t("加载最新（丢弃我的修改）")}
              </Button>
            ) : failure.kind === "draft" ? (
              <Button size="small" onClick={reload}>
                {t("打开已有草稿（丢弃我的修改）")}
              </Button>
            ) : failure.kind === "deleted" && !readOnly ? (
              <Button size="small" onClick={saveAsNew}>
                {t("另存为新草稿")}
              </Button>
            ) : failure.kind === "gone" ? (
              <Button size="small" onClick={onGone}>
                {t("返回列表")}
              </Button>
            ) : undefined
          }
        />
      )}
      {readOnly && snap ? (
        <QuoteReadOnly quote={snap} recipient={recipient} />
      ) : (
        <Form<FormValues> form={form} layout="vertical" disabled={busy} initialValues={initial} onValuesChange={() => setDirty(true)}>
          <Space wrap align="start" size="large">
            <Form.Item label={t("收件联系人")} name="contactId" rules={[{ required: true, message: t("请选择收件联系人") }]}>
              <Select
                aria-label={t("收件联系人")}
                style={{ width: 320 }}
                options={active.map((c) => ({ value: c.contactId!, label: `${c.name ?? ""} ${c.email ?? ""}${c.verified ? "" : t("（邮箱未验证）")}` }))}
              />
            </Form.Item>
            <Form.Item label={t("币种")}>
              <span>USD</span>
            </Form.Item>
            <Form.Item label={t("贸易术语")} name="tradeTerms" rules={[{ max: OPP_LIMITS.tradeTerms }]}>
              <AutoComplete aria-label={t("贸易术语")} style={{ width: 220 }} options={TRADE_TERMS} placeholder="FOB Shenzhen" maxLength={OPP_LIMITS.tradeTerms} />
            </Form.Item>
            <Form.Item label={t("有效期至")} name="validUntil">
              <Input aria-label={t("有效期至")} type="date" style={{ width: 170 }} />
            </Form.Item>
          </Space>

          <Typography.Title level={5}>{t("报价明细")}</Typography.Title>
          <Form.List name="lines">
            {(fields, { add, remove }) => (
              <Space orientation="vertical" style={{ width: "100%" }}>
                {fields.map((f, i) => {
                  const n = i + 1;
                  return (
                    <div key={f.key} style={{ display: "flex", flexWrap: "wrap", gap: 8, alignItems: "flex-start" }}>
                      <Form.Item name={[f.name, "listingId"]} hidden>
                        <Input />
                      </Form.Item>
                      <Form.Item name={[f.name, "refNo"]} rules={[{ max: OPP_LIMITS.refNo }]} style={{ marginBottom: 0, width: 130 }}>
                        <Input aria-label={t("第 {{n}} 行编号", { n })} placeholder={t("编号")} maxLength={OPP_LIMITS.refNo} />
                      </Form.Item>
                      <Form.Item
                        name={[f.name, "title"]}
                        rules={[{ required: true, whitespace: true, max: OPP_LIMITS.lineTitle, message: t("请填写品名") }]}
                        style={{ marginBottom: 0, flex: "1 1 240px" }}
                      >
                        <Input aria-label={t("第 {{n}} 行品名", { n })} placeholder={t("品名")} maxLength={OPP_LIMITS.lineTitle} />
                      </Form.Item>
                      <Form.Item name={[f.name, "quantity"]} rules={[{ required: true, message: t("请填写数量") }]} style={{ marginBottom: 0, width: 130 }}>
                        <InputNumber aria-label={t("第 {{n}} 行数量", { n })} placeholder={t("数量")} min={1} max={MAX_QUANTITY} precision={0} style={{ width: "100%" }} />
                      </Form.Item>
                      <Form.Item name={[f.name, "unit"]} rules={[{ max: OPP_LIMITS.unit }]} style={{ marginBottom: 0, width: 90 }}>
                        <Input aria-label={t("第 {{n}} 行单位", { n })} placeholder="pcs" maxLength={OPP_LIMITS.unit} />
                      </Form.Item>
                      <Form.Item
                        name={[f.name, "unitPrice"]}
                        rules={[{ validator: (_, v?: string) => (validPrice(v) ? Promise.resolve() : Promise.reject(new Error(t("单价须为 0–1000000，最多 4 位小数")))) }]}
                        style={{ marginBottom: 0, width: 150 }}
                      >
                        <Input aria-label={t("第 {{n}} 行单价", { n })} placeholder={t("单价")} prefix="$" inputMode="decimal" maxLength={24} />
                      </Form.Item>
                      {lines[i]?.belowFloor && lines[i]?.unitPrice === lines[i]?.savedPrice && (
                        <Tag color="red" style={{ lineHeight: "30px" }} data-testid={`quote-line-below-floor-${n}`}>
                          {t("低于底价")}
                        </Tag>
                      )}
                      <span style={{ minWidth: 110, lineHeight: "32px", textAlign: "right" }} data-testid={`quote-line-total-${n}`}>
                        {formatCents(lineCents(lines[i]?.unitPrice, lines[i]?.quantity))}
                      </span>
                      <Button
                        danger
                        aria-label={t("删除第 {{n}} 行", { n })}
                        onClick={() => {
                          remove(f.name);
                          setDirty(true);
                        }}
                      >
                        {t("删除")}
                      </Button>
                    </div>
                  );
                })}
                <Space wrap>
                  <Button
                    disabled={fields.length >= OPP_LIMITS.quoteLines}
                    onClick={() => {
                      add({});
                      setDirty(true);
                    }}
                  >
                    {t("添加一行")}
                  </Button>
                  {perms.canListing && (
                    <ListingPicker
                      label={t("从展示商品添加")}
                      onPick={(l) => {
                        const title = recipient?.language === "zh" ? l.content?.title?.zh || l.content?.title?.en : l.content?.title?.en || l.content?.title?.zh;
                        addLine({ listingId: l.id, refNo: l.refNo, title: title || l.slug });
                      }}
                    />
                  )}
                </Space>
              </Space>
            )}
          </Form.List>
          <Typography.Paragraph strong style={{ marginTop: 12, marginBottom: 0 }} data-testid="quote-total">
            {t("预估总计：{{total}}", { total: formatCents(totalCents(lines)) })}
          </Typography.Paragraph>
          <Typography.Paragraph type="secondary">{t("小计与总计仅为预估，以系统计算为准；不含税费，平台不收款。")}</Typography.Paragraph>

          <Form.Item label={t("交期")} name="leadTime" rules={[{ max: OPP_LIMITS.leadTime }]}>
            <Input aria-label={t("交期")} maxLength={OPP_LIMITS.leadTime} />
          </Form.Item>
          <Form.Item label={t("付款条款")} name="paymentTerms" rules={[{ max: OPP_LIMITS.paymentTerms }]}>
            <Input aria-label={t("付款条款")} maxLength={OPP_LIMITS.paymentTerms} />
          </Form.Item>
          <Form.Item label={t("报价备注")} name="remark" rules={[{ max: OPP_LIMITS.remark }]} extra={t("会印在报价单上给买家看；语言跟联系人：{{language}}", { language: label(LANGUAGE, snap?.language ?? recipient?.language) })}>
            <Input.TextArea aria-label={t("报价备注")} rows={3} maxLength={OPP_LIMITS.remark} showCount />
          </Form.Item>
        </Form>
      )}
    </Drawer>
  );
}

function QuoteReadOnly({ quote: q, recipient }: { quote: Quote; recipient?: ContactCardData }) {
  return (
    <>
      <Descriptions size="small" column={{ xs: 1, sm: 2 }}>
        <Descriptions.Item label={t("收件联系人")}>{[recipient?.name, recipient?.email].filter(Boolean).join(" ") || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("发送时间")}>{time(q.sentAt)}</Descriptions.Item>
        <Descriptions.Item label={t("贸易术语")}>{q.tradeTerms || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("有效期至")}>{q.validUntil || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("交期")}>{q.leadTime || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("付款条款")}>{q.paymentTerms || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("报价备注")} span="filled">
          <span style={{ whiteSpace: "pre-wrap" }}>{q.remark || "—"}</span>
        </Descriptions.Item>
      </Descriptions>
      <Table
        rowKey={(_, i) => String(i)}
        size="small"
        pagination={false}
        scroll={{ x: "max-content" }}
        dataSource={q.lines ?? []}
        columns={[
          { title: t("编号"), dataIndex: "refNo", render: (v?: string) => v || "—" },
          { title: t("品名"), dataIndex: "title" },
          { title: t("数量"), render: (_, l) => `${l.quantity ?? ""} ${l.unit ?? ""}` },
          {
            title: t("单价"),
            render: (_, l) => (
              <Space>
                {`$${l.unitPrice ?? ""}`}
                {l.belowFloor && <Tag color="red">{t("低于底价")}</Tag>}
              </Space>
            ),
          },
          { title: t("小计"), render: (_, l) => formatQuoteTotal({ total: l.lineTotal }) },
        ]}
      />
      <Typography.Paragraph strong style={{ marginTop: 12 }}>
        {t("总计：{{total}}", { total: formatQuoteTotal(q) })}
      </Typography.Paragraph>
    </>
  );
}
