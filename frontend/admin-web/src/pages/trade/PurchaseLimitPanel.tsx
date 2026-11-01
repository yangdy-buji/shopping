import { useQuery } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Form, InputNumber, Select, Space, Table, Tag } from "antd";
import { tradeAdminApi, type LimitItem } from "../../api";

const WINDOWS = [
  { value: "DAY", label: "每天" },
  { value: "WEEK", label: "每周" },
  { value: "MONTH", label: "每月" },
  { value: "LIFETIME", label: "终身" },
];

interface LimitForm {
  perOrderMax?: number;
  perBuyerMax?: number;
  window?: string;
  hot?: boolean;
}

/**
 * 商品编辑页的限购设置（管理后台 #29“限购与热门标记”；PurchaseLimitApi，scope = OFFER）：单笔上限、每人周期限购（账号、地址、卡、设备合并计数）、热门标记。
 * 保存后立即生效（结算校验与提交计数都按最新规则）。
 */
export function PurchaseLimitPanel({ offerId }: { offerId: string }) {
  const { message } = App.useApp();
  const limits = useQuery({ queryKey: ["purchase-limits", offerId], queryFn: () => tradeAdminApi.limits("OFFER", offerId) });
  const current = limits.data?.[0];
  return (
    <Card size="small" title="限购" style={{ marginTop: 16 }}>
      <Table<LimitItem>
        rowKey="id"
        size="small"
        pagination={false}
        loading={limits.isPending}
        dataSource={limits.data}
        locale={{ emptyText: "未设置（按全站默认单笔 10 件）" }}
        columns={[
          { title: "单笔上限", dataIndex: "perOrderMax", render: (v?: string) => v ?? "—" },
          { title: "每人上限", dataIndex: "perBuyerMax", render: (v?: string) => v ?? "—" },
          { title: "周期", dataIndex: "window", render: (v?: string) => WINDOWS.find((w) => w.value === v)?.label ?? "—" },
          { title: "热门", dataIndex: "hot", render: (v: boolean) => (v ? <Tag color="red">热门</Tag> : "—") },
        ]}
      />
      <Form<LimitForm>
        key={current?.id ?? "new"}
        layout="inline"
        style={{ marginTop: 12 }}
        initialValues={{
          perOrderMax: current?.perOrderMax ? Number(current.perOrderMax) : undefined,
          perBuyerMax: current?.perBuyerMax ? Number(current.perBuyerMax) : undefined,
          window: current?.window ?? "DAY",
          hot: current?.hot ?? false,
        }}
        onFinish={async (v) => {
          try {
            await tradeAdminApi.saveLimit({
              id: current?.id,
              scope: "OFFER",
              scopeId: offerId,
              perOrderMax: v.perOrderMax ? String(v.perOrderMax) : undefined,
              perBuyerMax: v.perBuyerMax ? String(v.perBuyerMax) : undefined,
              window: v.perBuyerMax ? v.window : undefined,
              dimensions: ["ACCOUNT", "ADDRESS", "CARD", "DEVICE"],
              hot: !!v.hot,
            });
            message.success("限购已保存");
            void limits.refetch();
          } catch (e) {
            message.error(e instanceof ApiError ? e.message : "保存失败");
          }
        }}
      >
        <Space wrap>
          <Form.Item name="perOrderMax" label="单笔上限">
            <InputNumber min={1} precision={0} aria-label="单笔上限" />
          </Form.Item>
          <Form.Item name="perBuyerMax" label="每人上限">
            <InputNumber min={1} precision={0} aria-label="每人上限" />
          </Form.Item>
          <Form.Item name="window" label="周期">
            <Select style={{ width: 100 }} options={WINDOWS} aria-label="周期" />
          </Form.Item>
          <Form.Item name="hot" valuePropName="checked">
            <Checkbox>热门</Checkbox>
          </Form.Item>
          <Button htmlType="submit">保存限购</Button>
        </Space>
      </Form>
    </Card>
  );
}
