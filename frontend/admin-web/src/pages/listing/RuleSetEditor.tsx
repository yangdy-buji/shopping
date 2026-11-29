import { useQuery } from "@tanstack/react-query";
import type { AdminComponents } from "@yuanyuan/api-client";
import {
  Alert,
  Button,
  Checkbox,
  Col,
  Empty,
  Form,
  type FormInstance,
  Input,
  Row,
  Select,
  Space,
  Switch,
  Table,
  Tabs,
  Tag,
  TreeSelect,
  Typography,
} from "antd";
import { useState } from "react";
import { catalogApi, type CategoryItem } from "../../api";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type RuleSetContent = S["RuleSetContent"];

/** 词规则类别（与后端 RuleBook.KINDS 一致）。 */
export const RULE_KINDS: Record<string, string> = {
  PROHIBITED: t("违禁词"),
  PRICE: t("价格促销用语"),
  HEALTH_PHRASE: t("功效宣称短语"),
  HEALTH_VERB: t("功效动词"),
  DISEASE: t("疾病词"),
  CONTENT_REDLINE: t("内容红线（AI 文案）"),
};
const MATCH_TYPES = [
  { value: "WORD", label: t("整词匹配") },
  { value: "REGEX", label: t("正则表达式") },
];
/** 类目必备警示（与后端 RuleBook.WARNING_FLAGS 一致）。 */
const WARNING_FLAGS = [
  { value: "PROP65", label: t("加州 65 号提案警示") },
  { value: "HAZMAT", label: t("危险品") },
  { value: "CHILDREN", label: t("儿童产品") },
  { value: "BATTERIES", label: t("含电池") },
];
const HAZMAT_CLASSES = ["LIMITED_QUANTITY", ...Array.from({ length: 9 }, (_, i) => `CLASS_${i + 1}`)].map((v) => ({
  value: v,
  label: v === "LIMITED_QUANTITY" ? t("有限数量（LQ）") : t("第 {{n}} 类", { n: v.slice(6) }),
}));
const US_STATES = (
  "AL AK AZ AR CA CO CT DE DC FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY PR GU VI AS MP"
).split(" ");

type RuleRow = { code?: string; kind?: string; matchType?: string; pattern?: string };
type WarningRow = { categoryId?: string; flags?: string[] };
type ShipRow = { categoryId?: string; blockedStates?: string[]; noPoBox?: boolean; noApoFpo?: boolean; hazmatClass?: string };
export type RuleFormValues = {
  rules?: RuleRow[];
  capsAllowed?: string[];
  categoryWarnings?: WarningRow[];
  shipDefaults?: ShipRow[];
  note?: string;
};

/** 类目 ID：表单里用字符串（与类目树一致）；提交时安全范围内的整数按数字发，与原 JSON 一致。 */
const idOut = (v?: string) => {
  const n = Number(v);
  return v && Number.isSafeInteger(n) ? n : v;
};
const idIn = (v?: number | string) => (v === undefined || v === null ? undefined : String(v));

/** 规则内容 → 表单值（回显）。 */
export function contentToForm(c?: RuleSetContent | null): RuleFormValues {
  return {
    rules: (c?.rules ?? []).map((r) => ({ ...r })),
    capsAllowed: [...(c?.capsAllowed ?? [])],
    categoryWarnings: (c?.categoryWarnings ?? []).map((w) => ({ categoryId: idIn(w.categoryId), flags: [...(w.flags ?? [])] })),
    shipDefaults: (c?.shipDefaults ?? []).map((s) => ({
      categoryId: idIn(s.categoryId),
      blockedStates: [...(s.restriction?.blockedStates ?? [])],
      noPoBox: !!s.restriction?.noPoBox,
      noApoFpo: !!s.restriction?.noApoFpo,
      hazmatClass: s.restriction?.hazmatClass ?? undefined,
    })),
  };
}

/** 表单值 → 规则内容（提交格式与原 JSON 编辑一致，四个数组都带上）。 */
export function formToContent(v: RuleFormValues): RuleSetContent {
  return {
    rules: (v.rules ?? []).map((r) => ({
      code: (r.code ?? "").trim(),
      kind: r.kind,
      matchType: r.matchType,
      pattern: r.pattern ?? "",
    })),
    capsAllowed: (v.capsAllowed ?? []).map((s) => s.trim()).filter(Boolean),
    categoryWarnings: (v.categoryWarnings ?? []).map((w) => ({
      categoryId: idOut(w.categoryId) as number,
      flags: w.flags ?? [],
    })),
    shipDefaults: (v.shipDefaults ?? []).map((s) => ({
      categoryId: idOut(s.categoryId) as number,
      restriction: {
        blockedStates: s.blockedStates ?? [],
        noPoBox: !!s.noPoBox,
        noApoFpo: !!s.noApoFpo,
        hazmatClass: s.hazmatClass || undefined,
      },
    })),
  };
}

/** 高级模式的 JSON 补齐四个数组（缺的按空数组）。 */
function normalize(c: RuleSetContent): RuleSetContent {
  return {
    ...c,
    rules: c.rules ?? [],
    capsAllowed: c.capsAllowed ?? [],
    categoryWarnings: c.categoryWarnings ?? [],
    shipDefaults: c.shipDefaults ?? [],
  };
}

type TreeNode = { value: string; title: string; children?: TreeNode[] };
const toTree = (nodes: CategoryItem[] = []): TreeNode[] =>
  nodes.map((n) => ({ value: n.categoryId!, title: n.name ?? n.categoryId!, children: n.children?.length ? toTree(n.children) : undefined }));

function CategoryPicker(props: { value?: string; onChange?: (v?: string) => void; tree: TreeNode[]; label: string }) {
  // 没有类目读取权限（或类目树为空）时退回手填类目 ID，不影响配置
  if (props.tree.length === 0)
    return (
      <Input
        aria-label={props.label}
        placeholder={t("类目 ID")}
        value={props.value}
        onChange={(e) => props.onChange?.(e.target.value.trim() || undefined)}
      />
    );
  return (
    <TreeSelect
      aria-label={props.label}
      showSearch
      treeNodeFilterProp="title"
      placeholder={t("选择类目（含子类目）")}
      style={{ width: "100%" }}
      treeData={props.tree}
      value={props.value}
      onChange={props.onChange}
      treeDefaultExpandAll={false}
    />
  );
}

function WordRules({ form }: { form: FormInstance<RuleFormValues> }) {
  const [kind, setKind] = useState<string>();
  const rows: RuleRow[] = Form.useWatch("rules", form) ?? [];
  return (
    <Form.List
      name="rules"
      rules={[
        {
          validator: async (_, v?: RuleRow[]) => {
            if (!v?.length) throw new Error(t("至少保留一条词规则"));
          },
        },
      ]}
    >
      {(fields, { add, remove }, { errors }) => (
        <Space direction="vertical" size={12} style={{ width: "100%" }}>
          <Space wrap>
            <Select
              allowClear
              aria-label={t("按类别筛选规则")}
              placeholder={t("全部类别")}
              style={{ width: 200 }}
              value={kind}
              onChange={setKind}
              options={Object.entries(RULE_KINDS).map(([value, label]) => ({ value, label }))}
            />
            <Button onClick={() => add({ kind: kind ?? "PROHIBITED", matchType: "WORD" })}>{t("+ 添加词规则")}</Button>
            <Typography.Text type="secondary">{t("整词匹配不区分大小写；正则按 Java 语法校验，保存时由后端检查。")}</Typography.Text>
          </Space>
          <Table
            size="small"
            rowKey="key"
            pagination={false}
            scroll={{ y: 360 }}
            dataSource={fields.filter((f) => !kind || rows[f.name]?.kind === kind)}
            columns={[
              {
                title: t("规则号"),
                width: 200,
                render: (_, f) => (
                  <Form.Item
                    name={[f.name, "code"]}
                    style={{ margin: 0 }}
                    rules={[
                      { required: true, whitespace: true, message: t("请输入规则号") },
                      { max: 64, message: t("规则号最多 64 个字符") },
                      {
                        validator: async (_, v?: string) => {
                          const code = (v ?? "").trim();
                          const all: RuleRow[] = form.getFieldValue("rules") ?? [];
                          if (code && all.filter((r) => (r?.code ?? "").trim() === code).length > 1) throw new Error(t("规则号重复"));
                        },
                      },
                    ]}
                  >
                    <Input aria-label={t("规则号")} placeholder="custom.no-replica" />
                  </Form.Item>
                ),
              },
              {
                title: t("类别"),
                width: 170,
                render: (_, f) => (
                  <Form.Item name={[f.name, "kind"]} style={{ margin: 0 }} rules={[{ required: true, message: t("请选择类别") }]}>
                    <Select aria-label={t("规则类别")} options={Object.entries(RULE_KINDS).map(([value, label]) => ({ value, label }))} />
                  </Form.Item>
                ),
              },
              {
                title: t("匹配方式"),
                width: 130,
                render: (_, f) => (
                  <Form.Item name={[f.name, "matchType"]} style={{ margin: 0 }} rules={[{ required: true, message: t("请选择匹配方式") }]}>
                    <Select aria-label={t("匹配方式")} options={MATCH_TYPES} />
                  </Form.Item>
                ),
              },
              {
                title: t("匹配内容"),
                render: (_, f) => (
                  <Form.Item
                    name={[f.name, "pattern"]}
                    style={{ margin: 0 }}
                    rules={[
                      { required: true, whitespace: true, message: t("请输入要匹配的词或正则") },
                      { max: 4000, message: t("最多 4000 个字符") },
                    ]}
                  >
                    <Input.TextArea aria-label={t("匹配内容")} autoSize={{ minRows: 1, maxRows: 4 }} style={{ fontFamily: "monospace" }} />
                  </Form.Item>
                ),
              },
              {
                title: t("操作"),
                width: 70,
                render: (_, f) => (
                  <Button type="link" size="small" danger onClick={() => remove(f.name)}>
                    {t("删除")}
                  </Button>
                ),
              },
            ]}
          />
          <Form.ErrorList errors={errors} />
        </Space>
      )}
    </Form.List>
  );
}

function CategoryWarnings({ tree }: { tree: TreeNode[] }) {
  return (
    <Form.List name="categoryWarnings">
      {(fields, { add, remove }) => (
        <Space direction="vertical" size={12} style={{ width: "100%" }}>
          <Typography.Text type="secondary">
            {t("类目下（含子类目）的商品发品时必须带上勾选的警示；与类目自身的合规标记取并集，只增不减。")}
          </Typography.Text>
          {fields.length === 0 && <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t("暂未配置")} />}
          {fields.map((f) => (
            <Row key={f.key} gutter={16} align="top">
              <Col span={9}>
                <Form.Item name={[f.name, "categoryId"]} style={{ margin: 0 }} rules={[{ required: true, message: t("请选择类目") }]}>
                  <CategoryPicker tree={tree} label={t("警示类目")} />
                </Form.Item>
              </Col>
              <Col span={13}>
                <Form.Item
                  name={[f.name, "flags"]}
                  style={{ margin: 0 }}
                  rules={[{ required: true, type: "array", min: 1, message: t("至少勾选一项警示") }]}
                >
                  <Checkbox.Group options={WARNING_FLAGS} />
                </Form.Item>
              </Col>
              <Col span={2}>
                <Button type="link" size="small" danger onClick={() => remove(f.name)}>
                  {t("删除")}
                </Button>
              </Col>
            </Row>
          ))}
          <Button onClick={() => add({ flags: [] })}>{t("+ 添加类目警示")}</Button>
        </Space>
      )}
    </Form.List>
  );
}

function ShipDefaults({ tree }: { tree: TreeNode[] }) {
  return (
    <Form.List name="shipDefaults">
      {(fields, { add, remove }) => (
        <Space direction="vertical" size={12} style={{ width: "100%" }}>
          <Typography.Text type="secondary">
            {t("产品未单独设置配送限制时按这里的类目默认值（含子类目），优先于类目自身的默认。")}
          </Typography.Text>
          {fields.length === 0 && <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t("暂未配置")} />}
          {fields.map((f) => (
            <Row key={f.key} gutter={[16, 8]} align="middle" style={{ borderBottom: "1px solid rgba(5,5,5,0.06)", paddingBottom: 8 }}>
              <Col span={7}>
                <Form.Item name={[f.name, "categoryId"]} style={{ margin: 0 }} rules={[{ required: true, message: t("请选择类目") }]}>
                  <CategoryPicker tree={tree} label={t("配送限制类目")} />
                </Form.Item>
              </Col>
              <Col span={7}>
                <Form.Item name={[f.name, "blockedStates"]} style={{ margin: 0 }}>
                  <Select
                    mode="multiple"
                    allowClear
                    aria-label={t("禁运州")}
                    placeholder={t("禁运州（不选为不限）")}
                    maxTagCount="responsive"
                    options={US_STATES.map((s) => ({ value: s, label: s }))}
                  />
                </Form.Item>
              </Col>
              <Col span={4}>
                <Form.Item name={[f.name, "hazmatClass"]} style={{ margin: 0 }}>
                  <Select allowClear aria-label={t("危险品类别")} placeholder={t("非危险品")} options={HAZMAT_CLASSES} />
                </Form.Item>
              </Col>
              <Col span={4}>
                <Space direction="vertical" size={0}>
                  <Form.Item name={[f.name, "noPoBox"]} valuePropName="checked" style={{ margin: 0 }}>
                    <Checkbox>{t("不送 PO Box")}</Checkbox>
                  </Form.Item>
                  <Form.Item name={[f.name, "noApoFpo"]} valuePropName="checked" style={{ margin: 0 }}>
                    <Checkbox>{t("不送军邮 APO/FPO")}</Checkbox>
                  </Form.Item>
                </Space>
              </Col>
              <Col span={2}>
                <Button type="link" size="small" danger onClick={() => remove(f.name)}>
                  {t("删除")}
                </Button>
              </Col>
            </Row>
          ))}
          <Button onClick={() => add({ blockedStates: [], noPoBox: false, noApoFpo: false })}>{t("+ 添加类目默认值")}</Button>
        </Space>
      )}
    </Form.List>
  );
}

/**
 * 规则内容的结构化编辑（变更 iteration-5 #797）：词规则、大写白名单、类目必备警示、配送限制默认值分 Tab 编辑，
 * 前端组装成原来的 RuleSetContent 提交；“高级：编辑 JSON”供技术人员整体粘贴，实时校验，解析失败不能保存。
 */
export function RuleSetEditor({
  content,
  note,
  saving,
  onSave,
}: {
  content?: RuleSetContent | null;
  note?: string;
  saving?: boolean;
  onSave: (content: RuleSetContent, note?: string) => void;
}) {
  const [form] = Form.useForm<RuleFormValues>();
  const [advanced, setAdvanced] = useState(false);
  const [tab, setTab] = useState("rules");
  const [json, setJson] = useState("");
  const [jsonError, setJsonError] = useState<string>();
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories });
  const tree = toTree(Array.isArray(categories.data) ? categories.data : []);

  const parse = (text: string): RuleSetContent | undefined => {
    try {
      const v = JSON.parse(text) as unknown;
      if (!v || typeof v !== "object" || Array.isArray(v)) throw new Error();
      return normalize(v as RuleSetContent);
    } catch {
      return undefined;
    }
  };
  const onJson = (text: string) => {
    setJson(text);
    setJsonError(parse(text) ? undefined : t("不是合法的 JSON 对象，改正后才能保存或切回表单"));
  };
  const toggle = (on: boolean) => {
    if (on) {
      onJson(JSON.stringify(formToContent(form.getFieldsValue(true)), null, 2));
      setAdvanced(true);
      return;
    }
    const c = parse(json);
    if (!c) return;
    form.setFieldsValue(contentToForm(c));
    setAdvanced(false);
  };
  const submit = async () => {
    if (advanced) {
      const c = parse(json);
      if (c) onSave(c, form.getFieldValue("note"));
      return;
    }
    const v = await form.validateFields().catch((e: { errorFields?: { name: (string | number)[] }[] }) => {
      // 出错的字段可能在别的 Tab：切到第一个出错字段所在的 Tab
      const first = String(e.errorFields?.[0]?.name?.[0] ?? "");
      const target = { rules: "rules", capsAllowed: "caps", categoryWarnings: "warnings", shipDefaults: "ship" }[first];
      if (target) setTab(target);
      return undefined;
    });
    if (!v) return;
    onSave(formToContent(form.getFieldsValue(true)), form.getFieldValue("note"));
  };
  const counts = Form.useWatch([], form) as RuleFormValues | undefined;

  return (
    <Form<RuleFormValues> form={form} layout="vertical" initialValues={{ ...contentToForm(content), note }}>
      <Space style={{ width: "100%", justifyContent: "space-between", marginBottom: 8 }}>
        <Typography.Text type="secondary">{t("发布前须另一人复核；保存只更新草稿。")}</Typography.Text>
        <Space>
          <Switch size="small" checked={advanced} disabled={advanced && !!jsonError} onChange={toggle} aria-label={t("高级：编辑 JSON")} />
          <span>{t("高级：编辑 JSON")}</span>
        </Space>
      </Space>
      {advanced ? (
        <Form.Item
          label={t("规则内容")}
          validateStatus={jsonError ? "error" : undefined}
          help={jsonError ?? t("字段：rules、capsAllowed、categoryWarnings、shipDefaults")}
        >
          <Input.TextArea aria-label={t("规则内容")} rows={18} value={json} onChange={(e) => onJson(e.target.value)} style={{ fontFamily: "monospace" }} />
        </Form.Item>
      ) : (
        <Tabs
          activeKey={tab}
          onChange={setTab}
          items={[
            {
              key: "rules",
              label: (
                <span>
                  {t("词规则")} <Tag>{counts?.rules?.length ?? 0}</Tag>
                </span>
              ),
              forceRender: true,
              children: <WordRules form={form} />,
            },
            {
              key: "caps",
              label: (
                <span>
                  {t("大写白名单")} <Tag>{counts?.capsAllowed?.length ?? 0}</Tag>
                </span>
              ),
              forceRender: true,
              children: (
                <Form.Item
                  name="capsAllowed"
                  label={t("允许全大写的词")}
                  extra={t("标题里 4 个字母以上的全大写词默认提示，这里的词（如 HDMI、USB）不提示。输入后回车添加，可用逗号或空格一次添加多个。")}
                >
                  <Select mode="tags" aria-label={t("大写白名单")} tokenSeparators={[",", " "]} open={false} suffixIcon={null} />
                </Form.Item>
              ),
            },
            {
              key: "warnings",
              label: (
                <span>
                  {t("类目必备警示")} <Tag>{counts?.categoryWarnings?.length ?? 0}</Tag>
                </span>
              ),
              forceRender: true,
              children: <CategoryWarnings tree={tree} />,
            },
            {
              key: "ship",
              label: (
                <span>
                  {t("配送限制默认值")} <Tag>{counts?.shipDefaults?.length ?? 0}</Tag>
                </span>
              ),
              forceRender: true,
              children: <ShipDefaults tree={tree} />,
            },
          ]}
        />
      )}
      {advanced && <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={t("高级模式直接提交 JSON，内容合法性由后端校验。")} />}
      <Form.Item name="note" label={t("备注")} style={{ marginTop: 16 }}>
        <Input aria-label={t("备注")} placeholder={t("本次修改说明，复核人可见")} />
      </Form.Item>
      <Space>
        <Button type="primary" loading={saving} disabled={advanced && !!jsonError} onClick={submit}>
          {t("保存")}
        </Button>
      </Space>
    </Form>
  );
}
