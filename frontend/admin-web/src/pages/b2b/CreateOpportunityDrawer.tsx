import { useQuery } from "@tanstack/react-query";
import { errorMessage, newIdempotencyKey } from "@yuanyuan/api-client";
import { Alert, App, Button, Drawer, Form, Input, Select, Space, Tag } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { ListingPicker } from "./ListingPicker";
import { useAttempt, useB2bPerms } from "./b2bApi";
import { LANGUAGE, OPP_LIMITS, OPP_TYPE, errorField, hasCode, oppApi, type OpportunityCreate } from "./opportunityApi";
import { useCloseGuard, useUnloadGuard } from "../../ui/useCloseGuard";

interface Values {
  type: NonNullable<OpportunityCreate["type"]>;
  company: string;
  contactName: string;
  email: string;
  phone?: string;
  market: string;
  language: string;
  quantityNote?: string;
  productNote?: string;
  message?: string;
  ownerId?: string;
}

const text = (v?: string) => v?.trim() || undefined;

/** 手工建商机（来源“手工录入”，不给买家发确认信）。requestId 每次打开一个，重试沿用，不会重复建。 */
export function CreateOpportunityDrawer({ onClose, onCreated }: { onClose: () => void; onCreated: (opportunityNo: string) => void }) {
  const { message } = App.useApp();
  const perms = useB2bPerms();
  const attempt = useAttempt();
  const [form] = Form.useForm<Values>();
  const [requestId] = useState(newIdempotencyKey);
  const [picked, setPicked] = useState<{ slug: string; name: string }[]>([]);
  const [dirty, setDirty] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const staff = useQuery({ meta: { silentError: true }, queryKey: ["b2b-assignable-staff"], queryFn: oppApi.assignableStaff, enabled: perms.isLead });
  const close = useCloseGuard(dirty, onClose);
  useUnloadGuard(dirty);

  const submit = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const body: OpportunityCreate = {
      requestId,
      type: v.type,
      company: v.company.trim(),
      contactName: v.contactName.trim(),
      email: v.email.trim(),
      phone: text(v.phone),
      market: v.market.trim(),
      language: v.language,
      quantityNote: text(v.quantityNote),
      productNote: text(v.productNote),
      message: text(v.message),
      listingSlugs: picked.map((p) => p.slug),
      ownerId: perms.isLead ? v.ownerId : undefined,
    };
    setBusy(true);
    setError(undefined);
    try {
      const r = await attempt("create", body, (key) => oppApi.create(body, key));
      message.success(t("已建商机 {{no}}", { no: r.opportunityNo ?? "" }));
      onCreated(r.opportunityNo!);
    } catch (e) {
      if (hasCode(e, "COMMON_IDEMPOTENCY_KEY_REUSED")) setError(t("这次录入之前已提交成功（内容与现在的不同），请关闭后到列表里查看，不要重复建。"));
      else {
        const m = errorMessage(e, t("操作失败"));
        setError(m);
        const field = errorField(e);
        if (field) form.setFields([{ name: field as keyof Values, errors: [m] }]);
      }
    } finally {
      setBusy(false);
    }
  };

  return (
    <Drawer
      open
      width={720}
      destroyOnHidden
      onClose={() => !busy && close()}
      title={t("手工建商机")}
      footer={
        <Button type="primary" loading={busy} onClick={submit}>
          {t("建商机")}
        </Button>
      }
    >
      {error && <Alert type="error" showIcon style={{ marginBottom: 16 }} message={error} />}
      <Form<Values> form={form} layout="vertical" disabled={busy} initialValues={{ type: "WHOLESALE", language: "en" }} onValuesChange={() => setDirty(true)}>
        <Form.Item label={t("类型")} name="type" rules={[{ required: true }]}>
          <Select aria-label={t("类型")} options={Object.entries(OPP_TYPE).map(([value, l]) => ({ value, label: l }))} />
        </Form.Item>
        <Form.Item label={t("公司")} name="company" rules={[{ required: true, whitespace: true, message: t("请填写公司") }]}>
          <Input maxLength={OPP_LIMITS.company} />
        </Form.Item>
        <Form.Item label={t("联系人姓名")} name="contactName" rules={[{ required: true, whitespace: true, message: t("请填写联系人姓名") }]}>
          <Input maxLength={OPP_LIMITS.contactName} />
        </Form.Item>
        <Form.Item label={t("邮箱")} name="email" rules={[{ required: true, type: "email", transform: (v?: string) => v?.trim(), message: t("请填写正确的邮箱") }]}>
          <Input maxLength={OPP_LIMITS.email} autoComplete="off" />
        </Form.Item>
        <Form.Item label={t("电话")} name="phone">
          <Input maxLength={OPP_LIMITS.phone} autoComplete="off" />
        </Form.Item>
        <Form.Item label={t("目标市场")} name="market" rules={[{ required: true, whitespace: true, message: t("请填写目标市场") }]}>
          <Input maxLength={OPP_LIMITS.market} placeholder="US" />
        </Form.Item>
        <Form.Item label={t("买家语言")} name="language" rules={[{ required: true }]} extra={t("邮件与报价单用这个语言")}>
          <Select aria-label={t("买家语言")} options={Object.entries(LANGUAGE).map(([value, l]) => ({ value, label: l }))} />
        </Form.Item>
        {perms.canListing && (
          <Form.Item label={t("意向商品")} extra={t("只能选已发布的展示商品，最多 {{n}} 个", { n: OPP_LIMITS.listings })}>
            <Space orientation="vertical">
              <ListingPicker
                label={t("选择意向商品")}
                publishedOnly
                onPick={(l) => {
                  if (!l.slug || picked.some((p) => p.slug === l.slug) || picked.length >= OPP_LIMITS.listings) return;
                  setPicked([...picked, { slug: l.slug, name: `${l.refNo ?? ""} ${l.content?.title?.zh || l.content?.title?.en || l.slug}`.trim() }]);
                  setDirty(true);
                }}
              />
              <div>
                {picked.map((p) => (
                  <Tag key={p.slug} closable onClose={() => setPicked(picked.filter((x) => x.slug !== p.slug))}>
                    {p.name}
                  </Tag>
                ))}
              </div>
            </Space>
          </Form.Item>
        )}
        <Form.Item label={t("产品说明")} name="productNote">
          <Input maxLength={OPP_LIMITS.productNote} />
        </Form.Item>
        <Form.Item label={t("数量")} name="quantityNote">
          <Input maxLength={OPP_LIMITS.quantityNote} />
        </Form.Item>
        <Form.Item label={t("留言")} name="message">
          <Input.TextArea rows={4} maxLength={OPP_LIMITS.message} showCount />
        </Form.Item>
        {perms.isLead && (
          <Form.Item label={t("负责人")} name="ownerId" extra={t("不选则按分派规则")}>
            <Select
              aria-label={t("负责人")}
              allowClear
              showSearch
              optionFilterProp="label"
              loading={staff.isFetching}
              notFoundContent={staff.isError ? t("加载失败") : undefined}
              options={(staff.data ?? []).map((s) => ({ value: s.id!, label: s.name ?? s.id }))}
            />
          </Form.Item>
        )}
      </Form>
    </Drawer>
  );
}
