import { useQuery } from "@tanstack/react-query";
import { Alert, App, Form, Input, Select, Typography } from "antd";
import { useState } from "react";
import { label } from "../../dict";
import { t } from "../../i18n";
import { ActionModal } from "./ActionModal";
import { LoadError } from "./LoadError";
import { useAttempt } from "./b2bApi";
import {
  OPP_LIMITS,
  OPP_STATUS,
  oppApi,
  toIso,
  toLocal,
  type ContactCardData,
  type ContactReveal,
  type OpportunityDetailData,
  type OpportunityStatus,
} from "./opportunityApi";

/** 各动作弹窗共用的入参。 */
export interface ActionProps {
  detail: OpportunityDetailData;
  onClose: () => void;
  /** 成功：关弹窗并重新取详情。 */
  onDone: () => void;
  onGone: () => void;
  reload: () => Promise<number | undefined>;
}

export function TextField({ label: name, value, onChange, max, rows = 3, required, hint }: { label: string; value: string; onChange: (v: string) => void; max: number; rows?: number; required?: boolean; hint?: string }) {
  return (
    <Form layout="vertical" component="div">
      <Form.Item label={name} required={required} extra={hint}>
        <Input.TextArea aria-label={name} rows={rows} maxLength={max} showCount value={value} onChange={(e) => onChange(e.target.value)} />
      </Form.Item>
    </Form>
  );
}

/** 改状态：丢单、无效必填原因，其余可空。 */
export function StatusModal({ to, ...p }: ActionProps & { to: OpportunityStatus }) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const [reason, setReason] = useState("");
  const must = to === "LOST" || to === "INVALID";
  const no = p.detail.opportunityNo!;
  return (
    <ActionModal
      {...p}
      version={p.detail.version}
      title={t("改为“{{status}}”", { status: label(OPP_STATUS, to) })}
      okText={t("确认修改")}
      danger={must}
      disabled={must && !reason.trim()}
      dirty={!!reason.trim()}
      run={(version) => {
        const body = { version, status: to, reason: reason.trim() || undefined };
        return attempt("status", body, (key) => oppApi.status(no, body, key));
      }}
      onDone={() => {
        message.success(t("状态已更新"));
        p.onDone();
      }}
    >
      <TextField label={must ? t("原因") : t("说明（可空）")} required={must} value={reason} onChange={setReason} max={OPP_LIMITS.reason} />
    </ActionModal>
  );
}

/** 重开（主管）：回到跟进中。 */
export function ReopenModal(p: ActionProps) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const [reason, setReason] = useState("");
  const no = p.detail.opportunityNo!;
  return (
    <ActionModal
      {...p}
      version={p.detail.version}
      title={t("重开商机")}
      okText={t("重开")}
      dirty={!!reason.trim()}
      run={(version) => {
        const body = { version, reason: reason.trim() || undefined };
        return attempt("reopen", body, (key) => oppApi.reopen(no, body, key));
      }}
      onDone={() => {
        message.success(t("已重开，状态为跟进中"));
        p.onDone();
      }}
    >
      <TextField label={t("说明（可空）")} value={reason} onChange={setReason} max={OPP_LIMITS.reason} />
    </ActionModal>
  );
}

/** 记备注（只内部可见）。 */
export function NoteModal(p: ActionProps) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const [text, setText] = useState("");
  const no = p.detail.opportunityNo!;
  return (
    <ActionModal
      {...p}
      title={t("记备注")}
      okText={t("保存备注")}
      disabled={!text.trim()}
      dirty={!!text.trim()}
      run={() => attempt("note", text.trim(), (key) => oppApi.note(no, text.trim(), key))}
      onDone={() => {
        message.success(t("备注已保存"));
        p.onDone();
      }}
    >
      <TextField label={t("备注内容")} required rows={6} value={text} onChange={setText} max={OPP_LIMITS.note} hint={t("只内部可见，买家看不到")} />
    </ActionModal>
  );
}

/** 定下次跟进时间；清空并提交即清除。 */
export function FollowUpModal(p: ActionProps) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const initial = toLocal(p.detail.nextFollowAt);
  const [value, setValue] = useState(initial);
  const no = p.detail.opportunityNo!;
  const clearing = !value && !!initial;
  return (
    <ActionModal
      {...p}
      version={p.detail.version}
      title={t("下次跟进时间")}
      okText={clearing ? t("清除跟进时间") : t("保存跟进时间")}
      disabled={value === initial}
      dirty={value !== initial}
      run={(version) => {
        const body = { version, nextFollowAt: value ? toIso(value) : null };
        return attempt("follow-up", body, (key) => oppApi.followUp(no, body, key));
      }}
      onDone={() => {
        message.success(clearing ? t("已清除跟进时间") : t("跟进时间已保存"));
        p.onDone();
      }}
    >
      <Input aria-label={t("下次跟进时间")} type="datetime-local" value={value} onChange={(e) => setValue(e.target.value)} />
      <Typography.Paragraph type="secondary" style={{ marginTop: 8 }}>
        {t("按本机时区；须晚于现在、在两年以内。到期进待办并发邮件提醒一次，清空后保存即取消。")}
      </Typography.Paragraph>
    </ActionModal>
  );
}

/** 转交：对象来自可分派员工；业务员转出后自己看不到，由调用方回列表。 */
export function TransferModal({ onTransferred, ...p }: Omit<ActionProps, "onDone"> & { onTransferred: (staffId: string) => void }) {
  const attempt = useAttempt();
  const [staffId, setStaffId] = useState<string>();
  const [note, setNote] = useState("");
  const staff = useQuery({ meta: { silentError: true }, queryKey: ["b2b-assignable-staff"], queryFn: oppApi.assignableStaff });
  const no = p.detail.opportunityNo!;
  const options = (staff.data ?? []).filter((s) => s.id !== p.detail.owner?.id);
  return (
    <ActionModal
      {...p}
      version={p.detail.version}
      title={t("转交商机")}
      okText={t("确认转交")}
      disabled={!staffId}
      dirty={!!staffId || !!note.trim()}
      run={(version) => {
        const body = { version, staffId: staffId!, note: note.trim() || undefined };
        return attempt("transfer", body, (key) => oppApi.transfer(no, body, key));
      }}
      onDone={() => onTransferred(staffId!)}
    >
      {staff.isError && <LoadError error={staff.error} onRetry={() => void staff.refetch()} />}
      <Form layout="vertical" component="div">
        <Form.Item label={t("转交给")} required extra={t("新负责人会收到邮件；转出后非主管看不到这条商机")}>
          <Select
            aria-label={t("转交给")}
            showSearch
            optionFilterProp="label"
            loading={staff.isPending}
            value={staffId}
            onChange={setStaffId}
            options={options.map((s) => ({ value: s.id!, label: s.lead ? t("{{name}}（主管）", { name: s.name ?? "" }) : (s.name ?? s.id) }))}
            notFoundContent={staff.isPending ? t("加载中") : t("没有可转交的员工")}
          />
        </Form.Item>
      </Form>
      <TextField label={t("交接说明（可空）")} value={note} onChange={setNote} max={OPP_LIMITS.transferNote} />
    </ActionModal>
  );
}

/** 合并（主管）：把另一条并到当前这条。 */
export function MergeModal({ source, ...p }: ActionProps & { source?: string }) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const [sourceNo, setSourceNo] = useState(source ?? "");
  const no = p.detail.opportunityNo!;
  const from = sourceNo.trim();
  return (
    <ActionModal
      {...p}
      version={p.detail.version}
      title={t("合并到 {{no}}", { no })}
      okText={t("确认合并")}
      danger
      disabled={!from || from === no}
      dirty={from !== (source ?? "")}
      notFoundText={t("找不到要合并的商机，请核对商机号")}
      run={(version) => {
        const body = { version, sourceNo: from };
        return attempt("merge", body, (key) => oppApi.merge(no, body, key));
      }}
      onDone={() => {
        message.success(t("已合并"));
        p.onDone();
      }}
    >
      <Alert
        type="warning"
        showIcon
        style={{ marginBottom: 12 }}
        message={t("被合并的商机会置为无效，询盘与时间线并到当前这条，不能撤销。已发出的报价保留原号；已成交的商机不能被合并。")}
      />
      <Form layout="vertical" component="div">
        <Form.Item label={t("被合并的商机号")} required>
          <Input aria-label={t("被合并的商机号")} value={sourceNo} maxLength={32} onChange={(e) => setSourceNo(e.target.value)} placeholder="OP-XXXXXXXX" />
        </Form.Item>
      </Form>
    </ActionModal>
  );
}

/** 看联系方式明文：理由必填，每次留痕。 */
export function RevealModal({ no, contact, onRevealed, onClose, onGone }: { no: string; contact: ContactCardData; onRevealed: (r: ContactReveal) => void; onClose: () => void; onGone: () => void }) {
  const [reason, setReason] = useState("");
  return (
    <ActionModal
      title={t("查看联系方式")}
      okText={t("确认查看")}
      disabled={!reason.trim()}
      dirty={!!reason.trim()}
      onClose={onClose}
      onDone={onClose}
      onGone={onGone}
      run={async () => onRevealed(await oppApi.reveal(no, contact.contactId!, reason.trim()))}
    >
      <TextField label={t("查看理由")} required value={reason} onChange={setReason} max={OPP_LIMITS.revealReason} hint={t("每次查看都会记录操作人、时间与理由")} />
    </ActionModal>
  );
}

/** 匿名化联系人（主管且有联系方式权限）：不可逆，理由必填并输入商机号确认。 */
export function AnonymizeModal({ no, contact, onClose, onDone, onGone }: { no: string; contact: ContactCardData; onClose: () => void; onDone: () => void; onGone: () => void }) {
  const { message, modal } = App.useApp();
  const [reason, setReason] = useState("");
  const [typed, setTyped] = useState("");
  return (
    <ActionModal
      title={t("匿名化联系人")}
      okText={t("永久匿名化")}
      danger
      disabled={!reason.trim() || typed.trim() !== no}
      dirty={!!reason.trim() || !!typed.trim()}
      notFoundText={t("找不到这个联系人，请刷新页面")}
      onClose={onClose}
      onGone={onGone}
      onDone={onDone}
      run={async () => {
        const r = await oppApi.anonymize(contact.contactId!, reason.trim());
        if (r.alreadyAnonymized) message.info(t("这个联系人之前已匿名化，已再清理一遍"));
        else message.success(t("已匿名化：涉及商机 {{opps}} 条、询盘 {{inquiries}} 条、附件 {{files}} 个", { opps: r.opportunities ?? 0, inquiries: r.inquiries ?? 0, files: r.attachments ?? 0 }));
        if ((r.filesPending ?? 0) > 0)
          modal.warning({ title: t("附件稍后删除"), content: t("还有 {{n}} 个附件文件没删成，已不能下载，系统每小时重试删除。", { n: r.filesPending }), okText: t("知道了") });
      }}
    >
      <Alert
        type="error"
        showIcon
        style={{ marginBottom: 12 }}
        message={t("不可恢复")}
        description={t("将清除该联系人的姓名、邮箱、电话、询盘文字与附件，以及所涉商机（包括和别的联系人共有的）的全部备注与关闭原因、报价备注与抬头，并作废邮件链接。用于处理删除个人信息的请求。")}
      />
      <TextField label={t("匿名化理由")} required value={reason} onChange={setReason} max={OPP_LIMITS.revealReason} />
      <Form layout="vertical" component="div">
        <Form.Item label={t("输入商机号 {{no}} 确认", { no })} required>
          <Input aria-label={t("输入商机号确认")} value={typed} onChange={(e) => setTyped(e.target.value)} />
        </Form.Item>
      </Form>
    </ActionModal>
  );
}
