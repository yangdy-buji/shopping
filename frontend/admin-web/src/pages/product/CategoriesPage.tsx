import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Col, Empty, Form, Input, InputNumber, Modal, Row, Select, Space, Table, Tabs, Tag, Tree, TreeSelect } from "antd";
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

type TreeNode = { key: string; title: string; children?: TreeNode[]; isLeaf?: boolean; disabled?: boolean };

function toTree(nodes: CategoryItem[] = []): TreeNode[] {
  return nodes.map((n) => ({
    key: n.categoryId!,
    title: `${n.name}${n.status === "DISABLED" ? "（停用）" : ""}${n.restrictedType ? `（一期不售：${n.restrictedType}）` : ""}`,
    isLeaf: n.leaf,
    children: n.children?.length ? toTree(n.children) : undefined,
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
  return (e: unknown) => message.error(e instanceof ApiError ? e.message : "操作失败");
}

/** 类目与属性（管理后台 #2、#3）：后台类目树与属性模板、属性、品牌、前台类目映射。 */
export function CategoriesPage() {
  return (
    <Card title="类目与属性">
      <Tabs
        items={[
          { key: "tree", label: "后台类目", children: <CategoryTreeTab /> },
          { key: "attributes", label: "属性", children: <AttributesTab /> },
          { key: "brands", label: "品牌", children: <BrandsTab /> },
          { key: "frontend", label: "前台类目", children: <FrontendTab /> },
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

  async function save(v: SaveCategoryRequest) {
    try {
      if (editing?.current) await catalogApi.updateCategory(editing.current.categoryId!, { ...v, parentId: editing.current.parentId });
      else await catalogApi.createCategory({ ...v, parentId: editing?.parentId });
      setEditing(undefined);
      message.success("已保存");
      refresh();
    } catch (e) {
      fail(e);
    }
  }

  return (
    <Row gutter={16}>
      <Col xs={24} md={9}>
        <Space style={{ marginBottom: 12 }} wrap>
          <Button type="primary" onClick={() => setEditing({})}>新建一级类目</Button>
          <Button disabled={!current || current.level === 3} onClick={() => setEditing({ parentId: selected })}>新建子类目</Button>
          <Button disabled={!current} onClick={() => setEditing({ current })}>编辑</Button>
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
            停用
          </Button>
        </Space>
        {tree.data?.length ? (
          <Tree treeData={toTree(tree.data)} defaultExpandAll selectedKeys={selected ? [selected] : []} onSelect={(k) => setSelected(k[0] as string)} />
        ) : (
          <Empty description="还没有类目" />
        )}
      </Col>
      <Col xs={24} md={15}>
        {current?.leaf ? <TemplateEditor categoryId={current.categoryId!} /> : <Empty description="选择一个叶子类目以编辑属性模板" />}
      </Col>
      <Modal title={editing?.current ? "编辑类目" : "新建类目"} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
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
          }}
          onFinish={(v: { name: string; sort?: number; taxCode?: string; restrictedType?: SaveCategoryRequest["restrictedType"]; defaultHandlingDays?: number; returnDays?: number }) =>
            save({
              name: v.name,
              sort: v.sort,
              taxCode: v.taxCode,
              restrictedType: v.restrictedType,
              defaultHandlingDays: v.defaultHandlingDays,
              defaultReturnPolicy: v.returnDays
                ? { returnable: true, returnDays: v.returnDays, buyerPaysReturnShipping: false, policyVersion: "default" }
                : undefined,
            })
          }
        >
          <Form.Item label="名称" name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label="排序" name="sort">
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item label="默认税码" name="taxCode">
            <Input placeholder="txcd_…" />
          </Form.Item>
          <Form.Item label="默认退货天数" name="returnDays">
            <InputNumber min={0} max={365} />
          </Form.Item>
          <Form.Item label="默认备货天数" name="defaultHandlingDays">
            <InputNumber min={0} max={30} />
          </Form.Item>
          <Form.Item label="一期不售品类" name="restrictedType">
            <Select allowClear options={["AGE", "FOOD", "PERISHABLE"].map((v) => ({ value: v, label: v }))} />
          </Form.Item>
          <Button type="primary" htmlType="submit">保存</Button>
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
    <Card size="small" title={`属性模板：${template.data?.categoryPath ?? ""}`}>
      <Space style={{ marginBottom: 12 }}>
        <Select
          aria-label="添加属性"
          placeholder="添加属性"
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
              message.success("模板已保存");
              setRows(undefined);
              void template.refetch();
            } catch (e) {
              fail(e);
            }
          }}
        >
          保存模板
        </Button>
      </Space>
      <Table<TemplateRow>
        rowKey="attributeId"
        size="small"
        pagination={false}
        dataSource={shown}
        columns={[
          { title: "属性", render: (_, r) => `${r.name}（${r.code}）` },
          { title: "必填", render: (_, r) => <Checkbox aria-label={`${r.code} 必填`} checked={r.required} onChange={(e) => update(r.attributeId, { required: e.target.checked })} /> },
          { title: "可搜索", render: (_, r) => <Checkbox aria-label={`${r.code} 可搜索`} checked={r.searchable} onChange={(e) => update(r.attributeId, { searchable: e.target.checked })} /> },
          { title: "", render: (_, r) => <Button size="small" onClick={() => setRows(shown.filter((x) => x.attributeId !== r.attributeId))}>移除</Button> },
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
      <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setEditing("new")}>新建属性</Button>
      <Table<AttributeItem>
        rowKey="attributeId"
        loading={attributes.isPending}
        dataSource={attributes.data}
        pagination={false}
        columns={[
          { title: "编码", dataIndex: "code" },
          { title: "名称", dataIndex: "name" },
          { title: "类型", render: (_, a) => <Tag>{a.type}</Tag> },
          { title: "录入", dataIndex: "inputType" },
          { title: "单位", dataIndex: "unit" },
          { title: "可选值", render: (_, a) => a.values?.map((v) => <Tag key={v.valueId}>{v.value}</Tag>) },
          { title: "操作", render: (_, a) => <Button size="small" onClick={() => setEditing(a)}>编辑</Button> },
        ]}
      />
      <Modal title={current ? `编辑属性：${current.code}` : "新建属性"} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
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
              message.success("已保存");
              void qc.invalidateQueries({ queryKey: ["catalog-attributes"] });
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label="编码" name="code" rules={[{ required: true, pattern: /^[a-z][a-z0-9_]{1,63}$/, message: "小写字母、数字、下划线" }]}>
            <Input disabled={!!current} />
          </Form.Item>
          <Form.Item label="名称" name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label="类型" name="type">
            <Select options={[{ value: "KEY", label: "关键属性" }, { value: "VARIANT", label: "变体维度" }, { value: "NORMAL", label: "普通" }]} />
          </Form.Item>
          <Form.Item label="录入方式" name="inputType">
            <Select options={["SINGLE", "MULTI", "TEXT", "NUMBER"].map((v) => ({ value: v, label: v }))} />
          </Form.Item>
          <Form.Item label="单位" name="unit">
            <Input />
          </Form.Item>
          <Form.Item label="可选值" name="values">
            <Select mode="tags" aria-label="可选值" />
          </Form.Item>
          <Button type="primary" htmlType="submit">保存</Button>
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
      <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setEditing("new")}>新建品牌</Button>
      <Table<BrandItem>
        rowKey="brandId"
        loading={brands.isPending}
        dataSource={brands.data}
        pagination={false}
        columns={[
          { title: "品牌", dataIndex: "name" },
          { title: "状态", render: (_, b) => (b.status === "ENABLED" ? <Tag color="green">启用</Tag> : <Tag>停用</Tag>) },
          { title: "操作", render: (_, b) => <Button size="small" onClick={() => setEditing(b)}>编辑</Button> },
        ]}
      />
      <Modal title={current ? "编辑品牌" : "新建品牌"} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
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
          <Form.Item label="品牌名" name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label="Logo" name="logo">
            <ImageInput />
          </Form.Item>
          <Form.Item name="enabled" valuePropName="checked">
            <Checkbox>启用</Checkbox>
          </Form.Item>
          <Button type="primary" htmlType="submit">保存</Button>
        </Form>
      </Modal>
    </>
  );
}

function FrontendTab() {
  const fail = useFail();
  const qc = useQueryClient();
  const nodes = useQuery({ queryKey: ["catalog-frontend"], queryFn: catalogApi.frontendCategories });
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories });
  const [creating, setCreating] = useState<{ parentId?: string }>();
  const [binding, setBinding] = useState<FrontendCategoryItem>();
  const refresh = () => qc.invalidateQueries({ queryKey: ["catalog-frontend"] });

  return (
    <>
      <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setCreating({})}>新建前台类目</Button>
      <Table<FrontendCategoryItem>
        rowKey="frontendCategoryId"
        dataSource={nodes.data}
        pagination={false}
        expandable={{ childrenColumnName: "children", defaultExpandAllRows: true }}
        columns={[
          { title: "名称", dataIndex: "name" },
          { title: "绑定后台类目", render: (_, n) => n.categoryIds?.map((id) => <Tag key={id}>{find(categories.data, id)?.name ?? id}</Tag>) },
          {
            title: "操作",
            render: (_, n) => (
              <Space>
                <Button size="small" onClick={() => setCreating({ parentId: n.frontendCategoryId })}>子类目</Button>
                <Button size="small" onClick={() => setBinding(n)}>绑定</Button>
              </Space>
            ),
          },
        ]}
      />
      <Modal title="新建前台类目" open={!!creating} onCancel={() => setCreating(undefined)} footer={null} destroyOnHidden>
        <Form
          name="categories-4"
          layout="vertical"
          onFinish={async (v: { name: string; sort?: number }) => {
            try {
              await catalogApi.createFrontend({ ...v, parentId: creating?.parentId, enabled: true });
              setCreating(undefined);
              void refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label="名称" name="name" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item label="排序" name="sort">
            <InputNumber min={0} />
          </Form.Item>
          <Button type="primary" htmlType="submit">保存</Button>
        </Form>
      </Modal>
      <Modal title={`绑定后台叶子类目：${binding?.name ?? ""}`} open={!!binding} onCancel={() => setBinding(undefined)} footer={null} destroyOnHidden>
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
          <Form.Item label="后台类目" name="categoryIds">
            <TreeSelect multiple treeDefaultExpandAll treeData={leafTreeData(categories.data)} aria-label="后台类目" />
          </Form.Item>
          <Button type="primary" htmlType="submit">保存</Button>
        </Form>
      </Modal>
    </>
  );
}
