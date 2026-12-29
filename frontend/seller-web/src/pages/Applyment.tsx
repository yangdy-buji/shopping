import { useQuery } from "@tanstack/react-query";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Checkbox, Flex, Input, QRCode, Radio, Select, Upload } from "antd";
import { useState } from "react";
import { sellerApi, uploadApplymentImage, type S } from "../api";
import { t } from "../i18n";
import { PERM, useCan } from "../session";
import { Button, Form, Modal } from "../ui/async";
import { required, requiredValue, useSubmit } from "../ui/common";

type Values = S["SellerApplymentRequest"] & { licenseLong?: boolean; idLong?: boolean };
type State = { type: "success" | "info" | "warning" | "error"; title: string; description: string; action?: string };

const STATE: Record<string, State> = {
  NONE: { type: "warning", title: t("还没有开通微信支付收款"), description: t("开通后买家才能购买你的商品，货款直接进你的微信支付商户账户。请准备好营业执照、法定代表人或经营者的身份证和结算银行账户。"), action: t("去开通") },
  SUBMITTING: { type: "warning", title: t("上次提交没有收到微信支付的确认"), description: t("请重新提交。资料没有保存，需要再填一次。"), action: t("重新提交") },
  REVIEWING: { type: "info", title: t("微信支付正在审核"), description: t("有结果后这里会更新，需要你处理的步骤也显示在这里。") },
  NEED_VERIFY: { type: "warning", title: t("请完成账户验证"), description: t("按下面的说明打款，或用法定代表人的微信扫码验证。") },
  NEED_SIGN: { type: "warning", title: t("审核通过，请签约"), description: t("请法定代表人或经营者本人用微信扫码签约，签完就能收款。") },
  REJECTED: { type: "error", title: t("申请被驳回"), description: t("请按下面的原因修改后重新提交。资料没有保存，需要再填一次。"), action: t("重新填写") },
  ACTIVE: { type: "success", title: t("微信支付收款已开通"), description: t("平台结算后，货款进入你的微信支付商户账户，再由微信支付结算到你的银行账户。") },
  DISABLED: { type: "error", title: t("微信支付商户账户不能使用"), description: t("账户被微信支付冻结或注销，请联系平台客服。") },
};
/** 后端报错时给的字段名，换成表单上的名称。 */
const FIELD: Record<string, string> = {
  image: t("图片（要 jpg 或 png，2 MB 以内）"),
  shortName: t("商户简称"),
  licenseImage: t("营业执照照片"),
  licenseNumber: t("统一社会信用代码"),
  licenseName: t("执照名称"),
  licenseAddress: t("执照上的地址"),
  licenseTo: t("执照有效期"),
  personName: t("姓名"),
  idNumber: t("身份证号"),
  idFrontImage: t("身份证人像面"),
  idBackImage: t("身份证国徽面"),
  idTo: t("身份证有效期"),
  corporateAccount: t("账户类型"),
  bank: t("开户银行"),
  branch: t("开户支行全称"),
  accountName: t("户名"),
  accountNumber: t("账号"),
  contactPhone: t("手机号"),
};

/** 中国站入驻商家开通微信支付收款（iteration-5 #1072）：资料经平台直接转给微信支付，不保存。 */
export function Applyment() {
  const canOpen = useCan(PERM.PROFILE);
  const [open, setOpen] = useState(false);
  const q = useQuery({ queryKey: ["applyment"], queryFn: sellerApi.applyment, enabled: canOpen });
  if (!canOpen) return <Alert style={{ marginBottom: 16 }} showIcon type="info" title={t("微信支付收款由店长开通和查看。")} />;
  const a = q.data;
  const s = STATE[a?.status ?? ""];
  if (!a || !s) return null;
  return (
    <>
      <Alert
        style={{ marginBottom: 16 }}
        showIcon
        type={s.type}
        title={s.title}
        description={
          <Flex vertical gap={8}>
            <span>{s.description}</span>
            {a.notes?.map((n) => <strong key={n}>{n}</strong>)}
            {a.actionUrl && <QRCode value={a.actionUrl} />}
            {a.accountTail && <span className="muted">{t("结算账号尾号 {{tail}}", { tail: a.accountTail })}</span>}
          </Flex>
        }
        action={s.action && <Button type="primary" onClick={() => setOpen(true)}>{s.action}</Button>}
      />
      {open && <ApplymentForm license={a} onClose={() => setOpen(false)} />}
    </>
  );
}

function ApplymentForm({ license, onClose }: { license: S["SellerApplymentJson"]; onClose: () => void }) {
  const [form] = Form.useForm<Values>();
  const submit = useSubmit();
  const { message } = App.useApp();
  const company = Form.useWatch("company", form) ?? true;
  const corporate = Form.useWatch("corporateAccount", form) ?? true;
  const save = async () => {
    const { licenseLong, idLong, ...v } = await form.validateFields();
    const r = await submit(async () => {
      try {
        return await sellerApi.submitApplyment({
          ...v,
          licenseTo: licenseLong ? undefined : v.licenseTo,
          idTo: idLong ? undefined : v.idTo,
          idNumber: v.idNumber?.toUpperCase(),
          corporateAccount: company || v.corporateAccount,
        });
      } catch (e) {
        const field = e instanceof ApiError ? String(e.details?.field ?? "") : "";
        if (FIELD[field]) message.warning(t("请检查：{{field}}", { field: FIELD[field] }));
        throw e;
      }
    }, t("已提交，等微信支付审核"));
    if (r) onClose();
  };
  const text = (name: keyof Values & string, max: number, extra?: string) => (
    <Form.Item name={name} label={FIELD[name]} rules={[required]} extra={extra}>
      <Input maxLength={max} autoComplete="off" />
    </Form.Item>
  );
  return (
    <Modal open width={720} title={t("开通微信支付收款")} okText={t("提交给微信支付")} onOk={save} onCancel={onClose} mask={{ closable: false }}>
      <Alert type="info" showIcon style={{ marginBottom: 16 }} title={t("证件照片、证件号和银行账号直接转给微信支付，平台不保存。")} />
      <Form form={form} layout="vertical" initialValues={{ company: true, corporateAccount: true }} scrollToFirstError>
        <Form.Item name="company" label={t("主体类型")}>
          <Radio.Group options={[{ value: true, label: t("公司") }, { value: false, label: t("个体工商户") }]} />
        </Form.Item>
        <p className="muted">{t("执照：{{name}}（{{number}}）。和店铺资料一致，要改请先到“店铺资料”修改并通过审核。", { name: license.licenseName, number: license.licenseNumber })}</p>
        <Photo name="licenseImage" />
        {text("licenseAddress", 128)}
        <Period from="licenseFrom" to="licenseTo" long="licenseLong" label={FIELD.licenseTo} />
        {text("shortName", 64, t("买家付款时看到的名称"))}
        <h3>{company ? t("法定代表人") : t("经营者")}</h3>
        {text("personName", 64)}
        <Form.Item name="idNumber" label={FIELD.idNumber} rules={[{ required: true, pattern: /^\d{17}[\dXx]$/, message: t("请填写 18 位身份证号") }]}>
          <Input maxLength={18} autoComplete="off" />
        </Form.Item>
        <Flex gap={24} wrap>
          <Photo name="idFrontImage" />
          <Photo name="idBackImage" />
        </Flex>
        <Period from="idFrom" to="idTo" long="idLong" label={FIELD.idTo} />
        <Form.Item name="contactPhone" label={FIELD.contactPhone} rules={[{ required: true, pattern: /^1\d{10}$/, message: t("请填写 11 位手机号") }]} extra={t("微信支付会给这个手机号发通知，请填本人的")}>
          <Input maxLength={11} />
        </Form.Item>
        <h3>{t("结算银行账户")}</h3>
        {!company && (
          <Form.Item name="corporateAccount" label={FIELD.corporateAccount}>
            <Radio.Group options={[{ value: true, label: t("对公账户") }, { value: false, label: t("经营者个人账户") }]} />
          </Form.Item>
        )}
        {text("accountName", 128, company || corporate ? t("要和执照名称一致") : t("要和经营者姓名一致"))}
        <Form.Item name="bank" label={FIELD.bank} rules={[requiredValue]}>
          <Select showSearch={{ optionFilterProp: "label" }} options={license.banks?.map((value) => ({ value, label: value }))} />
        </Form.Item>
        {text("branch", 128, t("例如：招商银行股份有限公司杭州余杭支行"))}
        <Form.Item name="accountNumber" label={FIELD.accountNumber} rules={[{ required: true, pattern: /^\d{8,30}$/, message: t("账号只能是数字") }]}>
          <Input maxLength={30} autoComplete="off" />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** 证件照：选好就转给微信支付，表单里只留它给的图片标识。 */
function Photo({ name }: { name: string }) {
  return (
    <Form.Item name={name} label={FIELD[name]} rules={[requiredValue]}>
      <PhotoInput label={FIELD[name] ?? name} />
    </Form.Item>
  );
}

function PhotoInput({ value, onChange, label }: { value?: string; onChange?: (id?: string) => void; label: string }) {
  const { message } = App.useApp();
  const upload = async (file: File) => {
    try {
      onChange?.(await uploadApplymentImage(file));
    } catch (e) {
      message.error(errorMessage(e, t("上传失败，请重试")));
    }
  };
  return (
    <Flex gap={8} align="center">
      <Upload accept="image/jpeg,image/png" showUploadList={false} customRequest={async ({ file, onSuccess }) => { await upload(file as File); onSuccess?.({}); }}>
        <Button aria-label={label}>{value ? t("重新上传") : t("上传照片")}</Button>
      </Upload>
      {value && <span>{t("已上传")}</span>}
    </Flex>
  );
}

/** 证件有效期；长期有效不用填截止日期。 */
function Period({ from, to, long, label }: { from: string; to: string; long: string; label?: string }) {
  return (
    <Form.Item label={label} required style={{ marginBottom: 0 }}>
      <Flex gap={8} wrap align="baseline">
        <Form.Item name={from} rules={[requiredValue]}>
          <Input type="date" aria-label={t("{{label}}开始", { label })} />
        </Form.Item>
        <Form.Item noStyle dependencies={[long]}>
          {({ getFieldValue }) =>
            !getFieldValue(long) && (
              <Form.Item name={to} rules={[requiredValue]}>
                <Input type="date" aria-label={t("{{label}}截止", { label })} />
              </Form.Item>
            )
          }
        </Form.Item>
        <Form.Item name={long} valuePropName="checked">
          <Checkbox>{t("长期有效")}</Checkbox>
        </Form.Item>
      </Flex>
    </Form.Item>
  );
}
