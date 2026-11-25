import { Alert, App, Button, Checkbox, Form, Input, Select, Space, Typography } from "antd";
import { useState } from "react";
import { label } from "../../dict";
import { t } from "../../i18n";
import { ActionModal } from "./ActionModal";
import { TextField } from "./OpportunityActions";
import { useAttempt, useB2bPerms } from "./b2bApi";
import { ADOPTABLE, COMPANY_LIMITS, companyApi, type CompanyDetailData } from "./companyApi";
import { DIFF_FIELD, LANGUAGE, oppApi, type ContactReveal } from "./opportunityApi";
import { HIDE_PLAIN_AFTER_MS, useHiddenTimeout } from "./useHiddenTimeout";

/** 弹窗共用：看不到了回列表，冲突时取最新版本。 */
export interface CompanyModalProps {
  onClose: () => void;
  onDone: () => void;
  onGone: () => void;
}

const GONE = () => t("这家公司或联系人已不可见（相关商机可能被转走），需要的内容请先复制。");
const orNull = (s: string) => s.trim() || undefined;

/** 改公司资料：整份保存；冲突保留输入，刷新后再提交。 */
export function EditCompanyModal({ company, reload, ...p }: CompanyModalProps & { company: CompanyDetailData; reload: () => Promise<number | undefined> }) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const initial = { name: company.name ?? "", market: company.market ?? "", website: company.website ?? "", scaleNote: company.scaleNote ?? "" };
  const [v, setV] = useState(initial);
  const set = (patch: Partial<typeof v>) => setV((x) => ({ ...x, ...patch }));
  const dirty = JSON.stringify(v) !== JSON.stringify(initial);
  return (
    <ActionModal
      {...p}
      title={t("改公司资料")}
      okText={t("保存")}
      version={company.version}
      reload={reload}
      goneText={GONE()}
      disabled={!v.name.trim() || !dirty}
      dirty={dirty}
      run={(version) => {
        const body = { version, name: v.name.trim(), market: orNull(v.market), website: orNull(v.website), scaleNote: orNull(v.scaleNote) };
        return attempt("company", body, (key) => companyApi.save(company.companyId!, body, key));
      }}
      onDone={() => {
        message.success(t("已保存"));
        p.onDone();
      }}
    >
      <Form layout="vertical" component="div">
        <Form.Item label={t("公司名")} required extra={t("改名后，同名同邮箱域名的新询盘会归到这家公司")}>
          <Input aria-label={t("公司名")} value={v.name} maxLength={COMPANY_LIMITS.name} onChange={(e) => set({ name: e.target.value })} />
        </Form.Item>
        <Form.Item label={t("国家 / 市场")}>
          <Input aria-label={t("国家 / 市场")} value={v.market} maxLength={COMPANY_LIMITS.market} onChange={(e) => set({ market: e.target.value })} />
        </Form.Item>
        <Form.Item label={t("网站")} extra={t("只收 http / https 地址，没写协议按 https")}>
          <Input aria-label={t("网站")} value={v.website} maxLength={COMPANY_LIMITS.website} onChange={(e) => set({ website: e.target.value })} placeholder="https://" />
        </Form.Item>
        <Form.Item label={t("规模备注")} extra={t("只写公司情况，不要写联系人的姓名、邮箱或电话")}>
          <Input.TextArea aria-label={t("规模备注")} rows={3} showCount value={v.scaleNote} maxLength={COMPANY_LIMITS.scaleNote} onChange={(e) => set({ scaleNote: e.target.value })} />
        </Form.Item>
      </Form>
    </ActionModal>
  );
}

/** 联系人（公司页与商机页的卡片都有这些字段）。 */
export interface ContactRef {
  contactId?: string;
  version?: number;
  name?: string;
  phone?: string;
  email?: string;
  language?: string;
}

/** 更正姓名、电话、语言：不填的不改；电话可以清掉。 */
export function CorrectContactModal({ contact, reload, ...p }: CompanyModalProps & { contact: ContactRef; reload: () => Promise<number | undefined> }) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const [name, setName] = useState("");
  const [phone, setPhone] = useState("");
  const [clearPhone, setClearPhone] = useState(false);
  const [language, setLanguage] = useState(contact.language);
  const [reason, setReason] = useState("");
  const { canContact } = useB2bPerms();
  const touchesContact = !!name.trim() || !!phone.trim() || clearPhone;
  const dirty = !!name.trim() || !!phone.trim() || clearPhone || language !== contact.language;
  return (
    <ActionModal
      {...p}
      title={t("更正联系人")}
      okText={t("保存")}
      version={contact.version}
      reload={reload}
      goneText={GONE()}
      disabled={!dirty || (touchesContact && !reason.trim())}
      dirty={dirty || !!reason.trim()}
      run={(version) => {
        const body = {
          version,
          reason: touchesContact ? reason.trim() : undefined,
          name: orNull(name),
          phone: clearPhone ? "" : orNull(phone),
          language: language !== contact.language ? language : undefined,
        };
        return attempt("correct", body, (key) => companyApi.correct(contact.contactId!, body, key));
      }}
      onDone={() => {
        message.success(t("已更正"));
        p.onDone();
      }}
    >
      <Typography.Paragraph type="secondary">{t("不填的不改；操作会记录操作人与改了哪些项。")}</Typography.Paragraph>
      {!canContact && <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t("改姓名、电话需要“联系方式”权限，这里只能改语言。")} />}
      <Form layout="vertical" component="div">
        {canContact && (
          <>
            <Form.Item label={t("姓名")} extra={t("现在：{{text}}", { text: contact.name || "—" })}>
              <Input aria-label={t("姓名")} value={name} maxLength={COMPANY_LIMITS.contactName} autoComplete="off" onChange={(e) => setName(e.target.value)} />
            </Form.Item>
            <Form.Item label={t("电话")} extra={t("现在：{{text}}", { text: contact.phone || "—" })}>
              <Space.Compact block>
                <Input aria-label={t("电话")} value={phone} disabled={clearPhone} maxLength={COMPANY_LIMITS.phone} autoComplete="off" onChange={(e) => setPhone(e.target.value)} />
              </Space.Compact>
              <Checkbox checked={clearPhone} onChange={(e) => setClearPhone(e.target.checked)}>
                {t("清掉电话")}
              </Checkbox>
            </Form.Item>
          </>
        )}
        <Form.Item label={t("语言")}>
          <Select aria-label={t("语言")} value={language} options={Object.entries(LANGUAGE).map(([value, l]) => ({ value, label: l }))} onChange={setLanguage} />
        </Form.Item>
      </Form>
      {touchesContact && <TextField label={t("更正理由")} required value={reason} onChange={setReason} max={COMPANY_LIMITS.reason} hint={t("不要在理由里写客户的姓名、邮箱或电话")} />}
    </ActionModal>
  );
}

/** 更正邮箱（主管且有联系方式权限）：旧邮箱立即失效，新邮箱要验证；理由必填。 */
export function CorrectEmailModal({ contact, email: prefilled, reload, ...p }: CompanyModalProps & { contact: ContactRef; email?: string; reload: () => Promise<number | undefined> }) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const [email, setEmail] = useState(prefilled ?? "");
  // 明文邮箱：离开页面 10 分钟就收起
  useHiddenTimeout(HIDE_PLAIN_AFTER_MS, p.onClose);
  const [reason, setReason] = useState("");
  const valid = /^\S+@\S+\.\S+$/.test(email.trim());
  return (
    <ActionModal
      {...p}
      title={t("更正邮箱")}
      okText={t("确认更正")}
      danger
      version={contact.version}
      reload={reload}
      goneText={GONE()}
      disabled={!valid || !reason.trim()}
      dirty={email.trim() !== (prefilled ?? "") || !!reason.trim()}
      run={(version) => {
        const body = { version, email: email.trim(), reason: reason.trim() };
        return attempt("email", body, (key) => companyApi.correctEmail(contact.contactId!, body, key));
      }}
      onDone={() => {
        message.success(t("已更正，验证链接会发到新邮箱"));
        p.onDone();
      }}
    >
      <Alert
        type="warning"
        showIcon
        style={{ marginBottom: 12 }}
        message={t("旧邮箱登录的会话与发过的链接立即失效，联系人回到“未验证”，验证链接会发到新邮箱；旧邮箱验证过的会收到更正通知。历史询盘与报价会归新邮箱可见，请先确认是本人。7 天内主管可以撤销。")}
      />
      <Form layout="vertical" component="div">
        <Form.Item label={t("新邮箱")} required extra={t("现在：{{text}}", { text: contact.email || "—" })}>
          <Input aria-label={t("新邮箱")} type="email" value={email} maxLength={COMPANY_LIMITS.email} autoComplete="off" onChange={(e) => setEmail(e.target.value)} />
        </Form.Item>
      </Form>
      <TextField label={t("更正理由")} required value={reason} onChange={setReason} max={COMPANY_LIMITS.reason} hint={t("不要在理由里写客户的姓名、邮箱或电话")} />
    </ActionModal>
  );
}

/** 撤销最近一次邮箱更正（主管且有联系方式权限，7 天内）：恢复旧邮箱与更正前的状态。 */
export function RevertEmailModal({ contact, reload, ...p }: CompanyModalProps & { contact: ContactRef; reload: () => Promise<number | undefined> }) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const [reason, setReason] = useState("");
  return (
    <ActionModal
      {...p}
      title={t("撤销邮箱更正")}
      okText={t("确认撤销")}
      danger
      version={contact.version}
      reload={reload}
      goneText={GONE()}
      disabled={!reason.trim()}
      dirty={!!reason.trim()}
      run={(version) => {
        const body = { version, reason: reason.trim() };
        return attempt("revert", body, (key) => companyApi.revertEmail(contact.contactId!, body, key));
      }}
      onDone={() => {
        message.success(t("已恢复旧邮箱"));
        p.onDone();
      }}
    >
      <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t("恢复更正前的邮箱与验证状态；新邮箱登录的会话与发过的链接立即失效。")} />
      <TextField label={t("撤销理由")} required value={reason} onChange={setReason} max={COMPANY_LIMITS.reason} hint={t("不要在理由里写客户的姓名、邮箱或电话")} />
    </ActionModal>
  );
}

/**
 * 采纳询盘里填的内容：先填理由看明文（留痕），再勾选要采纳的项。邮箱不在这里采纳，主管转去更正邮箱。
 */
export function AdoptDiffModal({ contact, inquiryNo, opportunityNo, diffFields, canCorrectEmail, reload, onCorrectEmail, ...p }: CompanyModalProps & {
  contact: ContactRef;
  inquiryNo: string;
  opportunityNo: string;
  diffFields: string[];
  canCorrectEmail: boolean;
  reload: () => Promise<number | undefined>;
  onCorrectEmail: (email: string) => void;
}) {
  const { message } = App.useApp();
  const attempt = useAttempt();
  const [reason, setReason] = useState("");
  // 明文只放组件状态
  const [plain, setPlain] = useState<ContactReveal>();
  const [picked, setPicked] = useState<string[]>([]);
  useHiddenTimeout(HIDE_PLAIN_AFTER_MS, () => setPlain(undefined));
  if (!plain)
    return (
      <ActionModal
        key="reveal"
        {...p}
        title={t("询盘 {{no}} 里填写的内容", { no: inquiryNo })}
        okText={t("查看填写内容")}
        disabled={!reason.trim()}
        dirty={!!reason.trim()}
        goneText={GONE()}
        onDone={() => undefined}
        run={async () => setPlain(await oppApi.reveal(opportunityNo, contact.contactId!, reason.trim()))}
      >
        <Typography.Paragraph>
          {t("与联系人资料不一致的项：{{fields}}", { fields: diffFields.map((f) => label(DIFF_FIELD, f)).join("、") })}
        </Typography.Paragraph>
        <TextField label={t("查看理由")} required value={reason} onChange={setReason} max={COMPANY_LIMITS.reason} hint={t("每次查看都会记录操作人、时间与理由")} />
      </ActionModal>
    );
  const typed: Record<string, string> = plain.diffs?.[inquiryNo] ?? {};
  const now: Record<string, string | undefined> = { contactName: plain.name, phone: plain.phone, company: plain.company, email: plain.email };
  const adoptable = ADOPTABLE.filter((f) => f in typed);
  return (
    // 与上一步不是同一个弹窗：版本号、加载状态各自从头
    <ActionModal
      key="adopt"
      {...p}
      title={t("采纳到联系人资料")}
      okText={t("采纳所选")}
      version={contact.version}
      reload={reload}
      goneText={GONE()}
      disabled={picked.length === 0}
      dirty={picked.length > 0}
      run={(version) => {
        const body = { version, inquiryNo, fields: picked, reason: reason.trim() };
        return attempt("adopt", body, (key) => companyApi.adopt(contact.contactId!, body, key));
      }}
      onDone={() => {
        message.success(t("已采纳"));
        p.onDone();
      }}
    >
      <Typography.Paragraph type="secondary">{t("询盘可能是别人填的，采纳前请与客户核对。公司名：公司只有这一位联系人时改名，否则把他改挂到另一家，不影响同事。")}</Typography.Paragraph>
      {Object.keys(typed).length === 0 && <Typography.Paragraph>{t("现在没有差异了")}</Typography.Paragraph>}
      <Checkbox.Group value={picked} onChange={(x) => setPicked(x as string[])}>
        <Space direction="vertical">
          {adoptable.map((f) => (
            <Checkbox key={f} value={f}>
              {t("{{field}}：{{from}} → {{to}}", { field: label(DIFF_FIELD, f), from: now[f] || "—", to: typed[f] ?? "" })}
            </Checkbox>
          ))}
        </Space>
      </Checkbox.Group>
      {typed.email && (
        <div style={{ marginTop: 12 }}>
          <Space wrap>
            <span>{t("{{field}}：{{from}} → {{to}}", { field: t("邮箱"), from: now.email || "—", to: typed.email })}</span>
            {canCorrectEmail ? (
              <Button size="small" onClick={() => onCorrectEmail(typed.email!)}>
                {t("更正邮箱")}
              </Button>
            ) : (
              <Typography.Text type="secondary">{t("邮箱由主管更正")}</Typography.Text>
            )}
          </Space>
        </div>
      )}
    </ActionModal>
  );
}
