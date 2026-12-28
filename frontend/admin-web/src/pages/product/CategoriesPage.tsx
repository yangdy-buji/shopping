import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Checkbox, Col, Empty, Image, Input, InputNumber, Modal, Popconfirm, Row, Select, Space, Table, Tabs, Tag, Tree, TreeSelect } from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import {
  catalogApi,
  type AttributeItem,
  type BrandItem,
  type CategoryItem,
  type FrontendCategoryItem,
  type SaveAttributeRequest,
  type SaveCategoryRequest,
} from "../../api";
import { ImageInput } from "./ImageInput";
import { t } from "../../i18n";
import { useChinaSite } from "../../site";
import { DEFAULT_QUALITY_HOURS } from "./offerShared";

/** 类目合规标记（与后端 CatalogListingSource 读取的取值一致；发品协议按它要求合规字段，NET_CONTENT 要求净含量，变更 iteration-5 #793）。 */
export const COMPLIANCE_FLAGS: { value: string; label: string }[] = [
  { value: "PROP65", label: t("加州 65 号提案警示（PROP65）") },
  { value: "HAZMAT", label: t("危险品申报（HAZMAT）") },
  { value: "CHILDREN", label: t("儿童产品（CHILDREN）") },
  { value: "BATTERIES", label: t("电池信息（BATTERIES）") },
  { value: "NET_CONTENT", label: t("要求净含量（NET_CONTENT）") },
];

type TreeNode = { key: string; title: string; children?: TreeNode[]; isLeaf?: boolean; disabled?: boolean };

/** 中国站可以卖生鲜（门店自提的果蔬，cn-#145），其他受限品类都不售；与后端 ListingCatalog.notAllowed 一致。 */
const sellable = (restrictedType: string, china: boolean) => china && restrictedType === "PERISHABLE";

function toTree(nodes: CategoryItem[] = [], china = false): TreeNode[] {
  return nodes.map((n) => ({
    key: n.categoryId!,
    title: `${n.name}${n.status === "DISABLED" ? t("（停用）") : ""}${n.restrictedType ? (sellable(n.restrictedType, china) ? t("（生鲜）") : t("（一期不售：{{restrictedType}}）", { restrictedType: n.restrictedType })) : ""}`,
    isLeaf: n.leaf,
    children: n.children?.length ? toTree(n.children, china) : undefined,
  }));
}

/** 叶子类目选择树（只有叶子可选），供前台类目绑定与款的类目选择复用。 */
export type LeafNode = { value: string; title: string; selectable: boolean; children?: LeafNode[] };

export function leafTreeData(nodes: CategoryItem[] = []): LeafNode[] {
  return nodes.map((n) => ({
    value: n.categoryId!,
    title: n.name ?? "",
    selectable: !!n.leaf,
    children: n.children?.length ? leafTreeData(n.children) : undefined,
  }));
}

function find(nodes: CategoryItem[] = [], id?: string): CategoryItem | undefined {
  for (const n of nodes) {
    if (n.categoryId === id) return n;
    const hit = find(n.children, id);
    if (hit) return hit;
  }
  return undefined;
}

function useFail() {
  const { message } = App.useApp();
  return (e: unknown) => void message.error(errorMessage(e, t("操作失败")));
}

/** 类目与属性（管理后台 #2、#3）：后台类目树与属性模板、属性、品牌、前台类目映射。 */
export function CategoriesPage() {
  return (
    <Card title={t("类目与属性")}>
      <Tabs
        items={[
          { key: "tree", label: t("后台类目"), children: <CategoryTreeTab /> },
          { key: "attributes", label: t("属性"), children: <AttributesTab /> },
          { key: "brands", label: t("品牌"), children: <BrandsTab /> },
          { key: "frontend", label: t("前台类目"), children: <FrontendTab /> },
        ]}
      />
    </Card>
  );
}

function CategoryTreeTab() {
  const { message } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  const tree = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories });
  const [selected, setSelected] = useState<string>();
  const [editing, setEditing] = useState<{ parentId?: string; current?: CategoryItem }>();
  const current = find(tree.data, selected);
  const refresh = () => qc.invalidateQueries({ queryKey: ["catalog-categories"] });

  async function remove() {
    try {
      await catalogApi.deleteCategory(selected!);
      setSelected(undefined);
      message.success(t("已删除"));
      void refresh();
      void qc.invalidateQueries({ queryKey: ["catalog-frontend"] });
    } catch (e) {
      fail(e);
    }
  }

  async function save(v: SaveCategoryRequest) {
    try {
      if (editing?.current) await catalogApi.updateCategory(editing.current.categoryId!, { ...v, parentId: editing.current.parentId });
      else await catalogApi.createCategory({ ...v, parentId: editing?.parentId });
      setEditing(undefined);
      message.success(t("已保存"));
      refresh();
    } catch (e) {
      fail(e);
    }
  }

  const chinaSite = useChinaSite();
  return (
    <Row gutter={16}>
      <Col xs={24} md={9}>
        <Space style={{ marginBottom: 12 }} wrap>
          <Button type="primary" onClick={() => setEditing({})}>{t("新建一级类目")}</Button>
          <Button disabled={!current || current.level === 3} onClick={() => setEditing({ parentId: selected })}>{t("新建子类目")}</Button>
          <Button disabled={!current} onClick={() => setEditing({ current })}>{t("编辑")}</Button>
          <Button
            danger
            disabled={!current || current.status === "DISABLED"}
            onClick={async () => {
              try {
                await catalogApi.disableCategory(selected!);
                refresh();
              } catch (e) {
                fail(e);
              }
            }}
          >
            {t("停用")}</Button>
          <Popconfirm
            title={t("删除类目 {{name}}？", { name: current?.name ?? "" })}
            description={t("有子类目或商品的不能删除；删除后不能恢复。")}
            okText={t("确认删除")}
            okButtonProps={{ danger: true }}
            onConfirm={remove}
          >
            <Button danger disabled={!current}>{t("删除")}</Button>
          </Popconfirm>
        </Space>
        {tree.data?.length ? (
          <Tree treeData={toTree(tree.data, chinaSite)} defaultExpandAll selectedKeys={selected ? [selected] : []} onSelect={(k) => setSelected(k[0] as string)} />
        ) : (
          <Empty description={t("还没有类目")} />
        )}
      </Col>
      <Col xs={24} md={15}>
        {current?.leaf ? <TemplateEditor categoryId={current.categoryId!} /> : <Empty description={t("选择一个叶子类目以编辑属性模板")} />}
      </Col>
      <Modal title={editing?.current ? t("编辑类目") : t("新建类目")} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        <Form
          name="categories-1"
          key={editing?.current?.categoryId ?? `new-${editing?.parentId ?? "root"}`}
          layout="vertical"
          initialValues={{
            name: editing?.current?.name,
            sort: editing?.current?.sort ?? 0,
            taxCode: editing?.current?.taxCode,
            restrictedType: editing?.current?.restrictedType,
            defaultHandlingDays: editing?.current?.defaultHandlingDays,
            returnDays: editing?.current?.defaultReturnPolicy?.returnDays,
            qualityHours: editing?.current?.defaultReturnPolicy?.qualityHours ?? DEFAULT_QUALITY_HOURS,
            complianceFlags: editing?.current?.complianceFlags ?? [],
          }}
          onFinish={(v: {
            name: string;
            sort?: number;
            taxCode?: string;
            restrictedType?: SaveCategoryRequest["restrictedType"];
            defaultHandlingDays?: number;
            returnDays?: number;
            qualityHours?: number;
            complianceFlags?: string[];
          }) =>
            save({
              name: v.name,
              complianceFlags: v.complianceFlags ?? [],
              sort: v.sort,
              taxCode: v.taxCode,
              restrictedType: v.restrictedType,
              defaultHandlingDays: v.defaultHandlingDays,
              defaultReturnPolicy: v.restrictedType && sellable(v.restrictedType, chinaSite)
                ? { returnable: false, returnDays: 0, buyerPaysReturnShipping: false, policyVersion: "default", qualityHours: v.qualityHours }
                : v.returnDays
                ? { returnable: true, returnDays: v.returnDays, buyerPaysReturnShipping: false, policyVersion: "default" }
                : undefined,
            })
          }
        >
          <Form.Item label={t("名称")} name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("排序")} name="sort">
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item label={t("默认税码")} name="taxCode">
            <Input placeholder="txcd_…" />
          </Form.Item>
          <Form.Item noStyle shouldUpdate={(a, b) => a.restrictedType !== b.restrictedType}>
            {({ getFieldValue }) =>
              getFieldValue("restrictedType") && sellable(getFieldValue("restrictedType"), chinaSite) ? (
                <Form.Item
                  label={t("质量问题申请时限（小时）")}
                  name="qualityHours"
                  rules={[{ required: true }]}
                  extra={t("生鲜不支持七天无理由；签收或自提后在这个时限内可凭照片申请仅退款，不用寄回。改动只影响之后设置的商品")}
                >
                  <InputNumber min={1} max={720} precision={0} />
                </Form.Item>
              ) : (
                <Form.Item label={t("默认退货天数")} name="returnDays">
                  <InputNumber min={0} max={365} />
                </Form.Item>
              )
            }
          </Form.Item>
          <Form.Item label={t("默认备货天数")} name="defaultHandlingDays">
            <InputNumber min={0} max={30} />
          </Form.Item>
          <Form.Item label={t("合规标记")} name="complianceFlags" extra={t("发品时要求填写对应的合规信息；子类目不继承，按叶子类目设置")}>
            <Select mode="multiple" allowClear aria-label={t("合规标记")} options={COMPLIANCE_FLAGS} />
          </Form.Item>
          <Form.Item label={chinaSite ? t("特殊品类") : t("一期不售品类")} name="restrictedType" extra={chinaSite ? t("只有生鲜（PERISHABLE）可以上架，其他都不售") : undefined}>
            <Select allowClear options={["AGE", "FOOD", "PERISHABLE"].map((v) => ({ value: v, label: sellable(v, chinaSite) ? t("生鲜（PERISHABLE）") : v }))} />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("保存")}</Button>
        </Form>
      </Modal>
    </Row>
  );
}

type TemplateRow = { attributeId: string; name?: string; code?: string; required: boolean; searchable: boolean };

function TemplateEditor({ categoryId }: { categoryId: string }) {
  const { message } = App.useApp();
  const fail = useFail();
  const template = useQuery({ queryKey: ["catalog-template", categoryId], queryFn: () => catalogApi.template(categoryId) });
  const attributes = useQuery({ queryKey: ["catalog-attributes"], queryFn: catalogApi.attributes });
  const [rows, setRows] = useState<TemplateRow[]>();
  const shown: TemplateRow[] =
    rows ??
    (template.data?.attributes ?? []).map((a) => ({ attributeId: a.attributeId!, name: a.name, code: a.code, required: !!a.required, searchable: !!a.searchable }));
  const update = (id: string, patch: Partial<TemplateRow>) => setRows(shown.map((r) => (r.attributeId === id ? { ...r, ...patch } : r)));

  return (
    <Card size="small" title={t("属性模板：{{value}}", { value: template.data?.categoryPath ?? "" })}>
      <Space style={{ marginBottom: 12 }}>
        <Select
          aria-label={t("添加属性")}
          placeholder={t("添加属性")}
          style={{ width: 240 }}
          value={null}
          options={(attributes.data ?? [])
            .filter((a) => !shown.some((r) => r.attributeId === a.attributeId))
            .map((a) => ({ value: a.attributeId!, label: `${a.name}（${a.code}）` }))}
          onChange={(id: string) => {
            const a = attributes.data?.find((x) => x.attributeId === id);
            setRows([...shown, { attributeId: id, name: a?.name, code: a?.code, required: false, searchable: false }]);
          }}
        />
        <Button
          type="primary"
          onClick={async () => {
            try {
              await catalogApi.saveTemplate(categoryId, shown.map((r, i) => ({ attributeId: r.attributeId, required: r.required, searchable: r.searchable, sort: i })));
              message.success(t("模板已保存"));
              setRows(undefined);
              void template.refetch();
            } catch (e) {
              fail(e);
            }
          }}
        >
          {t("保存模板")}</Button>
      </Space>
      <Table<TemplateRow>
        rowKey="attributeId"
        size="small"
        pagination={false}
        dataSource={shown}
        columns={[
          { title: t("属性"), render: (_, r) => `${r.name}（${r.code}）` },
          { title: t("必填"), render: (_, r) => <Checkbox aria-label={t("{{code}} 必填", { code: r.code })} checked={r.required} onChange={(e) => update(r.attributeId, { required: e.target.checked })} /> },
          { title: t("可搜索"), render: (_, r) => <Checkbox aria-label={t("{{code}} 可搜索", { code: r.code })} checked={r.searchable} onChange={(e) => update(r.attributeId, { searchable: e.target.checked })} /> },
          { title: "", render: (_, r) => <Button size="small" onClick={() => setRows(shown.filter((x) => x.attributeId !== r.attributeId))}>{t("移除")}</Button> },
        ]}
      />
    </Card>
  );
}

function AttributesTab() {
  const { message } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  const attributes = useQuery({ queryKey: ["catalog-attributes"], queryFn: catalogApi.attributes });
  const [editing, setEditing] = useState<AttributeItem | "new">();
  const current = editing === "new" ? undefined : editing;

  return (
    <>
      <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setEditing("new")}>{t("新建属性")}</Button>
      <Table<AttributeItem>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 420px)" }}
        rowKey="attributeId"
        loading={attributes.isPending}
        dataSource={attributes.data}
        pagination={false}
        columns={[
          { title: t("编码"), dataIndex: "code" },
          { title: t("名称"), dataIndex: "name" },
          { title: t("类型"), render: (_, a) => <Tag>{a.type}</Tag> },
          { title: t("录入"), dataIndex: "inputType" },
          { title: t("单位"), dataIndex: "unit" },
          { title: t("可选值"), render: (_, a) => a.values?.map((v) => <Tag key={v.valueId}>{v.value}</Tag>) },
          { title: t("操作"), render: (_, a) => <Button size="small" onClick={() => setEditing(a)}>{t("编辑")}</Button> },
        ]}
      />
      <Modal title={current ? t("编辑属性：{{code}}", { code: current.code }) : t("新建属性")} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        <Form<SaveAttributeRequest>
          name="categories-2"
          key={current?.attributeId ?? "new"}
          layout="vertical"
          initialValues={current ? { ...current, values: current.values?.map((v) => v.value!) } : { type: "NORMAL", inputType: "TEXT" }}
          onFinish={async (v) => {
            try {
              if (current) await catalogApi.updateAttribute(current.attributeId!, v);
              else await catalogApi.createAttribute(v);
              setEditing(undefined);
              message.success(t("已保存"));
              void qc.invalidateQueries({ queryKey: ["catalog-attributes"] });
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label={t("编码")} name="code" rules={[{ required: true, pattern: /^[a-z][a-z0-9_]{1,63}$/, message: t("小写字母、数字、下划线") }]}>
            <Input disabled={!!current} />
          </Form.Item>
          <Form.Item label={t("名称")} name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("类型")} name="type">
            <Select options={[{ value: "KEY", label: t("关键属性") }, { value: "VARIANT", label: t("变体维度") }, { value: "NORMAL", label: t("普通") }]} />
          </Form.Item>
          <Form.Item label={t("录入方式")} name="inputType">
            <Select options={["SINGLE", "MULTI", "TEXT", "NUMBER"].map((v) => ({ value: v, label: v }))} />
          </Form.Item>
          <Form.Item label={t("单位")} name="unit">
            <Input />
          </Form.Item>
          <Form.Item label={t("可选值")} name="values">
            <Select mode="tags" aria-label={t("可选值")} />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("保存")}</Button>
        </Form>
      </Modal>
    </>
  );
}

function BrandsTab() {
  const fail = useFail();
  const qc = useQueryClient();
  const brands = useQuery({ queryKey: ["catalog-brands"], queryFn: catalogApi.brands });
  const [editing, setEditing] = useState<BrandItem | "new">();
  const current = editing === "new" ? undefined : editing;

  return (
    <>
      <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setEditing("new")}>{t("新建品牌")}</Button>
      <Table<BrandItem>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 420px)" }}
        rowKey="brandId"
        loading={brands.isPending}
        dataSource={brands.data}
        pagination={false}
        columns={[
          { title: t("品牌"), dataIndex: "name" },
          { title: t("状态"), render: (_, b) => (b.status === "ENABLED" ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("停用")}</Tag>) },
          { title: t("操作"), render: (_, b) => <Button size="small" onClick={() => setEditing(b)}>{t("编辑")}</Button> },
        ]}
      />
      <Modal title={current ? t("编辑品牌") : t("新建品牌")} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        <Form
          name="categories-3"
          key={current?.brandId ?? "new"}
          layout="vertical"
          initialValues={{ name: current?.name, logo: current?.logo, enabled: current ? current.status === "ENABLED" : true }}
          onFinish={async (v: { name: string; logo?: string; enabled: boolean }) => {
            try {
              if (current) await catalogApi.updateBrand(current.brandId!, v);
              else await catalogApi.createBrand(v);
              setEditing(undefined);
              void qc.invalidateQueries({ queryKey: ["catalog-brands"] });
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label={t("品牌名")} name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label="Logo" name="logo">
            <ImageInput />
          </Form.Item>
          <Form.Item name="enabled" valuePropName="checked">
            <Checkbox>{t("启用")}</Checkbox>
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("保存")}</Button>
        </Form>
      </Modal>
    </>
  );
}

function FrontendTab() {
  const { message } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  const nodes = useQuery({ queryKey: ["catalog-frontend"], queryFn: catalogApi.frontendCategories });
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories });
  // 新建（parentId）或编辑（current）；图标给买家站与小程序的类目入口（小程序审计 S4，cn-#61）
  const [creating, setCreating] = useState<{ parentId?: string; current?: FrontendCategoryItem }>();
  const [binding, setBinding] = useState<FrontendCategoryItem>();
  const refresh = () => qc.invalidateQueries({ queryKey: ["catalog-frontend"] });

  async function remove(n: FrontendCategoryItem) {
    try {
      await catalogApi.deleteFrontend(n.frontendCategoryId!);
      message.success(t("已删除"));
      void refresh();
    } catch (e) {
      fail(e);
    }
  }

  return (
    <>
      <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setCreating({})}>{t("新建前台类目")}</Button>
      <Table<FrontendCategoryItem>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 420px)" }}
        rowKey="frontendCategoryId"
        dataSource={nodes.data}
        pagination={false}
        expandable={{ childrenColumnName: "children", defaultExpandAllRows: true }}
        columns={[
          { title: t("名称"), dataIndex: "name" },
          { title: t("图标"), width: 72, render: (_, n) => (n.icon ? <Image src={n.icon} width={32} height={32} preview={false} alt="" /> : null) },
          { title: t("状态"), width: 80, render: (_, n) => (n.status === "DISABLED" ? <Tag>{t("已停用")}</Tag> : <Tag color="green">{t("启用")}</Tag>) },
          { title: t("绑定后台类目"), render: (_, n) => n.categoryIds?.map((id) => <Tag key={id}>{find(categories.data, id)?.name ?? id}</Tag>) },
          {
            title: t("操作"),
            render: (_, n) => (
              <Space>
                <Button size="small" onClick={() => setCreating({ current: n })}>{t("编辑")}</Button>
                <Button size="small" onClick={() => setCreating({ parentId: n.frontendCategoryId })}>{t("子类目")}</Button>
                <Button size="small" onClick={() => setBinding(n)}>{t("绑定")}</Button>
                <Popconfirm
                  title={t("删除类目 {{name}}？", { name: n.name ?? "" })}
                  description={t("有子类目或商品的不能删除；删除后不能恢复。")}
                  okText={t("确认删除")}
                  okButtonProps={{ danger: true }}
                  onConfirm={() => remove(n)}
                >
                  <Button size="small" danger>{t("删除")}</Button>
                </Popconfirm>
              </Space>
            ),
          },
        ]}
      />
      <Modal title={creating?.current ? t("编辑前台类目") : t("新建前台类目")} open={!!creating} onCancel={() => setCreating(undefined)} footer={null} destroyOnHidden>
        <Form
          name="categories-4"
          layout="vertical"
          initialValues={
            creating?.current
              ? { name: creating.current.name, sort: creating.current.sort, icon: creating.current.icon, enabled: creating.current.status !== "DISABLED" }
              : { enabled: true }
          }
          onFinish={async (v: { name: string; sort?: number; icon?: string; enabled?: boolean }) => {
            try {
              const cur = creating?.current;
              if (cur) {
                await catalogApi.updateFrontend(cur.frontendCategoryId!, { ...v, parentId: cur.parentId, enabled: v.enabled !== false });
              } else {
                await catalogApi.createFrontend({ ...v, parentId: creating?.parentId, enabled: v.enabled !== false });
              }
              setCreating(undefined);
              void refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label={t("名称")} name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("排序")} name="sort">
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item label={t("图标")} name="icon" extra={t("方形图片，建议 120×120；买家站与小程序的类目入口显示")}>
            <ImageInput />
          </Form.Item>
          <Form.Item name="enabled" valuePropName="checked">
            <Checkbox>{t("启用")}</Checkbox>
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("保存")}</Button>
        </Form>
      </Modal>
      <Modal title={t("绑定后台叶子类目：{{value}}", { value: binding?.name ?? "" })} open={!!binding} onCancel={() => setBinding(undefined)} footer={null} destroyOnHidden>
        <Form
          name="categories-5"
          key={binding?.frontendCategoryId ?? "none"}
          layout="vertical"
          initialValues={{ categoryIds: binding?.categoryIds }}
          onFinish={async (v: { categoryIds?: string[] }) => {
            try {
              await catalogApi.bindFrontend(binding!.frontendCategoryId!, v.categoryIds ?? []);
              setBinding(undefined);
              void refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label={t("后台类目")} name="categoryIds">
            <TreeSelect multiple treeDefaultExpandAll treeData={leafTreeData(categories.data)} aria-label={t("后台类目")} />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("保存")}</Button>
        </Form>
      </Modal>
    </>
  );
}
