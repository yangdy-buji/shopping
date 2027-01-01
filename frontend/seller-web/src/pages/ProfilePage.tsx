import { useQuery } from "@tanstack/react-query";
import { errorMessage, ApiError } from "@yuanyuan/api-client";
import { Alert, App, AutoComplete, Card, Checkbox, Col, Descriptions, Flex, Input, Radio, Row, Select, Skeleton, Steps, Upload } from "antd";
import { useState, type ReactNode } from "react";
import CN_BANKS from "../cnBanks.json";
import { sellerApi, uploadDocument, type S } from "../api";
import { t } from "../i18n";
import { APPLICATION_STATUS, label } from "../labels";
import { useChinaSite } from "../session";
import { AddressFields } from "../ui/Address";
import { Button, Form } from "../ui/async";
import { PageTitle, required, time, useSubmit } from "../ui/common";

type Profile = S["SellerProfile"];
type Doc = S["SellerDocument"];
const DOC_TYPE: Record<string, string> = {
  BUSINESS_LICENSE: t("营业执照"),
  ID_DOCUMENT: t("身份证明"),
  BRAND_AUTHORIZATION: t("品牌授权"),
  INDUSTRY_LICENSE: t("行业许可证"),
  TAX_FORM: t("税务表格"),
  OTHER: t("其他"),
};
/** 后端报错时给的字段名，换成表单上的名称。 */
const FIELD: Record<string, string> = {
  legalName: t("公司或经营者全称"),
  shopName: t("店铺名称"),
  registrationNo: t("登记号"),
  categories: t("打算卖什么"),
  contactName: t("联系人"),
  contactPhone: t("联系电话"),
  documents: t("资质材料"),
  payout: t("收款账户"),
  businessAddress: t("经营地址"),
  returnAddress: t("退货地址"),
  publicEmail: t("对外邮箱"),
};

/** 分步填写：每步含哪些字段，“下一步”只校验这一步，后端或提交时报错按字段跳回对应的步骤。 */
const STEPS: { title: string; fields: string[] }[] = [
  { title: t("经营主体"), fields: ["businessType", "legalName", "registrationNo", "shopName", "categories"] },
  { title: t("联系方式与地址"), fields: ["contactName", "contactPhone", "publicEmail", "businessAddress", "homeAddress", "returnAddress"] },
  { title: t("收款账户"), fields: ["payout"] },
  { title: t("资质材料"), fields: ["documents"] },
  { title: t("核对并提交"), fields: [] },
];
const REVIEW_STEP = STEPS.length - 1;
const stepOf = (field: unknown): number => STEPS.findIndex((s) => s.fields.includes(String(field)));

export function ProfilePage() {
  const [editing, setEditing] = useState<string>();
  const q = useQuery({ queryKey: ["onboarding"], queryFn: sellerApi.onboarding });
  if (q.isPending) return <Skeleton active />;
  const a = q.data?.application;
  return (
    <>
      <PageTitle>{t("店铺资料")}</PageTitle>
      {a && (
        <Alert
          style={{ marginBottom: 16 }}
          showIcon
          type={a.status === "APPROVED" ? "success" : a.status === "REJECTED" ? "error" : "info"}
          title={`${label(APPLICATION_STATUS, a.status)} · ${time(a.reviewedAt ?? a.submittedAt)}`}
          description={a.status === "SUBMITTED" ? t("平台正在审核，结果会发到你的邮箱。审核期间不能修改。") : a.status === "REJECTED" ? t("退回原因：{{note}}。修改后可以重新提交。", { note: a.reviewNote }) : t("修改资料后需要重新审核，审核期间店铺照常经营。")}
        />
      )}
      <ReviewNotice review={q.data?.review} canConfirm={a?.status !== "SUBMITTED"} />
      {a?.profile && a.status !== "REJECTED" && editing !== a.applicationId ? (
        <>
          <ProfileSummary profile={a.profile} />
          {a.status !== "SUBMITTED" && (
            <Button type="primary" size="large" style={{ marginTop: 16 }} onClick={() => setEditing(a.applicationId)}>
              {t("修改资料")}
            </Button>
          )}
        </>
      ) : (
        <ProfileForm key={a?.applicationId ?? "new"} profile={a?.profile} onCancel={editing ? () => setEditing(undefined) : undefined} />
      )}
    </>
  );
}

/** 资料要定期确认（iteration-5 #1069）：到期前提醒，逾期会被暂停，确认后恢复。 */
export function ReviewNotice({ review, canConfirm }: { review?: S["OnboardingState"]["review"]; canConfirm: boolean }) {
  const submit = useSubmit();
  if (!review || !(review.dueSoon || review.suspended)) return null;
  return (
    <Alert
      style={{ marginBottom: 16 }}
      showIcon
      type={review.suspended ? "error" : "warning"}
      title={review.suspended ? t("店铺已暂停：资料没有按时确认") : t("请在 {{due}} 前确认店铺资料", { due: time(review.dueAt) })}
      description={review.suspended ? t("商品已下架。确认资料后店铺恢复，再到商品页重新上架。") : t("核对下面的资料。没有变化就点确认；有变化请修改后提交审核。逾期不确认会暂停店铺。")}
      action={canConfirm && <Button type="primary" onClick={() => submit(() => sellerApi.confirmProfile(), t("已确认"))}>{t("资料没有变化，确认")}</Button>}
    />
  );
}

/** 一行放几个输入框：手机 1 个，平板 2 个，宽屏 3 个。 */
const Field = ({ children }: { children: ReactNode }) => (
  <Col xs={24} md={12} xl={8}>
    {children}
  </Col>
);

function ProfileForm({ profile, onCancel }: { profile?: Profile; onCancel?: () => void }) {
  const [form] = Form.useForm<Profile>();
  const [step, setStep] = useState(0);
  // 走到过的步骤可以直接点回去；改已有资料时各步都填过，全部可点
  const [reached, setReached] = useState(profile ? REVIEW_STEP : 0);
  const china = useChinaSite();
  const submit = useSubmit();
  const { message } = App.useApp();
  const country = china ? "CN" : "US";
  const show = (n: number) => {
    setStep(n);
    setReached((r) => Math.max(r, n));
  };
  const go = async (n: number) => {
    if (n > step && STEPS[step].fields.length > 0) {
      try {
        await form.validateFields(STEPS[step].fields, { recursive: true });
      } catch {
        return;
      }
    }
    show(n);
  };
  const save = async (v: Profile) => {
    const payout = v.payout && Object.values(v.payout).some(Boolean) ? v.payout : undefined;
    const done = await submit(async () => {
      try {
        return await sellerApi.submitOnboarding({
          ...v,
          payout,
          businessAddress: { ...v.businessAddress, country },
          returnAddress: { ...v.returnAddress, country },
        });
      } catch (e) {
        const field = e instanceof ApiError ? String(e.details?.field ?? "").split(".")[0] : "";
        if (FIELD[field]) message.warning(t("请检查：{{field}}", { field: FIELD[field] }));
        if (stepOf(field) >= 0) show(stepOf(field));
        throw e;
      }
    }, t("已提交，请等待审核"));
    if (done) onCancel?.();
  };
  // 各步都留在页面上、只隐藏，来回切换不丢内容，提交时一起校验
  const panel = (n: number, children: ReactNode) => <div style={{ display: step === n ? undefined : "none" }}>{children}</div>;
  return (
    <Form
      form={form}
      layout="vertical"
      initialValues={{ businessType: "COMPANY", documents: [], ...profile }}
      onFinish={save}
      onFinishFailed={({ errorFields }) => show(Math.max(0, stepOf(errorFields[0]?.name[0])))}
    >
      <Card>
        <Steps
          current={step}
          onChange={go}
          items={STEPS.map((s, i) => ({ title: s.title, disabled: i > reached }))}
          style={{ marginBottom: 32 }}
        />
        {panel(
          0,
          <>
            <Form.Item name="businessType" label={t("主体类型")}>
              <Radio.Group options={[{ value: "COMPANY", label: t("公司") }, { value: "INDIVIDUAL", label: china ? t("个体工商户") : t("个人经营者") }]} />
            </Form.Item>
            <Row gutter={24}>
              <Field>
                <Form.Item name="legalName" label={FIELD.legalName} rules={[required]}>
                  <Input maxLength={255} />
                </Form.Item>
              </Field>
              <Field>
                <Form.Item noStyle dependencies={["businessType"]}>
                  {({ getFieldValue }) => (
                    <Form.Item
                      name="registrationNo"
                      label={china ? t("统一社会信用代码") : t("雇主识别号（EIN）")}
                      rules={china || getFieldValue("businessType") === "COMPANY" ? [required] : []}
                      extra={china ? undefined : t("个人经营者没有 EIN 可以不填。请不要填写社会安全号。")}
                    >
                      <Input maxLength={32} />
                    </Form.Item>
                  )}
                </Form.Item>
              </Field>
              <Field>
                <Form.Item name="shopName" label={FIELD.shopName} rules={[required]} extra={t("买家在商品页看到的店铺名")}>
                  <Input maxLength={128} />
                </Form.Item>
              </Field>
              <Col span={24}>
                <Form.Item name="categories" label={FIELD.categories} rules={[required]} extra={t("例如：厨房收纳、宠物用品")}>
                  <Input maxLength={500} />
                </Form.Item>
              </Col>
            </Row>
          </>,
        )}
        {panel(
          1,
          <>
            <Row gutter={24}>
              <Field>
                <Form.Item name="contactName" label={FIELD.contactName} rules={[required]}>
                  <Input maxLength={64} />
                </Form.Item>
              </Field>
              <Field>
                <Form.Item name="contactPhone" label={FIELD.contactPhone} rules={[required]}>
                  <Input maxLength={24} />
                </Form.Item>
              </Field>
              <Field>
                <Form.Item name="publicEmail" label={FIELD.publicEmail} rules={[{ type: "email", message: t("邮箱格式不正确") }]} extra={t("不填就用店长的登录邮箱")}>
                  <Input maxLength={255} />
                </Form.Item>
              </Field>
            </Row>
            <Row gutter={[24, 24]}>
              <Col xs={24} lg={12}>
                <Card type="inner" title={FIELD.businessAddress} style={{ height: "100%" }}>
                  <AddressFields name="businessAddress" />
                  <Form.Item noStyle dependencies={["businessType"]}>
                    {({ getFieldValue }) =>
                      getFieldValue("businessType") === "INDIVIDUAL" && (
                        <Form.Item name="homeAddress" valuePropName="checked" style={{ marginBottom: 0 }}>
                          <Checkbox>{t("这是我的住宅地址，只向买家公开所在省州")}</Checkbox>
                        </Form.Item>
                      )
                    }
                  </Form.Item>
                </Card>
              </Col>
              <Col xs={24} lg={12}>
                <Card
                  type="inner"
                  title={FIELD.returnAddress}
                  style={{ height: "100%" }}
                  extra={<Button size="small" onClick={() => form.setFieldValue("returnAddress", form.getFieldValue("businessAddress"))}>{t("与经营地址相同")}</Button>}
                >
                  <AddressFields name="returnAddress" />
                </Card>
              </Col>
            </Row>
            <p className="muted">{china ? t("全称、统一社会信用代码、经营地址、联系电话和对外邮箱会显示在你的商品页上。") : t("全称、经营地址、联系电话和对外邮箱会显示在你的商品页上。登记号不公开。")}</p>
          </>,
        )}
        {panel(
          2,
          <>
            <p className="muted" style={{ marginTop: 0 }}>{t("货款按月结算到这个账户。保存后只显示账号后四位，不改就保持原样。")}</p>
            <Row gutter={24}>
              {(
                [
                  ["accountHolder", t("户名"), 255],
                  ["bankName", t("银行"), 128],
                  ["bankCode", bankCodeLabel(china), 128],
                  ["accountNo", t("账号"), 64],
                ] as const
              ).map(([key, text, max]) => (
                <Col key={key} xs={24} md={12}>
                  <Form.Item name={["payout", key]} label={text} rules={china ? [required] : []}>
                    {china && key === "bankName" ? <BankInput /> : <Input maxLength={max} autoComplete="off" />}
                  </Form.Item>
                </Col>
              ))}
            </Row>
          </>,
        )}
        {panel(
          3,
          <>
            <p className="muted" style={{ marginTop: 0 }}>{china ? t("必须有营业执照；平台入驻商家的执照审核通过后会向买家公示。支持 PDF 和图片，每个 10 MB 以内。") : t("请上传公司登记文件或身份证明。支持 PDF 和图片，每个 10 MB 以内。")}</p>
            <Form.Item name="documents" rules={[{ type: "array", min: 1, message: t("请至少上传一份材料") }]}>
              <Documents />
            </Form.Item>
          </>,
        )}
        {step === REVIEW_STEP && <ProfileSummary profile={form.getFieldsValue(true) as Profile} onEdit={show} />}
        <Flex gap={12} style={{ marginTop: 24 }}>
          {step > 0 && (
            <Button size="large" onClick={() => show(step - 1)}>
              {t("上一步")}
            </Button>
          )}
          {/* key 不同：不让“下一步”的按钮原地变成提交按钮，免得连点时直接提交 */}
          {step < REVIEW_STEP ? (
            <Button key="next" type="primary" size="large" onClick={() => void go(step + 1)}>
              {t("下一步")}
            </Button>
          ) : (
            <Button key="submit" type="primary" htmlType="submit" size="large">
              {t("提交审核")}
            </Button>
          )}
          {onCancel && (
            <Button type="text" size="large" onClick={onCancel}>
              {t("取消修改")}
            </Button>
          )}
        </Flex>
      </Card>
    </Form>
  );
}

/** 中国站的银行：常见的直接选，可打字筛选；地方银行列不全，允许填列表外的。 */
function BankInput({ value, onChange, id }: { value?: string; onChange?: (v: string) => void; id?: string }) {
  // 点开时列出全部，开始打字才筛选：已填过的银行点开也能换成别的
  const [typed, setTyped] = useState("");
  return (
    <AutoComplete
      id={id}
      value={value}
      placeholder={t("选择或输入银行名称")}
      options={CN_BANKS.filter((b) => b.includes(typed.trim())).map((b) => ({ value: b }))}
      onOpenChange={(open) => open || setTyped("")}
      showSearch={{ onSearch: setTyped }}
      onChange={(v: string) => onChange?.((v ?? "").slice(0, 128))}
    />
  );
}

const bankCodeLabel = (china: boolean) => (china ? t("开户支行") : t("汇款路径号码（Routing number）"));

/** 资料一览：审核中、已通过时看，提交前核对时也用（带“修改”，跳回对应步骤）。 */
function ProfileSummary({ profile: p, onEdit }: { profile: Profile; onEdit?: (step: number) => void }) {
  const china = useChinaSite();
  const address = (a: Profile["businessAddress"]) => (
    <div>
      <div>{china ? [a?.region, a?.city, a?.line1].filter(Boolean).join(" ") : [a?.line1, a?.line2, a?.city, [a?.region, a?.postalCode].filter(Boolean).join(" ")].filter(Boolean).join(", ")}</div>
      <div className="muted">{[a?.contactName, a?.phone].filter(Boolean).join(" ")}</div>
    </div>
  );
  // 与 STEPS 前四步一一对应；材料不是一行行的文字，单独列文件
  const sections: [string, ReactNode][][] = [
    [
      [t("主体类型"), p.businessType === "INDIVIDUAL" ? (china ? t("个体工商户") : t("个人经营者")) : t("公司")],
      [FIELD.legalName, p.legalName],
      [china ? t("统一社会信用代码") : t("雇主识别号（EIN）"), p.registrationNo],
      [FIELD.shopName, p.shopName],
      [FIELD.categories, p.categories],
    ],
    [
      [FIELD.contactName, p.contactName],
      [FIELD.contactPhone, p.contactPhone],
      [FIELD.publicEmail, p.publicEmail || t("店长的登录邮箱")],
      [FIELD.businessAddress, address(p.businessAddress)],
      [FIELD.returnAddress, address(p.returnAddress)],
    ],
    [
      [t("户名"), p.payout?.accountHolder],
      [t("银行"), p.payout?.bankName],
      [bankCodeLabel(china), p.payout?.bankCode],
      [t("账号"), p.payout?.accountNo],
    ],
    [],
  ];
  return (
    <Row gutter={[16, 16]}>
      {sections.map((rows, i) => (
        <Col key={STEPS[i].title} xs={24} lg={12}>
          <Card
            type={onEdit ? "inner" : undefined}
            title={STEPS[i].title}
            style={{ height: "100%" }}
            extra={onEdit && <Button type="link" size="small" aria-label={t("修改{{name}}", { name: STEPS[i].title })} onClick={() => onEdit(i)}>{t("修改")}</Button>}
          >
            {rows.length > 0 ? (
              <Descriptions column={1} size="small" items={rows.map(([label, children]) => ({ key: label, label, children: children || "—" }))} />
            ) : (
              <Documents value={p.documents} readOnly />
            )}
          </Card>
        </Col>
      ))}
    </Row>
  );
}

function Documents({ value = [], onChange, readOnly = false }: { value?: Doc[]; onChange?: (docs: Doc[]) => void; readOnly?: boolean }) {
  const [type, setType] = useState("BUSINESS_LICENSE");
  const [uploading, setUploading] = useState(false);
  const { message } = App.useApp();
  const add = async (file: File) => {
    if (file.size > 10 * 1024 * 1024) {
      message.error(t("文件超过 10 MB"));
      return;
    }
    setUploading(true);
    try {
      onChange?.([...value, { type, key: await uploadDocument(file), fileName: file.name.slice(-128) }]);
    } catch (e) {
      message.error(errorMessage(e, t("上传失败，请重试")));
    } finally {
      setUploading(false);
    }
  };
  return (
    <Flex vertical gap={8}>
      {value.map((d) => (
        <Flex key={d.key} gap={8} align="center">
          <span>{DOC_TYPE[d.type ?? ""] ?? d.type}</span>
          <Button
            type="link"
            onClick={async () => {
              // 先开窗口再取地址：等接口返回后再开会被浏览器当弹窗拦截
              const w = window.open("about:blank", "_blank");
              try {
                const { url } = await sellerApi.documentUrl(d.key!);
                if (w && url) w.location.href = url;
              } catch (e) {
                w?.close();
                message.error(errorMessage(e, t("暂时打不开，请稍后重试")));
              }
            }}
          >
            {d.fileName}
          </Button>
          {!readOnly && <Button size="small" onClick={() => onChange?.(value.filter((x) => x.key !== d.key))}>{t("删除")}</Button>}
        </Flex>
      ))}
      {!readOnly && (
        <Flex gap={8} wrap>
          <Select aria-label={t("材料类型")} style={{ minWidth: 160 }} value={type} onChange={setType} options={Object.entries(DOC_TYPE).map(([v, l]) => ({ value: v, label: l }))} />
          <Upload disabled={uploading} accept="application/pdf,image/png,image/jpeg,image/webp" showUploadList={false} customRequest={async ({ file, onSuccess }) => { await add(file as File); onSuccess?.({}); }}>
            <Button loading={uploading}>{uploading ? t("正在上传…") : t("上传材料")}</Button>
          </Upload>
        </Flex>
      )}
    </Flex>
  );
}
