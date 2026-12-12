import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  App,
  Card,
  DatePicker,
  Input,
  InputNumber,
  Select,
  Space,
  Table,
} from "antd";
import { Button, Form } from "../../ui/async";
import { catalogApi, offerApi, type WarrantyItem } from "../../api";
import { ImageInput } from "./ImageInput";
import { t } from "../../i18n";
import { useFail } from "./offerShared";

/** 商品管理“保修与品牌授权”页签（从 OffersPage 拆出）。 */
export function TermsTab() {
  const { message } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  const warranties = useQuery({ queryKey: ["warranties"], queryFn: offerApi.warranties });
  const brands = useQuery({ queryKey: ["catalog-brands"], queryFn: catalogApi.brands });

  return (
    <Space direction="vertical" style={{ width: "100%" }} size="large">
      <Card size="small" title={t("店铺保修条款（购买前公示）")}>
        <Table<WarrantyItem>
          rowKey="termsId"
          size="small"
          pagination={false}
          dataSource={warranties.data}
          columns={[
            { title: t("名称"), dataIndex: "name" },
            { title: t("天数"), dataIndex: "durationDays" },
            { title: t("版本"), dataIndex: "version" },
          ]}
        />
        <Form
          name="offers-5"
          layout="inline"
          style={{ marginTop: 12 }}
          onFinish={async (v: { name: string; durationDays: number; coverage: string }) => {
            try {
              await offerApi.createWarranty({ ...v, enabled: true });
              message.success(t("已保存"));
              void qc.invalidateQueries({ queryKey: ["warranties"] });
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item name="name" rules={[{ required: true }]}>
            <Input placeholder={t("名称")} aria-label={t("保修名称")} />
          </Form.Item>
          <Form.Item name="durationDays" rules={[{ required: true }]}>
            <InputNumber min={1} placeholder={t("天数")} aria-label={t("保修天数")} />
          </Form.Item>
          <Form.Item name="coverage" rules={[{ required: true }]}>
            <Input placeholder={t("保修范围与排除项")} aria-label={t("保修范围")} />
          </Form.Item>
          <Button htmlType="submit">{t("新增条款")}</Button>
        </Form>
      </Card>
      <Card size="small" title={t("提交品牌授权（审核通过后，命中产品库的该品牌商品走快速通道）")}>
        <Form
          name="offers-6"
          layout="vertical"
          onFinish={async (v: { brandId: string; authType: string; evidence: string; validTo?: { format: (f: string) => string } }) => {
            try {
              await offerApi.submitBrandAuth({ brandId: v.brandId, authType: v.authType, evidence: [v.evidence], validTo: v.validTo?.format("YYYY-MM-DD") });
              message.success(t("已提交，等待审核"));
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label={t("品牌")} name="brandId" rules={[{ required: true }]}>
            <Select aria-label={t("授权品牌")} options={(brands.data ?? []).map((b) => ({ value: b.brandId!, label: b.name }))} />
          </Form.Item>
          <Form.Item label={t("授权类型")} name="authType" rules={[{ required: true }]}>
            <Select
              aria-label={t("授权类型")}
              options={[{ value: "BRAND_OWNER", label: t("品牌方") }, { value: "AUTHORIZED_DEALER", label: t("授权经销商") }, { value: "INVOICE", label: t("进货凭证") }]}
            />
          </Form.Item>
          <Form.Item label={t("授权文件")} name="evidence" rules={[{ required: true }]}>
            <ImageInput />
          </Form.Item>
          <Form.Item label={t("有效期至")} name="validTo">
            <DatePicker />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("提交")}</Button>
        </Form>
      </Card>
    </Space>
  );
}
