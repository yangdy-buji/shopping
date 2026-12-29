import { useQuery } from "@tanstack/react-query";
import { errorMessage, ApiError } from "@yuanyuan/api-client";
import { Alert, App, Card, Checkbox, Flex, Input, Radio, Select, Skeleton, Upload } from "antd";
import { useState } from "react";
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

export function ProfilePage() {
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
      <ProfileForm key={a?.applicationId ?? "new"} profile={a?.profile} readOnly={a?.status === "SUBMITTED"} />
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

function ProfileForm({ profile, readOnly }: { profile?: Profile; readOnly: boolean }) {
  const [form] = Form.useForm<Profile>();
  const china = useChinaSite();
  const submit = useSubmit();
  const { message } = App.useApp();
  const country = china ? "CN" : "US";
  const save = async (v: Profile) => {
    const payout = v.payout && Object.values(v.payout).some(Boolean) ? v.payout : undefined;
    await submit(async () => {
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
        throw e;
      }
    }, t("已提交，请等待审核"));
  };
  return (
    <Form form={form} layout="vertical" disabled={readOnly} initialValues={{ businessType: "COMPANY", documents: [], ...profile }} onFinish={save} style={{ maxWidth: 760 }} scrollToFirstError>
      <Card title={t("经营主体")} style={{ marginBottom: 16 }}>
        <Form.Item name="businessType" label={t("主体类型")}>
          <Radio.Group options={[{ value: "COMPANY", label: t("公司") }, { value: "INDIVIDUAL", label: china ? t("个体工商户") : t("个人经营者") }]} />
        </Form.Item>
        <Form.Item name="legalName" label={FIELD.legalName} rules={[required]}>
          <Input maxLength={255} />
        </Form.Item>
        <Form.Item noStyle dependencies={["businessType"]}>
          {({ getFieldValue }) => (
            <Form.Item
              name="registrationNo"
              label={china ? t("统一社会信用代码") : t("雇主识别号（EIN）")}
              rules={china || getFieldValue("businessType") === "COMPANY" ? [required] : []}
              extra={china ? undefined : t("个人经营者没有 EIN 可以不填。请不要填写社会安全号。")}
            >
              <Input maxLength={32} style={{ maxWidth: 320 }} />
            </Form.Item>
          )}
        </Form.Item>
        <Form.Item name="shopName" label={FIELD.shopName} rules={[required]} extra={t("买家在商品页看到的店铺名")}>
          <Input maxLength={128} />
        </Form.Item>
        <Form.Item name="categories" label={FIELD.categories} rules={[required]} extra={t("例如：厨房收纳、宠物用品")}>
          <Input maxLength={500} />
        </Form.Item>
        <Flex gap={16} wrap>
          <Form.Item name="contactName" label={FIELD.contactName} rules={[required]}>
            <Input maxLength={64} />
          </Form.Item>
          <Form.Item name="contactPhone" label={FIELD.contactPhone} rules={[required]}>
            <Input maxLength={24} />
          </Form.Item>
          <Form.Item name="publicEmail" label={FIELD.publicEmail} rules={[{ type: "email", message: t("邮箱格式不正确") }]} extra={t("不填就用店长的登录邮箱")}>
            <Input maxLength={255} />
          </Form.Item>
        </Flex>
        <p className="muted" style={{ margin: 0 }}>{china ? t("全称、统一社会信用代码、经营地址、联系电话和对外邮箱会显示在你的商品页上。") : t("全称、经营地址、联系电话和对外邮箱会显示在你的商品页上。登记号不公开。")}</p>
      </Card>
      <Card title={FIELD.businessAddress} style={{ marginBottom: 16 }}>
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
      <Card
        title={FIELD.returnAddress}
        style={{ marginBottom: 16 }}
        extra={<Button size="small" onClick={() => form.setFieldValue("returnAddress", form.getFieldValue("businessAddress"))}>{t("与经营地址相同")}</Button>}
      >
        <AddressFields name="returnAddress" />
      </Card>
      <Card title={FIELD.payout} style={{ marginBottom: 16 }}>
        <p className="muted" style={{ marginTop: 0 }}>{t("货款按月结算到这个账户。保存后只显示账号后四位，不改就保持原样。")}</p>
        <Form.Item name={["payout", "accountHolder"]} label={t("户名")} rules={china ? [required] : []}>
          <Input maxLength={255} />
        </Form.Item>
        <Form.Item name={["payout", "bankName"]} label={t("银行")} rules={china ? [required] : []}>
          <Input maxLength={128} />
        </Form.Item>
        <Form.Item name={["payout", "bankCode"]} label={china ? t("开户支行") : t("汇款路径号码（Routing number）")} rules={china ? [required] : []}>
          <Input maxLength={128} />
        </Form.Item>
        <Form.Item name={["payout", "accountNo"]} label={t("账号")} rules={china ? [required] : []}>
          <Input maxLength={64} autoComplete="off" />
        </Form.Item>
      </Card>
      <Card title={FIELD.documents} style={{ marginBottom: 16 }}>
        <p className="muted" style={{ marginTop: 0 }}>{china ? t("必须有营业执照；平台入驻商家的执照审核通过后会向买家公示。支持 PDF 和图片，每个 10 MB 以内。") : t("请上传公司登记文件或身份证明。支持 PDF 和图片，每个 10 MB 以内。")}</p>
        <Form.Item name="documents" rules={[{ type: "array", min: 1, message: t("请至少上传一份材料") }]}>
          <Documents readOnly={readOnly} />
        </Form.Item>
      </Card>
      {!readOnly && (
        <Button type="primary" htmlType="submit" size="large">
          {t("提交审核")}
        </Button>
      )}
    </Form>
  );
}

function Documents({ value = [], onChange, readOnly }: { value?: Doc[]; onChange?: (docs: Doc[]) => void; readOnly: boolean }) {
  const [type, setType] = useState("BUSINESS_LICENSE");
  const { message } = App.useApp();
  const add = async (file: File) => {
    if (file.size > 10 * 1024 * 1024) {
      message.error(t("文件超过 10 MB"));
      return;
    }
    try {
      onChange?.([...value, { type, key: await uploadDocument(file), fileName: file.name.slice(-128) }]);
    } catch (e) {
      message.error(errorMessage(e, t("上传失败，请重试")));
    }
  };
  return (
    <Flex vertical gap={8}>
      {value.map((d) => (
        <Flex key={d.key} gap={8} align="center">
          <span>{DOC_TYPE[d.type ?? ""] ?? d.type}</span>
          <Button
            type="link"
            disabled={false}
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
          <Upload accept="application/pdf,image/png,image/jpeg,image/webp" showUploadList={false} customRequest={async ({ file, onSuccess }) => { await add(file as File); onSuccess?.({}); }}>
            <Button>{t("上传材料")}</Button>
          </Upload>
        </Flex>
      )}
    </Flex>
  );
}
