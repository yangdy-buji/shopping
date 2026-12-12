import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, request } from "@yuanyuan/api-client";
import {
  App,
  Card,
  Select,
  Space,
  Table,
  Tag,
  TreeSelect,
  Typography,
} from "antd";
import { Button, Form } from "../../ui/async";
import { catalogApi } from "../../api";
import { t as tr } from "../../i18n";
import {
  type S,
  type TagDefinition,
  type TagRule,
  base,
  post,
  COMPLIANCE,
  options,
  names,
  listScroll,
  catTree,
  catNames,
} from "./tagsShared";

export function RulesTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const rules = useQuery({ queryKey: ["tag-rules"], queryFn: () => request<TagRule[]>(`${base}/rules`) });
  const defs = useQuery({
    queryKey: ["tag-definitions"],
    queryFn: () => request<TagDefinition[]>(`${base}/definitions`),
  });
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories });
  const brands = useQuery({ queryKey: ["catalog-brands"], queryFn: catalogApi.brands });
  const catList = Array.isArray(categories.data) ? categories.data : [];
  const catName = catNames(catList);
  const brandName = Object.fromEntries((Array.isArray(brands.data) ? brands.data : []).map((b) => [b.brandId!, b.name ?? b.brandId!]));
  const idList = (ids: string[] | undefined, dict: Record<string, string>) => (ids ?? []).map((id) => dict[id] ?? id).join("、") || "—";
  return (
    <Space direction="vertical" style={{ width: "100%" }} size="middle">
      <Typography.Text type="secondary">
        {tr("规则把平台标打在产品上（对其全部 offer 生效），每小时全量扫描；不再命中或停用后撤掉规则打的标。运营手工打的同一标签不覆盖。")}</Typography.Text>
      <Table<TagRule>
        rowKey="ruleId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={listScroll(520)}
        loading={rules.isPending}
        pagination={false}
        dataSource={rules.data}
        columns={[
          { title: tr("标签"), dataIndex: "code", render: (c: string) => <code>{c}</code> },
          { title: tr("类目"), render: (_, r) => idList(r.condition?.categoryIds as string[] | undefined, catName) },
          { title: tr("品牌"), render: (_, r) => idList(r.condition?.brandIds as string[] | undefined, brandName) },
          { title: tr("合规属性"), render: (_, r) => names(r.condition?.compliance, COMPLIANCE) || "—" },
          {
            title: tr("状态"),
            dataIndex: "enabled",
            width: 90,
            render: (v: boolean) => <Tag color={v ? "green" : "default"}>{v ? tr("启用") : tr("停用")}</Tag>,
          },
          {
            title: tr("操作"),
            width: 90,
            render: (_, r) => (
              <Button
                size="small"
                type="link"
                onClick={async () => {
                  try {
                    await post("/rules", {
                      ruleId: r.ruleId,
                      code: r.code,
                      value: r.value,
                      condition: r.condition,
                      enabled: !r.enabled,
                      expectedVersion: r.version,
                    });
                    qc.invalidateQueries({ queryKey: ["tag-rules"] });
                  } catch (e) {
                    message.error(errorMessage(e, tr("操作失败")));
                  }
                }}
              >
                {r.enabled ? tr("停用") : tr("启用")}
              </Button>
            ),
          },
        ]}
      />
      <Card size="small" title={tr("新增规则（类目、品牌、合规属性同时满足才命中；不选的条件不限）")}>
        <Form
          layout="inline"
          style={{ rowGap: 12 }}
          onFinish={async (v: { code: string; categoryIds?: string[]; brandIds?: string[]; compliance?: string[] }) => {
            try {
              await post("/rules", {
                code: v.code,
                enabled: true,
                condition: { categoryIds: v.categoryIds ?? [], brandIds: v.brandIds ?? [], compliance: v.compliance ?? [] },
              });
              message.success(tr("已保存"));
              qc.invalidateQueries({ queryKey: ["tag-rules"] });
            } catch (e) {
              message.error(errorMessage(e, tr("操作失败")));
            }
          }}
        >
          <Form.Item name="code" label={tr("标签")} rules={[{ required: true, message: tr("请选择标签") }]}>
            <Select
              aria-label={tr("规则标签")}
              style={{ width: 220 }}
              options={(defs.data ?? [])
                .filter((d) => d.status === "ACTIVE" && (d.targets ?? []).includes("PRODUCT"))
                .map((d) => ({ value: d.code!, label: d.code! }))}
            />
          </Form.Item>
          <Form.Item name="categoryIds" label={tr("类目（含子类目）")}>
            {catList.length === 0 ? (
              // 没有类目读取权限（或类目树为空）时退回手填类目 ID
              <Select
                aria-label={tr("规则类目")}
                mode="tags"
                open={false}
                suffixIcon={null}
                tokenSeparators={[",", " "]}
                style={{ width: 260 }}
                placeholder={tr("类目 ID，输入后回车")}
              />
            ) : (
              <TreeSelect
                aria-label={tr("规则类目")}
                multiple
                showSearch
                treeNodeFilterProp="title"
                style={{ width: 260 }}
                maxTagCount="responsive"
                placeholder={tr("不限")}
                treeData={catTree(catList)}
              />
            )}
          </Form.Item>
          <Form.Item name="brandIds" label={tr("品牌")}>
            <Select
              aria-label={tr("规则品牌")}
              // tags：可从品牌列表选，也可手填品牌 ID（没有品牌读取权限时列表为空）
              mode="tags"
              showSearch
              optionFilterProp="label"
              style={{ width: 220 }}
              maxTagCount="responsive"
              placeholder={tr("不限")}
              options={Object.entries(brandName).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Form.Item name="compliance" label={tr("合规属性")}>
            <Select
              aria-label={tr("规则合规属性")}
              mode="multiple"
              style={{ width: 220 }}
              placeholder={tr("不限")}
              options={options(["HAZMAT", "LITHIUM_BATTERY", "PROP65", "CHILDREN"], COMPLIANCE)}
            />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {tr("新增规则")}</Button>
          <Button
            style={{ marginLeft: 8 }}
            onClick={async () => {
              try {
                const r = await post<S["ApplyTagRulesResponse"]>("/rules/apply");
                message.success(tr("变更 {{changed}} 个实例", { changed: r.changed }));
              } catch (e) {
                message.error(errorMessage(e, tr("操作失败")));
              }
            }}
          >
            {tr("立即执行")}</Button>
        </Form>
      </Card>
    </Space>
  );
}
