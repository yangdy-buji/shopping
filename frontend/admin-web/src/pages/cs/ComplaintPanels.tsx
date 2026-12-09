import { siteCurrency, useChinaSite } from "../../site";
import { App, Checkbox, Descriptions, Form, Input, Radio, Select, Space, Tag } from "antd";
import { Button, Modal } from "../../ui/async";
import { randomUuid } from "@yuanyuan/api-client";
import { useState } from "react";
import {
  COMPLAINT_REASON,
  NOTICE_KIND,
  NOTICE_STAGE,
  csApi,
  errorText,
  time,
  type CaseDetail,
  type CounterNoticeRequest,
} from "./csApi";
import { t } from "../../i18n";

/**
 * 投诉与举报面板（迭代 5 切片 5D；管理后台“投诉与举报”）：按后端 actions 显示按钮（判定与执行同一套：ComplaintRules / NoticeRules）。
 * 投诉：判定（支持 / 驳回，理由双方可见，可组合赔付与下架；赔付走既有审批阈值与双人复核）。
 * 举报 / 侵权通知：判定 → 下架 → 反通知（版权）→ 恢复或维持；权利人起诉；反通知方联系方式（理由必填、记审计）；解除法律保留。
 */
export function ComplaintPanel({ detail, onDone }: { detail: CaseDetail; onDone: () => void }) {
  const [open, setOpen] = useState(false);
  const c = detail.complaint;
  if (!c) return null;
  const can = (a: string) => detail.actions?.includes(a) ?? false;
  return (
    <>
      <h4 style={{ marginTop: 16 }}>{t("投诉")}</h4>
      <Descriptions size="small" column={2} bordered>
        <Descriptions.Item label={t("对象")}>{c.target}</Descriptions.Item>
        <Descriptions.Item label={t("原因")}>{COMPLAINT_REASON[c.reasonCode ?? ""] ?? c.reasonCode}</Descriptions.Item>
        <Descriptions.Item label={t("商品")}>{c.offerId ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={t("证据")}>
          {(c.evidenceUrls ?? []).length === 0
            ? "—"
            : (c.evidenceUrls ?? []).map((u, i) => (
                <a key={u} href={u} target="_blank" rel="noreferrer" style={{ marginRight: 8 }}>
                  {t("证据")}{" "}{i + 1}
                </a>
              ))}
        </Descriptions.Item>
        <Descriptions.Item label={t("描述")} span={2}>
          {c.description}
        </Descriptions.Item>
        {c.ruling && (
          <>
            <Descriptions.Item label={t("判定")}>
              <Tag color={c.ruling === "REJECT" ? "default" : "green"}>{c.ruling === "REJECT" ? t("驳回") : t("支持投诉方")}</Tag>
              {time(c.ruledAt)}
            </Descriptions.Item>
            <Descriptions.Item label={t("处置")}>{(c.dispositions ?? []).join("，") || "—"}</Descriptions.Item>
            <Descriptions.Item label={t("理由（双方可见）")} span={2}>
              {c.rulingReason}
            </Descriptions.Item>
          </>
        )}
      </Descriptions>
      {can("RULE") && (
        <Button type="primary" style={{ marginTop: 8 }} onClick={() => setOpen(true)}>
          {t("判定")}</Button>
      )}
      {open && <RuleModal detail={detail} onClose={() => setOpen(false)} onDone={onDone} />}
    </>
  );
}

function RuleModal({ detail, onClose, onDone }: { detail: CaseDetail; onClose: () => void; onDone: () => void }) {
  const currency = siteCurrency(useChinaSite());
  const { message } = App.useApp();
  const [requestId] = useState(() => randomUuid());
  const [form] = Form.useForm<{
    ruling: string;
    reason: string;
    takedown: boolean;
    compensate: boolean;
    type: string;
    bearer: string;
    amount?: string;
    payoutMethod: string;
  }>();
  const ruling = Form.useWatch("ruling", form);
  const compensate = Form.useWatch("compensate", form);
  const offerId = detail.complaint?.offerId ?? detail.offerId;
  return (
    <Modal
      open
      title={t("投诉判定")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        const support = v.ruling === "SUPPORT_COMPLAINANT";
        try {
          await csApi.rule(detail.summary?.caseNo ?? "", {
            requestId,
            ruling: v.ruling,
            reason: v.reason,
            takedownOfferIds: support && v.takedown && offerId ? [offerId] : [],
            compensation:
              support && v.compensate
                ? { type: v.type, bearer: v.bearer, amount: { amount: v.amount, currency }, payoutMethod: v.payoutMethod }
                : undefined,
          });
          message.success(t("已判定并结案"));
          onDone();
          onClose();
        } catch (e) {
          message.error(errorText(e, t("判定失败")));
        }
      }}
    >
      <Form
        form={form}
        layout="vertical"
        initialValues={{ ruling: "SUPPORT_COMPLAINANT", takedown: false, compensate: false, type: "OTHER", bearer: "PLATFORM", payoutMethod: "COUPON" }}
      >
        <Form.Item name="ruling" label={t("判定")}>
          <Radio.Group>
            <Radio value="SUPPORT_COMPLAINANT">{t("支持投诉方")}</Radio>
            <Radio value="REJECT">{t("驳回")}</Radio>
          </Radio.Group>
        </Form.Item>
        <Form.Item name="reason" label={t("理由（买家可见）")} rules={[{ required: true, message: t("请填写理由") }]}>
          <Input.TextArea aria-label={t("判定理由")} rows={3} maxLength={2000} />
        </Form.Item>
        {ruling === "SUPPORT_COMPLAINANT" && (
          <>
            {offerId && (
              <Form.Item name="takedown" valuePropName="checked">
                <Checkbox>{t("下架商品")}{" "}{offerId}</Checkbox>
              </Form.Item>
            )}
            <Form.Item name="compensate" valuePropName="checked">
              <Checkbox>{t("附带赔付（非安抚类型一律双人复核）")}</Checkbox>
            </Form.Item>
            {compensate && (
              <Space wrap>
                <Form.Item name="type" label={t("类型")}>
                  <Select
                    aria-label={t("赔付类型")}
                    style={{ width: 160 }}
                    options={[
                      { value: "COUNTERFEIT_MULTIPLE", label: t("假一赔 N") },
                      { value: "PROMISE_BREACH", label: t("违反服务承诺") },
                      { value: "GOODWILL", label: t("安抚") },
                      { value: "OTHER", label: t("其他") },
                    ]}
                  />
                </Form.Item>
                <Form.Item name="bearer" label={t("出资方")}>
                  <Select
                    aria-label={t("出资方")}
                    style={{ width: 140 }}
                    options={[
                      { value: "PLATFORM", label: t("平台") },
                      { value: "SELLER", label: t("自营（自营成本）") },
                    ]}
                  />
                </Form.Item>
                <Form.Item
                  name="amount"
                  label={t("金额（USD）")}
                  rules={[{ required: true, pattern: /^\d{1,7}(\.\d{1,2})?$/, message: t("请输入金额，最多 2 位小数") }]}
                >
                  <Input aria-label={t("赔付金额")} style={{ width: 120 }} />
                </Form.Item>
                <Form.Item name="payoutMethod" label={t("发放方式")}>
                  <Select
                    aria-label={t("发放方式")}
                    style={{ width: 140 }}
                    options={[
                      { value: "COUPON", label: t("赔付券") },
                      { value: "MANUAL_PAYOUT", label: t("人工打款") },
                    ]}
                  />
                </Form.Item>
              </Space>
            )}
          </>
        )}
      </Form>
    </Modal>
  );
}

type NoticeModal = "review" | "takedown" | "counter" | "decide" | "contact" | "release";

export function NoticePanel({ detail, onDone }: { detail: CaseDetail; onDone: () => void }) {
  const { message } = App.useApp();
  const [modal, setModal] = useState<NoticeModal>();
  const [restore, setRestore] = useState(false);
  const n = detail.notice;
  const caseNo = detail.summary?.caseNo ?? "";
  const can = (a: string) => detail.actions?.includes(a) ?? false;
  const run = async (action: () => Promise<unknown>, ok: string) => {
    try {
      await action();
      message.success(ok);
      onDone();
    } catch (e) {
      message.error(errorText(e, t("操作失败")));
    }
  };
  if (!n) return null;
  const stage = NOTICE_STAGE[n.stage ?? ""];
  return (
    <>
      <h4 style={{ marginTop: 16 }}>{detail.summary?.type === "IP_NOTICE" ? t("侵权通知") : t("举报")}</h4>
      <Descriptions size="small" column={2} bordered>
        <Descriptions.Item label={t("类型")}>{NOTICE_KIND[n.kind ?? ""] ?? n.kind}</Descriptions.Item>
        <Descriptions.Item label={t("阶段")}>
          <Tag color={stage?.color}>{stage?.label ?? n.stage}</Tag>
          {detail.legalHold && <Tag color="purple">{t("法律保留")}</Tag>}
        </Descriptions.Item>
        <Descriptions.Item label={t("涉及商品")}>{(n.offerIds ?? []).join("，") || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("本通知下架")}>{(n.takenDownOfferIds ?? []).join("，") || "—"}</Descriptions.Item>
        {n.workDescription && (
          <Descriptions.Item label={t("作品 / 商标")} span={2}>
            {n.workDescription}
          </Descriptions.Item>
        )}
        {n.description && (
          <Descriptions.Item label={t("说明")} span={2}>
            {n.description}
          </Descriptions.Item>
        )}
        {(n.infringingUrls ?? []).length > 0 && (
          <Descriptions.Item label={t("链接")} span={2}>
            {(n.infringingUrls ?? []).join(" ")}
          </Descriptions.Item>
        )}
        {detail.summary?.type === "IP_NOTICE" && (
          <Descriptions.Item label={t("声明与签名")} span={2}>
            {t("善意声明")}{" "}{n.goodFaithStatement ? "✓" : "✗"} {" "}{t("· 准确与授权声明")}{" "}{n.accuracyStatement ? "✓" : "✗"} {" "}{t("· 签名")}{" "}{n.signature ?? "—"}
          </Descriptions.Item>
        )}
        <Descriptions.Item label={t("判定")}>{n.reviewedAt ? `${time(n.reviewedAt)} ${n.reviewReason ?? ""}` : t("待判定")}</Descriptions.Item>
        <Descriptions.Item label={t("下架时间")}>{time(n.takenDownAt)}</Descriptions.Item>
        {n.counterNotice && (
          <Descriptions.Item label={t("反通知")} span={2}>
            {time(n.counterNotice.receivedAt)} · {n.counterNotice.statement} {" "}{t("· 位置")}{" "}{n.counterNotice.materialLocation} {" "}{t("· 签名")}{" "}
            {n.counterNotice.signature} {" "}{t("· 恢复不早于")}{" "}{time(n.restoreDueAt)}
            {n.rightsHolderAction && <Tag color="red" style={{ marginLeft: 8 }}>{t("权利人已起诉")}</Tag>}
            <Button size="small" style={{ marginLeft: 8 }} onClick={() => setModal("contact")}>
              {t("查看反通知方联系方式")}</Button>
          </Descriptions.Item>
        )}
        {n.decidedAt && (
          <Descriptions.Item label={t("结论")} span={2}>
            {time(n.decidedAt)} {n.decisionReason}
          </Descriptions.Item>
        )}
      </Descriptions>
      <Space wrap style={{ marginTop: 8 }}>
        {can("REVIEW_NOTICE") && (
          <>
            <Button type="primary" onClick={() => run(() => csApi.reviewNotice(caseNo, true), t("已判定为完整，可下架"))}>
              {t("判定完整 / 属实")}</Button>
            <Button onClick={() => setModal("review")}>{t("驳回（要素不全 / 不属实）")}</Button>
          </>
        )}
        {can("TAKEDOWN") && (
          <Button danger onClick={() => setModal("takedown")}>
            {t("下架")}</Button>
        )}
        {can("COUNTER_NOTICE") && <Button onClick={() => setModal("counter")}>{t("登记反通知")}</Button>}
        {can("RIGHTS_HOLDER_ACTION") && (
          <Button onClick={() => run(() => csApi.rightsHolderAction(caseNo), t("已记录权利人起诉"))}>{t("权利人已起诉")}</Button>
        )}
        {can("RESTORE") && (
          <Button
            onClick={() => {
              setRestore(true);
              setModal("decide");
            }}
          >
            {t("恢复")}</Button>
        )}
        {can("UPHOLD") && (
          <Button
            danger
            onClick={() => {
              setRestore(false);
              setModal("decide");
            }}
          >
            {t("维持下架")}</Button>
        )}
        {can("RELEASE_LEGAL_HOLD") && <Button onClick={() => setModal("release")}>{t("解除法律保留")}</Button>}
      </Space>
      {modal === "review" && (
        <ReasonModal
          title={t("驳回通知（给站外请求方发补正说明）")}
          onClose={() => setModal(undefined)}
          onOk={(r) => run(() => csApi.reviewNotice(caseNo, false, r), t("已驳回并结案"))}
        />
      )}
      {modal === "decide" && (
        <ReasonModal
          title={restore ? t("恢复（只解封本通知下架的商品，恢复后为下架状态，需运营重新上架）") : t("维持下架")}
          onClose={() => setModal(undefined)}
          onOk={(r) => run(() => csApi.decideNotice(caseNo, restore, r), restore ? t("已恢复并结案") : t("已维持并结案"))}
        />
      )}
      {modal === "release" && (
        <ReasonModal
          title={t("解除法律保留")}
          max={64}
          onClose={() => setModal(undefined)}
          onOk={(r) => run(() => csApi.releaseLegalHold(caseNo, r), t("已解除"))}
        />
      )}
      {modal === "takedown" && (
        <TakedownModal
          offerIds={n.offerIds ?? []}
          urls={n.infringingUrls ?? []}
          onClose={() => setModal(undefined)}
          onOk={(ids) => run(() => csApi.takedown(caseNo, ids), t("已下架"))}
        />
      )}
      {modal === "counter" && <CounterModal caseNo={caseNo} onClose={() => setModal(undefined)} onDone={onDone} />}
      {modal === "contact" && <CounterContactModal caseNo={caseNo} onClose={() => setModal(undefined)} />}
    </>
  );
}

/** 下架：权利人常只给链接，法务按链接找到商品后填写商品 ID（预填通知里的商品）。 */
function TakedownModal({
  offerIds,
  urls,
  onClose,
  onOk,
}: {
  offerIds: string[];
  urls: string[];
  onClose: () => void;
  onOk: (ids: string[]) => Promise<void>;
}) {
  const [text, setText] = useState(offerIds.join(" "));
  const ids = text.split(/[\s,，]+/).filter((x) => /^\d{1,19}$/.test(x));
  const invalid = text.split(/[\s,，]+/).some((x) => x && !/^\d{1,19}$/.test(x));
  return (
    <Modal
      open
      title={t("下架（商品封禁，原因带工单号）")}
      onCancel={onClose}
      okButtonProps={{ disabled: ids.length === 0 || invalid }}
      onOk={async () => {
        await onOk(ids);
        onClose();
      }}
    >
      {urls.length > 0 && (
        <div style={{ marginBottom: 8 }}>
          {t("通知中的链接：")}{urls.map((u) => (
            <div key={u}>{u}</div>
          ))}
        </div>
      )}
      <Input.TextArea
        aria-label={t("商品 ID")}
        rows={2}
        placeholder={t("商品（offer）ID，空格或逗号分隔，最多 20 个")}
        value={text}
        onChange={(e) => setText(e.target.value)}
      />
      {invalid && <div style={{ color: "#cf1322" }}>{t("只能填写数字 ID")}</div>}
    </Modal>
  );
}

function ReasonModal({
  title,
  max = 500,
  onClose,
  onOk,
}: {
  title: string;
  max?: number;
  onClose: () => void;
  onOk: (reason: string) => Promise<void>;
}) {
  const [reason, setReason] = useState("");
  return (
    <Modal
      open
      title={title}
      onCancel={onClose}
      okButtonProps={{ disabled: !reason.trim() }}
      onOk={async () => {
        await onOk(reason.trim());
        onClose();
      }}
    >
      <Input.TextArea aria-label={t("理由")} rows={3} maxLength={max} value={reason} onChange={(e) => setReason(e.target.value)} />
    </Modal>
  );
}

function CounterModal({ caseNo, onClose, onDone }: { caseNo: string; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<CounterNoticeRequest>();
  return (
    <Modal
      open
      title={t("登记反通知（§512(g)(3) 要素）")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        try {
          await csApi.counterNotice(caseNo, v);
          message.success(t("已登记，等待期开始"));
          onDone();
          onClose();
        } catch (e) {
          message.error(errorText(e, t("登记失败")));
        }
      }}
    >
      <Form form={form} layout="vertical" initialValues={{ consentToJurisdiction: false }}>
        <Form.Item name="statement" label={t("善意声明（因错误或误认被移除）")} rules={[{ required: true }]}>
          <Input.TextArea aria-label={t("声明")} rows={2} maxLength={2000} />
        </Form.Item>
        <Form.Item name="materialLocation" label={t("被移除材料及原位置")} rules={[{ required: true }]}>
          <Input aria-label={t("材料位置")} />
        </Form.Item>
        <Form.Item name="contactName" label={t("姓名")} rules={[{ required: true }]}>
          <Input aria-label={t("姓名")} />
        </Form.Item>
        <Form.Item name="contactEmail" label={t("邮箱")} rules={[{ required: true }]}>
          <Input aria-label={t("邮箱")} />
        </Form.Item>
        <Form.Item name="contactPhone" label={t("电话")} rules={[{ required: true }]}>
          <Input aria-label={t("电话")} />
        </Form.Item>
        <Form.Item name="contactAddress" label={t("地址")} rules={[{ required: true }]}>
          <Input aria-label={t("地址")} />
        </Form.Item>
        <Form.Item
          name="consentToJurisdiction"
          valuePropName="checked"
          rules={[{ validator: (_, v) => (v ? Promise.resolve() : Promise.reject(new Error(t("须同意管辖")))) }]}
        >
          <Checkbox>{t("同意联邦地区法院管辖并接受原通知方送达")}</Checkbox>
        </Form.Item>
        <Form.Item name="signature" label={t("签名")} rules={[{ required: true }]}>
          <Input aria-label={t("签名")} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function CounterContactModal({ caseNo, onClose }: { caseNo: string; onClose: () => void }) {
  const { message } = App.useApp();
  const [reason, setReason] = useState("");
  const [contact, setContact] = useState<{ name?: string; email?: string; phone?: string; address?: string }>();
  return (
    <Modal
      open
      title={t("反通知方联系方式（记审计）")}
      onCancel={onClose}
      footer={contact ? null : undefined}
      okText={t("查看")}
      okButtonProps={{ disabled: !reason.trim() }}
      onOk={() =>
        csApi.revealCounterContact(caseNo, reason.trim()).then(setContact, (e) => void message.error(errorText(e, t("查看失败"))))
      }
    >
      {contact ? (
        <div data-testid="counter-contact">
          {contact.name} · {contact.email} · {contact.phone} · {contact.address}
        </div>
      ) : (
        <Input.TextArea aria-label={t("查看理由")} rows={2} maxLength={255} value={reason} onChange={(e) => setReason(e.target.value)} />
      )}
    </Modal>
  );
}
