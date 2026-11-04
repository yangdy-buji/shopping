import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Form, Input, Modal, Select, Space, Table, Tag, TreeSelect } from "antd";
import { useState } from "react";
import { catalogApi, libraryApi, type FamilyItem, type ProductItem } from "../../api";
import { leafTreeData } from "./CategoriesPage";
import { ProductFields, toProductPayload, type ProductFormValues } from "./ProductForm";

const STATUS: Record<string, { color?: string; label: string }> = {
  ACTIVE: { color: "green", label: "在库" },
  DRAFT: { label: "草稿" },
  RETIRED: { label: "停产" },
  BLOCKED: { color: "red", label: "封禁" },
};

/** 产品库（管理后台 #18）：款与变体维护，运营直接建品（创建即 ACTIVE），停产与封禁。 */
export function LibraryTab() {
  const [suggesting, setSuggesting] = useState<ProductItem>();
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [keyword, setKeyword] = useState<string>();
  const [family, setFamily] = useState<FamilyItem>();
  const [creatingFamily, setCreatingFamily] = useState(false);
  const [creatingProduct, setCreatingProduct] = useState(false);
  const families = useQuery({ queryKey: ["library-families", keyword], queryFn: () => libraryApi.families({ keyword }) });
  const products = useQuery({
    queryKey: ["library-products", family?.familyId],
    queryFn: () => libraryApi.products({ familyId: family!.familyId }),
    enabled: !!family,
  });
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories });
  const brands = useQuery({ queryKey: ["catalog-brands"], queryFn: catalogApi.brands });
  const attributes = useQuery({ queryKey: ["catalog-attributes"], queryFn: catalogApi.attributes });
  const fail = (e: unknown) => message.error(errorMessage(e, "操作失败"));
  const refreshProducts = () => qc.invalidateQueries({ queryKey: ["library-products"] });

  const statusAction = (p: ProductItem, kind: "retire" | "block") =>
    modal.confirm({
      title: kind === "retire" ? `停产 ${p.title}？在售商品将自动下架` : `封禁 ${p.title}？全部商品将被强制下架并锁定`,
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
        <Input.Search placeholder="搜索款名" aria-label="搜索款名" allowClear onSearch={(v) => setKeyword(v || undefined)} />
        <Button type="primary" onClick={() => setCreatingFamily(true)}>新建款</Button>
      </Space>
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
          { title: "款", dataIndex: "name" },
          { title: "品牌", dataIndex: "brandName" },
          { title: "变体数", dataIndex: "productCount" },
          { title: "状态", dataIndex: "status" },
        ]}
      />
      {family && (
        <>
          <Space style={{ margin: "16px 0 12px" }}>
            <strong>{family.name} 的变体</strong>
            <Button onClick={() => setCreatingProduct(true)}>新建产品</Button>
          </Space>
          <Table<ProductItem>
            rowKey="productId"
            size="small"
            loading={products.isPending}
            dataSource={products.data?.items}
            pagination={false}
            columns={[
              { title: "标题", dataIndex: "title" },
              { title: "GTIN", dataIndex: "gtin" },
              { title: "变体", render: (_, p) => p.variantAttrs?.map((v) => <Tag key={v.attrId}>{v.value}</Tag>) },
              { title: "状态", render: (_, p) => <Tag color={STATUS[p.status ?? ""]?.color}>{STATUS[p.status ?? ""]?.label ?? p.status}</Tag> },
              {
                title: "操作",
                render: (_, p) =>
                  p.status === "ACTIVE" ? (
                    <Space>
                      <Button size="small" onClick={() => statusAction(p, "retire")}>停产</Button>
                      <Button size="small" danger onClick={() => statusAction(p, "block")}>封禁</Button>
                      <Button size="small" onClick={() => setSuggesting(p)}>提修改建议</Button>
                    </Space>
                  ) : null,
              },
            ]}
          />
        </>
      )}
      <Modal title="新建款" open={creatingFamily} onCancel={() => setCreatingFamily(false)} footer={null} destroyOnHidden>
        <Form
          name="library-1"
          layout="vertical"
          onFinish={async (v: { categoryId: string; brandId?: string; name: string; modelSeries?: string; variantAttrIds?: string[] }) => {
            try {
              await libraryApi.createFamily(v);
              setCreatingFamily(false);
              message.success("已创建");
              void qc.invalidateQueries({ queryKey: ["library-families"] });
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label="类目" name="categoryId" rules={[{ required: true }]}>
            <TreeSelect treeDefaultExpandAll treeData={leafTreeData(categories.data)} aria-label="类目" />
          </Form.Item>
          <Form.Item label="品牌" name="brandId">
            <Select allowClear aria-label="品牌" options={(brands.data ?? []).map((b) => ({ value: b.brandId!, label: b.name }))} />
          </Form.Item>
          <Form.Item label="款名" name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label="系列" name="modelSeries">
            <Input />
          </Form.Item>
          <Form.Item label="变体维度" name="variantAttrIds">
            <Select
              mode="multiple"
              aria-label="变体维度"
              options={(attributes.data ?? []).filter((a) => a.type === "VARIANT").map((a) => ({ value: a.attributeId!, label: a.name }))}
            />
          </Form.Item>
          <Button type="primary" htmlType="submit">保存</Button>
        </Form>
      </Modal>
      <Modal title={`新建产品：${family?.name ?? ""}`} open={creatingProduct} onCancel={() => setCreatingProduct(false)} footer={null} destroyOnHidden width={640}>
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
                requestId: crypto.randomUUID(),
              });
              setCreatingProduct(false);
              r.issues?.forEach((i) => message.warning(i.message));
              message.success("已建品");
              void refreshProducts();
              void qc.invalidateQueries({ queryKey: ["library-families"] });
            } catch (e) {
              fail(e);
            }
          }}
        >
          <ProductFields categoryId={family?.categoryId} variantAttrIds={family?.variantAttrIds} />
          <Button type="primary" htmlType="submit">保存</Button>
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
      title="提修改建议"
      okText="提交审核"
      okButtonProps={{ disabled: !title.trim() || title === product.title, loading: busy }}
      onCancel={onClose}
      onOk={async () => {
        setBusy(true);
        try {
          await libraryApi.suggestEdit({
            requestId: crypto.randomUUID(),
            productId: product.productId!,
            fields: { title: title.trim() },
          });
          message.success("已提交，审核通过后生效");
          onClose();
        } catch (e) {
          message.error(errorMessage(e, "提交失败"));
        } finally {
          setBusy(false);
        }
      }}
    >
      <Input aria-label="标题" value={title} maxLength={255} onChange={(e) => setTitle(e.target.value)} />
    </Modal>
  );
}
