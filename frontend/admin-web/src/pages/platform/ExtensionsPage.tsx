import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Col, Descriptions, Empty, Form, Input, Modal, Row, Space, Table, Tabs, Tag, Tree, Typography, type TreeDataNode } from "antd";
import { useMemo, useState } from "react";
import { useStaffSession } from "../../session";
import { t as tr } from "../../i18n";
import { extensionsApi, type SpiConfigEntry, type SpiIdentityItem, type SpiPackageItem } from "./extensionsApi";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string) => (v ? formatSiteTime(v) : "-");

const STATE_TAG: Record<string, { color: string; label: string }> = {
  ACTIVE: { color: "green", label: tr("启用") },
  DISABLED: { color: "default", label: tr("停用") },
  FAILED: { color: "red", label: tr("加载失败") },
};

const TYPE_LABEL: Record<string, string> = {
  connector: tr("接入包"),
  business: tr("业务包"),
  scene: tr("场景包"),
  platform: tr("平台默认"),
};

function StateTag({ state }: { state?: string }) {
  const s = STATE_TAG[state ?? ""] ?? { color: "default", label: state ?? "-" };
  return <Tag color={s.color}>{s.label}</Tag>;
}

type PackageAction = { pkg: SpiPackageItem; disable: boolean };

/** 启用 / 停用一个包：写原因；关键包停用要输入包编码二次确认。 */
function PackageActionModal({ action, onClose, onDone }: { action?: PackageAction; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ reason?: string; confirmCode?: string }>();
  const [busy, setBusy] = useState(false);
  const confirmCode = Form.useWatch("confirmCode", form);
  const pkg = action?.pkg;
  const needsCode = !!action?.disable && !!pkg?.critical;
  const submit = async () => {
    if (!action || !pkg?.code) return;
    const v = form.getFieldsValue();
    setBusy(true);
    try {
      if (action.disable) await extensionsApi.disablePackage(pkg.code, v.reason, needsCode ? v.confirmCode : undefined);
      else await extensionsApi.enablePackage(pkg.code, v.reason);
      message.success(action.disable ? tr("已停用") : tr("已启用"));
      form.resetFields();
      onDone();
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open={!!action}
      title={action?.disable ? tr("停用包 {{code}}？", { code: pkg?.code }) : tr("启用包 {{code}}？", { code: pkg?.code })}
      okText={action?.disable ? tr("停用") : tr("启用")}
      okButtonProps={{ danger: action?.disable, disabled: needsCode && confirmCode !== pkg?.code, loading: busy }}
      onOk={submit}
      onCancel={() => {
        form.resetFields();
        onClose();
      }}
      destroyOnHidden
    >
      <Space direction="vertical" style={{ width: "100%" }}>
        {action?.disable ? (
          <Typography.Paragraph>
            {tr("停用后，这个包的调用改走父身份上绑定的实现或平台默认实现；本服务器立即生效，其他服务器约 15 秒内生效，重启后保持停用。")}
          </Typography.Paragraph>
        ) : (
          <Typography.Paragraph>{tr("启用后，绑定到这个包的业务身份恢复使用它；其他服务器约 15 秒内生效。")}</Typography.Paragraph>
        )}
        {needsCode && (
          <Alert
            type="error"
            showIcon
            message={tr("这是关键包：停用后健康检查显示异常，依赖它的业务可能无法进行。")}
          />
        )}
        <Form form={form} layout="vertical">
          {needsCode && (
            <Form.Item name="confirmCode" label={tr("输入包编码 {{code}} 确认", { code: pkg?.code })}>
              <Input autoComplete="off" />
            </Form.Item>
          )}
          <Form.Item name="reason" label={tr("原因（记入审计）")}>
            <Input.TextArea rows={2} maxLength={200} />
          </Form.Item>
        </Form>
      </Space>
    </Modal>
  );
}

function PackagesTab({ canManage }: { canManage: boolean }) {
  const qc = useQueryClient();
  const list = useQuery({ queryKey: ["spi-packages"], queryFn: extensionsApi.packages });
  const [action, setAction] = useState<PackageAction>();
  return (
    <>
      <Table<SpiPackageItem>
        rowKey="code"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        // 一屏内滚动：顶栏、页头、提示条、页签约占 390px（UX 第二轮）
        scroll={{ y: "calc(100vh - 390px)" }}
        loading={list.isPending}
        pagination={false}
        dataSource={list.data ?? []}
        columns={[
          {
            title: tr("编码"),
            dataIndex: "code",
            width: 240,
            render: (c: string, p) => (
              <Space size={4}>
                <code>{c}</code>
                {p.critical && <Tag color="volcano">{tr("关键")}</Tag>}
              </Space>
            ),
          },
          { title: tr("类型"), dataIndex: "type", width: 100, render: (v?: string) => TYPE_LABEL[v ?? ""] ?? v ?? "-" },
          { title: tr("版本"), dataIndex: "version", width: 150, render: (v?: string) => v ?? "-" },
          {
            title: tr("状态"),
            dataIndex: "state",
            width: 140,
            render: (s: string, p) => (
              <Space size={4}>
                <StateTag state={s} />
                {s !== "FAILED" && p.disabledInConfig !== (s === "DISABLED") && <Tag color="gold">{tr("同步中")}</Tag>}
              </Space>
            ),
          },
          { title: tr("近一小时调用"), dataIndex: "calls1h", width: 120, render: (n?: number) => n ?? 0 },
          {
            title: tr("失败率"),
            dataIndex: "failureRate1h",
            width: 110,
            render: (r: number | undefined, p) => (p.calls1h ? `${((r ?? 0) * 100).toFixed(1)}% (${p.failures1h ?? 0})` : "-"),
          },
          {
            title: tr("最近错误"),
            key: "error",
            render: (_, p) => (
              <Space direction="vertical" size={0}>
                {p.error && <Typography.Text type="danger">{p.error}</Typography.Text>}
                {p.lastFailure && (
                  <Typography.Text type="secondary">
                    {time(p.lastFailureAt)} {p.lastFailure}
                  </Typography.Text>
                )}
                {!p.error && !p.lastFailure && "-"}
              </Space>
            ),
          },
          {
            title: tr("操作"),
            key: "ops",
            width: 80,
            render: (_, p) =>
              !canManage || p.state === "FAILED" || p.type === "platform" ? null : p.state === "ACTIVE" ? (
                <Button type="link" size="small" danger onClick={() => setAction({ pkg: p, disable: true })}>
                  {tr("停用")}
                </Button>
              ) : (
                <Button type="link" size="small" onClick={() => setAction({ pkg: p, disable: false })}>
                  {tr("启用")}
                </Button>
              ),
          },
        ]}
      />
      <PackageActionModal
        action={action}
        onClose={() => setAction(undefined)}
        onDone={() => {
          setAction(undefined);
          qc.invalidateQueries({ queryKey: ["spi-packages"] });
        }}
      />
    </>
  );
}

function toTree(items: SpiIdentityItem[]): TreeDataNode[] {
  const byParent = new Map<string, SpiIdentityItem[]>();
  for (const i of items) {
    const k = i.parentCode ?? "";
    byParent.set(k, [...(byParent.get(k) ?? []), i]);
  }
  const known = new Set(items.map((i) => i.code));
  const build = (parent: string): TreeDataNode[] =>
    (byParent.get(parent) ?? []).map((i) => ({
      key: i.code!,
      title: (
        <span>
          <code>{i.code}</code> <span>{i.name}</span> {i.status === "DISABLED" && <Tag>{tr("停用")}</Tag>}
        </span>
      ),
      children: build(i.code!),
    }));
  // 父身份不在列表里的（不应出现）也挂在顶层，免得看不见
  const orphans = items.filter((i) => i.parentCode && !known.has(i.parentCode)).map((i) => i.parentCode!);
  return [...build(""), ...[...new Set(orphans)].flatMap((p) => build(p))];
}

function IdentityConfigPanel({ identity, canManage, onChanged }: { identity: SpiIdentityItem; canManage: boolean; onChanged: () => void }) {
  const { message, modal } = App.useApp();
  const config = useQuery({ queryKey: ["spi-identity-config", identity.code], queryFn: () => extensionsApi.identityConfig(identity.code!) });
  const active = identity.status === "ACTIVE";
  const toggle = () =>
    modal.confirm({
      title: active ? tr("停用业务身份 {{code}}？", { code: identity.code }) : tr("启用业务身份 {{code}}？", { code: identity.code }),
      content: active
        ? tr("停用后该身份不能再产生新订单（不会改用父身份），已有订单照常处理；须先停用它的子身份。")
        : tr("启用后该身份可以再产生新订单；父身份须是启用状态。"),
      okButtonProps: { danger: active },
      onOk: async () => {
        try {
          await extensionsApi.setIdentityStatus(identity.code!, !active, identity.version ?? 0);
          message.success(active ? tr("已停用") : tr("已启用"));
          onChanged();
        } catch (e) {
          message.error(errorMessage(e, tr("操作失败")));
          onChanged();
        }
      },
    });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Descriptions
        size="small"
        column={2}
        items={[
          { key: "code", label: tr("编码"), children: <code>{identity.code}</code> },
          { key: "name", label: tr("名称"), children: identity.name },
          { key: "parent", label: tr("父身份"), children: identity.parentCode ? <code>{identity.parentCode}</code> : tr("（根）") },
          { key: "status", label: tr("状态"), children: <StateTag state={identity.status} /> },
          { key: "chain", label: tr("查找顺序"), children: (config.data?.chain ?? []).join(" → ") || "-" },
          { key: "updated", label: tr("更新时间"), children: time(identity.updatedAt) },
        ]}
      />
      {canManage && (
        <Button danger={active} onClick={toggle}>
          {active ? tr("停用身份") : tr("启用身份")}
        </Button>
      )}
      <Table<SpiConfigEntry>
        rowKey="path"
        size="small"
        loading={config.isPending}
        pagination={false}
        locale={{ emptyText: <Empty description={tr("这个身份及其父身份都没有配置")} /> }}
        dataSource={config.data?.entries ?? []}
        columns={[
          { title: tr("配置项"), dataIndex: "path", render: (p: string) => <code>{p}</code> },
          { title: tr("值"), dataIndex: "value", render: (v: string) => <code>{v}</code> },
          {
            title: tr("来源"),
            dataIndex: "from",
            render: (f: string, e) => (e.inherited ? <Tag>{tr("继承自 {{code}}", { code: f })}</Tag> : <Tag color="blue">{tr("本身份")}</Tag>),
          },
        ]}
      />
    </Space>
  );
}

function CreateIdentityModal({ open, onClose, onDone }: { open: boolean; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ code: string; name: string; reason?: string }>();
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    const v = await form.validateFields();
    setBusy(true);
    try {
      await extensionsApi.createIdentity(v.code.trim(), v.name.trim(), v.reason);
      message.success(tr("已新增"));
      form.resetFields();
      onDone();
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open={open} title={tr("新增业务身份")} okText={tr("新增")} okButtonProps={{ loading: busy }} onOk={submit} onCancel={onClose} destroyOnHidden>
      <Form form={form} layout="vertical">
        <Form.Item
          name="code"
          label={tr("编码")}
          extra={tr("最具体的在最左，如 s1024.vsmall.2c；父身份是去掉最左一段，须已存在且启用。")}
          rules={[{ required: true, message: tr("请填写编码") }]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item name="name" label={tr("名称")} rules={[{ required: true, message: tr("请填写名称") }]}>
          <Input maxLength={128} />
        </Form.Item>
        <Form.Item name="reason" label={tr("原因（记入审计）")}>
          <Input.TextArea rows={2} maxLength={200} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function IdentitiesTab({ canManage }: { canManage: boolean }) {
  const qc = useQueryClient();
  const list = useQuery({ queryKey: ["spi-identities"], queryFn: extensionsApi.identities });
  const [selected, setSelected] = useState<string>();
  const [creating, setCreating] = useState(false);
  const items = useMemo(() => list.data ?? [], [list.data]);
  const tree = useMemo(() => toTree(items), [items]);
  const current = items.find((i) => i.code === selected) ?? items[0];
  const refresh = () => {
    qc.invalidateQueries({ queryKey: ["spi-identities"] });
    qc.invalidateQueries({ queryKey: ["spi-identity-config"] });
  };
  return (
    <Row gutter={16}>
      <Col xs={24} md={9}>
        <Space direction="vertical" style={{ width: "100%" }}>
          {canManage && <Button onClick={() => setCreating(true)}>{tr("新增业务身份")}</Button>}
          {list.isPending ? null : (
            <Tree
              defaultExpandAll
              blockNode
              treeData={tree}
              selectedKeys={current?.code ? [current.code] : []}
              onSelect={(keys) => keys[0] && setSelected(String(keys[0]))}
            />
          )}
        </Space>
      </Col>
      <Col xs={24} md={15}>
        {current ? <IdentityConfigPanel key={current.code} identity={current} canManage={canManage} onChanged={refresh} /> : <Empty />}
      </Col>
      <CreateIdentityModal
        open={creating}
        onClose={() => setCreating(false)}
        onDone={() => {
          setCreating(false);
          refresh();
        }}
      />
    </Row>
  );
}

/**
 * 平台配置 / 扩展与接入（平台 SPI 计划 R6，变更 platform-spi #270–#279）：包随镜像发布，这里只看状态与启停；业务身份的配置随部署文件下发，
 * 这里只读展示合并结果与每一项的来源。状态与调用统计是当前这台服务器的。
 */
export function ExtensionsPage() {
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canManagePackages = perms.has("*") || perms.has("spi:manage");
  const canManageIdentities = perms.has("*") || perms.has("biz-identity:manage");
  return (
    <Card title={tr("扩展与接入")}>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 16 }}
        message={tr("包随版本发布，这里只能启用或停用；业务身份的配置随部署文件下发，这里只读。状态与近一小时统计来自当前这台服务器。")}
      />
      <Tabs
        items={[
          { key: "packages", label: tr("扩展包"), children: <PackagesTab canManage={canManagePackages} /> },
          { key: "identities", label: tr("业务身份"), children: <IdentitiesTab canManage={canManageIdentities} /> },
        ]}
      />
    </Card>
  );
}
