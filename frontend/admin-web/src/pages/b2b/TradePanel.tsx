import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Descriptions, Input, InputNumber, Modal, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { b2bApi, isConflict, useAttempt, type B2bProductTrade } from "./b2bApi";

const PRICE = /^\d{1,16}(\.\d{1,2})?$/;

/**
 * 展示商品的“内部贸易信息”（b2b:cost，b2b-#44）：各关联产品的 EXW 底价、交货条件、起订量与规格表原始行。
 * 只在后台、只给有底价权限的员工；站点、AI 接待、询盘页都不出现。
 */
export function TradePanel({ listingId }: { listingId: string }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const attempt = useAttempt();
  const rows = useQuery({ meta: { silentError: true }, queryKey: ["b2b-listing-trade", listingId], queryFn: () => b2bApi.listingTrade(listingId) });
  const [editing, setEditing] = useState<B2bProductTrade>();
  const [raw, setRaw] = useState<B2bProductTrade>();
  const [form, setForm] = useState<{ floorPrice: string; currency: string; incoterm: string; moqQty?: number }>({ floorPrice: "", currency: "", incoterm: "" });
  const [busy, setBusy] = useState(false);

  const open = (r: B2bProductTrade) => {
    setEditing(r);
    setForm({ floorPrice: r.floorPrice ?? "", currency: r.currency ?? "", incoterm: r.incoterm ?? "", moqQty: r.moqQty ?? undefined });
  };
  const priceOk = form.floorPrice.trim() === "" ? form.currency.trim() === "" : PRICE.test(form.floorPrice.trim()) && /^[A-Za-z]{3}$/.test(form.currency.trim());

  const save = async () => {
    if (!editing) return;
    const body = {
      version: editing.version ?? undefined,
      floorPrice: form.floorPrice.trim(),
      currency: form.currency.trim().toUpperCase() || undefined,
      incoterm: form.incoterm.trim().toUpperCase() || undefined,
      moqQty: form.moqQty ?? undefined,
    };
    setBusy(true);
    try {
      const next = await attempt(`trade-${editing.productId}`, body, (key) => b2bApi.saveProductTrade(listingId, editing.productId!, body, key));
      qc.setQueryData(["b2b-listing-trade", listingId], next);
      setEditing(undefined);
      message.success(t("已保存"));
    } catch (e) {
      if (isConflict(e)) {
        message.warning(t("内容已被他人修改，已载入最新"));
        void rows.refetch();
        setEditing(undefined);
      } else message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div style={{ marginTop: 16 }}>
      <Typography.Title level={5}>
        {t("内部贸易信息")} <Tag color="red">{t("仅内部可见")}</Tag>
      </Typography.Title>
      <Typography.Paragraph type="secondary">{t("底价、交货条件与规格表原始数据只在后台显示，不进站点、AI 接待与询盘；业务员报价低于底价时只提示、不显示数值。")}</Typography.Paragraph>
      {rows.isError && <Alert type="warning" showIcon message={errorMessage(rows.error, t("加载失败"))} action={<Button size="small" onClick={() => void rows.refetch()}>{t("重试")}</Button>} />}
      <Table<B2bProductTrade>
        size="small"
        rowKey="productId"
        loading={rows.isLoading}
        pagination={false}
        dataSource={rows.data ?? []}
        columns={[
          { title: t("产品"), render: (_, r) => `${r.productTitle ?? ""}（#${r.productId}）` },
          { title: t("条码"), dataIndex: "gtin", render: (v?: string) => v || "—" },
          { title: t("底价"), render: (_, r) => (r.floorPrice ? `${r.floorPrice} ${r.currency ?? ""}` : "—") },
          { title: t("交货条件"), dataIndex: "incoterm", render: (v?: string) => v || "—" },
          { title: t("起订量"), dataIndex: "moqQty", render: (v?: number) => v ?? "—" },
          { title: t("来源"), dataIndex: "sourceRef", render: (v?: string) => v || "—" },
          {
            title: t("操作"),
            render: (_, r) => (
              <Space>
                <Button size="small" onClick={() => open(r)}>
                  {t("修改")}
                </Button>
                {r.raw && Object.keys(r.raw).length > 0 && (
                  <Button size="small" onClick={() => setRaw(r)}>
                    {t("原始数据")}
                  </Button>
                )}
              </Space>
            ),
          },
        ]}
      />
      <Modal
        title={t("修改内部贸易信息：{{name}}", { name: editing?.productTitle ?? "" })}
        open={!!editing}
        okText={t("保存")}
        cancelText={t("取消")}
        okButtonProps={{ disabled: !priceOk, loading: busy }}
        onOk={() => void save()}
        onCancel={() => setEditing(undefined)}
        destroyOnHidden
      >
        <Space orientation="vertical" style={{ width: "100%" }}>
          <Input addonBefore={t("底价")} aria-label={t("底价")} value={form.floorPrice} onChange={(e) => setForm({ ...form, floorPrice: e.target.value })} placeholder="1.30" />
          <Input addonBefore={t("币种")} aria-label={t("币种")} maxLength={3} value={form.currency} onChange={(e) => setForm({ ...form, currency: e.target.value })} placeholder="USD" />
          <Input addonBefore={t("交货条件")} aria-label={t("交货条件")} maxLength={3} value={form.incoterm} onChange={(e) => setForm({ ...form, incoterm: e.target.value })} placeholder="EXW" />
          <InputNumber addonBefore={t("起订量")} aria-label={t("起订量")} min={1} precision={0} value={form.moqQty} onChange={(v) => setForm({ ...form, moqQty: v ?? undefined })} style={{ width: "100%" }} />
          {!priceOk && <Typography.Text type="danger">{t("底价最多两位小数，填底价时币种必填（三位字母）")}</Typography.Text>}
        </Space>
      </Modal>
      <Modal title={t("规格表原始数据")} open={!!raw} footer={null} onCancel={() => setRaw(undefined)} destroyOnHidden width={720}>
        <Descriptions size="small" column={1} bordered items={Object.entries(raw?.raw ?? {}).map(([k, v]) => ({ key: k, label: k, children: v }))} />
      </Modal>
    </div>
  );
}
