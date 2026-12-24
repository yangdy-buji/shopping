import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, randomUuid } from "@yuanyuan/api-client";
import { App, Input, Select, Space, Table, Tag, TreeSelect } from "antd";
import { Button, Form, Modal } from "../../ui/async";
import { useState } from "react";
import { catalogApi, libraryApi, type FamilyItem, type ProductItem } from "../../api";
import { leafTreeData } from "./CategoriesPage";
import { ProductFields, toProductPayload, type ProductFormValues } from "./ProductForm";
import { t } from "../../i18n";
import { downloadTransfer, TransferImportModal } from "./TransferImportModal";
import { useUrlState } from "../../ui/useUrlState";

const STATUS: Record<string, { color?: string; label: string }> = {
  ACTIVE: { color: "green", label: t("在库") },
  DRAFT: { label: t("草稿") },
  RETIRED: { label: t("停产") },
  BLOCKED: { color: "red", label: t("封禁") },
};

const URL_DEFAULTS = { libKeyword: undefined };

/** 产品库（管理后台 #18）：款与变体维护，运营直接建品（创建即 ACTIVE），停产、封禁与删除（变更 iteration-5 #1054）。 */
export function LibraryTab() {
  const [suggesting, setSuggesting] = useState<ProductItem>();
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  // 款名搜索词在地址栏（参数名与“商品”页签的 keyword 区分开；外部 review 2026-12-19）
  const [q, setQ] = useUrlState(URL_DEFAULTS);
  const keyword = q.libKeyword;
  const [family, setFamily] = useState<FamilyItem>();
  const [creatingFamily, setCreatingFamily] = useState(false);
  const [creatingProduct, setCreatingProduct] = useState(false);
  const [importing, setImporting] = useState(false);
  const families = useQuery({ queryKey: ["library-families", keyword], queryFn: () => libraryApi.families({ keyword }) });
  const products = useQuery({
    queryKey: ["library-products", family?.familyId],
    queryFn: () => libraryApi.products({ familyId: family!.familyId }),
    enabled: !!family,
  });
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories });
  const brands = useQuery({ queryKey: ["catalog-brands"], queryFn: catalogApi.brands });
  const attributes = useQuery({ queryKey: ["catalog-attributes"], queryFn: catalogApi.attributes });
  const fail = (e: unknown) => void message.error(errorMessage(e, t("操作失败")));
  const refreshProducts = () => qc.invalidateQueries({ queryKey: ["library-products"] });

  const remove = (p: ProductItem) =>
    modal.confirm({
      title: t("删除 {{title}}？", { title: p.title }),
      content: t("它的未在售商品一并删除，删除后不能恢复；历史订单照常可查。"),
      okText: t("确认删除"),
      okButtonProps: { danger: true },
      onOk: async () => {
        try {
          await libraryApi.deleteProduct(p.productId!);
          message.success(t("已删除"));
          // 款下最后一个产品删除后，款也不在了
          if (products.data?.items?.length === 1) setFamily(undefined);
          void refreshProducts();
          void qc.invalidateQueries({ queryKey: ["library-families"] });
          void qc.invalidateQueries({ queryKey: ["offers"] });
        } catch (e) {
          fail(e);
        }
      },
    });

  const statusAction = (p: ProductItem, kind: "retire" | "block") =>
    modal.confirm({
      title: kind === "retire" ? t("停产 {{title}}？在售商品将自动下架", { title: p.title }) : t("封禁 {{title}}？全部商品将被强制下架并锁定", { title: p.title }),
      onOk: async () => {
        try {
          await (kind === "retire" ? libraryApi.retire(p.productId!, "discontinued") : libraryApi.block(p.productId!, "compliance"));
          void refreshProducts();
        } catch (e) {
          fail(e);
        }
      },
    });

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Input.Search placeholder={t("搜索款名")} aria-label={t("搜索款名")} allowClear defaultValue={keyword} onSearch={(v) => setQ({ libKeyword: v.trim() || undefined })} />
        <Button type="primary" onClick={() => setCreatingFamily(true)}>{t("新建款")}</Button>
        <Button onClick={() => setImporting(true)}>{t("导入产品")}</Button>
      </Space>
      <TransferImportModal open={importing} onClose={() => setImporting(false)} />
      {suggesting && <SuggestEditModal product={suggesting} onClose={() => setSuggesting(undefined)} />}
      <Table<FamilyItem>
        rowKey="familyId"
        size="small"
        loading={families.isPending}
        dataSource={families.data?.items}
        pagination={false}
        rowClassName={(f) => (f.familyId === family?.familyId ? "ant-table-row-selected" : "")}
        onRow={(f) => ({ onClick: () => setFamily(f) })}
        columns={[
          { title: t("款"), dataIndex: "name" },
          { title: t("品牌"), dataIndex: "brandName" },
          { title: t("变体数"), dataIndex: "productCount" },
          { title: t("状态"), dataIndex: "status" },
        ]}
      />
      {family && (
        <>
          <Space style={{ margin: "16px 0 12px" }}>
            <strong>{family.name} {" "}{t("的变体")}</strong>
            <Button onClick={() => setCreatingProduct(true)}>{t("新建产品")}</Button>
          </Space>
          <Table<ProductItem>
            rowKey="productId"
            size="small"
            loading={products.isPending}
            dataSource={products.data?.items}
            pagination={false}
            columns={[
              { title: t("标题"), dataIndex: "title" },
              { title: "GTIN", dataIndex: "gtin" },
              { title: t("变体"), render: (_, p) => p.variantAttrs?.map((v) => <Tag key={v.attrId}>{v.value}</Tag>) },
              { title: t("状态"), render: (_, p) => <Tag color={STATUS[p.status ?? ""]?.color}>{STATUS[p.status ?? ""]?.label ?? p.status}</Tag> },
              {
                title: t("操作"),
                render: (_, p) =>
                  p.status === "BLOCKED" ? null : (
                    <Space>
                      {p.status === "ACTIVE" && (
                        <>
                          <Button size="small" onClick={() => statusAction(p, "retire")}>{t("停产")}</Button>
                          <Button size="small" danger onClick={() => statusAction(p, "block")}>{t("封禁")}</Button>
                          <Button size="small" onClick={() => setSuggesting(p)}>{t("提修改建议")}</Button>
                          <Button size="small" onClick={() => downloadTransfer(p.productId!).catch(fail)}>{t("导出")}</Button>
                        </>
                      )}
                      <Button size="small" danger onClick={() => remove(p)}>{t("删除")}</Button>
                    </Space>
                  ),
              },
            ]}
          />
        </>
      )}
      <Modal title={t("新建款")} open={creatingFamily} onCancel={() => setCreatingFamily(false)} footer={null} destroyOnHidden>
        <Form
          name="library-1"
          layout="vertical"
          onFinish={async (v: { categoryId: string; brandId?: string; name: string; modelSeries?: string; variantAttrIds?: string[] }) => {
            try {
              await libraryApi.createFamily(v);
              setCreatingFamily(false);
              message.success(t("已创建"));
              void qc.invalidateQueries({ queryKey: ["library-families"] });
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label={t("类目")} name="categoryId" rules={[{ required: true }]}>
            <TreeSelect treeDefaultExpandAll treeData={leafTreeData(categories.data)} aria-label={t("类目")} />
          </Form.Item>
          <Form.Item label={t("品牌")} name="brandId">
            <Select allowClear aria-label={t("品牌")} options={(brands.data ?? []).map((b) => ({ value: b.brandId!, label: b.name }))} />
          </Form.Item>
          <Form.Item label={t("款名")} name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("系列")} name="modelSeries">
            <Input />
          </Form.Item>
          <Form.Item label={t("变体维度")} name="variantAttrIds">
            <Select
              mode="multiple"
              aria-label={t("变体维度")}
              options={(attributes.data ?? []).filter((a) => a.type === "VARIANT").map((a) => ({ value: a.attributeId!, label: a.name }))}
            />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("保存")}</Button>
        </Form>
      </Modal>
      <Modal title={t("新建产品：{{value}}", { value: family?.name ?? "" })} open={creatingProduct} onCancel={() => setCreatingProduct(false)} footer={null} destroyOnHidden width={640}>
        <Form
          name="library-2"
          layout="vertical"
          onFinish={async (v: ProductFormValues) => {
            try {
              const template = (await catalogApi.template(family!.categoryId!)).attributes;
              const r = await libraryApi.createProduct({
                ...toProductPayload(v, template, family!.variantAttrIds),
                familyId: family!.familyId!,
                type: "GOODS",
                brandId: family!.brandId,
                requestId: randomUuid(),
              });
              setCreatingProduct(false);
              r.issues?.forEach((i) => void message.warning(i.message));
              message.success(t("已建品"));
              void refreshProducts();
              void qc.invalidateQueries({ queryKey: ["library-families"] });
            } catch (e) {
              fail(e);
            }
          }}
        >
          <ProductFields categoryId={family?.categoryId} variantAttrIds={family?.variantAttrIds} />
          <Button type="primary" htmlType="submit">{t("保存")}</Button>
        </Form>
      </Modal>
    </>
  );
}

/** 对已有产品提修改建议（管理后台 #29；变更 iteration-5 #341）：审核通过后生效。 */
export function SuggestEditModal({ product, onClose }: { product: ProductItem; onClose: () => void }) {
  const { message } = App.useApp();
  const [title, setTitle] = useState(product.title ?? "");
  const [busy, setBusy] = useState(false);
  return (
    <Modal
      open
      title={t("提修改建议")}
      okText={t("提交审核")}
      okButtonProps={{ disabled: !title.trim() || title === product.title, loading: busy }}
      onCancel={onClose}
      onOk={async () => {
        setBusy(true);
        try {
          await libraryApi.suggestEdit({
            requestId: randomUuid(),
            productId: product.productId!,
            fields: { title: title.trim() },
          });
          message.success(t("已提交，审核通过后生效"));
          onClose();
        } catch (e) {
          message.error(errorMessage(e, t("提交失败")));
        } finally {
          setBusy(false);
        }
      }}
    >
      <Input aria-label={t("标题")} value={title} maxLength={255} onChange={(e) => setTitle(e.target.value)} />
    </Modal>
  );
}
