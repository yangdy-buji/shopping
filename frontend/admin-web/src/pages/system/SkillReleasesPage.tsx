import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Descriptions, Form, Input, Modal, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { adminApi, type SkillRelease } from "../../api";
import { useStaffSession } from "../../session";

const STATUS: Record<string, { label: string; color: string }> = {
  STAGED: { label: "待复核", color: "gold" },
  PUBLISHED: { label: "已发布", color: "green" },
  REJECTED: { label: "已驳回", color: "red" },
  DEPRECATED: { label: "已废弃", color: "default" },
};

const CLIENT: Record<string, string> = { API: "开放接口", MCP: "MCP", AGENT_INTERNAL: "站内助手", WORKBENCH: "工作台导入" };

const time = (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "-");

/**
 * 系统设置 / 发品技能包：暂存当前代码版本（生成不可变快照）→ 另一名员工复核后发布 → 废弃旧版。
 * 发布人不能复核自己暂存的版本（后端同样校验）；复核时带上看到的校验和，内容被替换后需重新复核。
 */
export function SkillReleasesPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const me = session.data?.staffId;
  const [staging, setStaging] = useState(false);
  const [reviewing, setReviewing] = useState<SkillRelease>();
  const [rejecting, setRejecting] = useState<SkillRelease>();
  const overview = useQuery({ queryKey: ["skill-overview"], queryFn: adminApi.skillOverview });
  const releases = useQuery({ queryKey: ["skill-releases"], queryFn: adminApi.skillReleases });
  const files = useQuery({
    queryKey: ["skill-release-files", reviewing?.version],
    queryFn: () => adminApi.skillReleaseFiles(reviewing!.version!),
    enabled: !!reviewing,
  });
  const refresh = () => {
    qc.invalidateQueries({ queryKey: ["skill-overview"] });
    qc.invalidateQueries({ queryKey: ["skill-releases"] });
  };
  const fail = (e: unknown) => message.error(errorMessage(e, "操作失败"));
  const stage = useMutation({
    mutationFn: adminApi.stageSkillRelease,
    onSuccess: () => {
      setStaging(false);
      refresh();
    },
    onError: fail,
  });
  const approve = useMutation({
    mutationFn: (r: SkillRelease) => adminApi.approveSkillRelease(r.version!, r.archiveSha256!),
    onSuccess: () => {
      setReviewing(undefined);
      refresh();
    },
    onError: (e) => {
      fail(e);
      refresh();
    },
  });
  const reject = useMutation({
    mutationFn: (v: { version: string; note: string }) => adminApi.rejectSkillRelease(v.version, v.note),
    onSuccess: () => {
      setRejecting(undefined);
      refresh();
    },
    onError: fail,
  });
  const deprecate = useMutation({ mutationFn: adminApi.deprecateSkillRelease, onSuccess: refresh, onError: fail });
  const o = overview.data;

  return (
    <Card title="发品技能包" extra={<Button type="primary" onClick={() => setStaging(true)}>暂存当前版本</Button>}>
      <Descriptions size="small" column={3} style={{ marginBottom: 16 }}>
        <Descriptions.Item label="代码版本">{o?.buildVersion ?? "-"}</Descriptions.Item>
        <Descriptions.Item label="线上稳定版本">{o?.servedVersion ?? "-"}</Descriptions.Item>
        <Descriptions.Item label="公网地址">{o?.configuredBaseUrl || "未配置，暂存时填写"}</Descriptions.Item>
      </Descriptions>
      {releases.data?.some((r) => r.status === "PUBLISHED") ? null : (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message="还没有发布过版本"
          description="目前技能包按代码与线上规范实时生成，内容会随类目变化。上线前请发布首个版本。"
        />
      )}
      <Table<SkillRelease>
        rowKey="version"
        loading={releases.isPending}
        dataSource={releases.data}
        pagination={false}
        columns={[
          { title: "版本", dataIndex: "version" },
          { title: "状态", dataIndex: "status", render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag> },
          { title: "校验和", dataIndex: "archiveSha256", render: (s: string) => <code>{s?.slice(0, 12)}</code> },
          { title: "发布人", dataIndex: "publishedBy" },
          { title: "复核人", dataIndex: "approvedBy", render: (v?: string) => v ?? "-" },
          { title: "发布时间", dataIndex: "publishedAt", render: time },
          { title: "下载量", dataIndex: "downloadCount" },
          {
            title: "操作",
            render: (_, r) => (
              <Space>
                {r.status === "STAGED" ? (
                  <Button size="small" type="primary" onClick={() => setReviewing(r)}>复核</Button>
                ) : null}
                {r.status === "PUBLISHED" ? (
                  <Button
                    size="small"
                    danger
                    onClick={() =>
                      modal.confirm({
                        title: `废弃 ${r.version}？`,
                        content: "v1 与 latest 不再指向它，固定版本目录仍可下载。",
                        onOk: () => deprecate.mutateAsync(r.version!),
                      })
                    }
                  >
                    废弃
                  </Button>
                ) : null}
                {r.status === "REJECTED" ? <Typography.Text type="danger">{r.rejectNote}</Typography.Text> : null}
              </Space>
            ),
          },
        ]}
      />
      <Typography.Title level={5} style={{ marginTop: 24 }}>
        首次提交校验通过率（近 {o?.passRateDays ?? 30} 天，第一版提交；dryRun 校验不计）
      </Typography.Title>
      <Table
        rowKey="clientType"
        size="small"
        pagination={false}
        dataSource={o?.passRates}
        columns={[
          { title: "来源", dataIndex: "clientType", render: (c: string) => CLIENT[c] ?? c },
          { title: "第一版提交", dataIndex: "firstSubmissions" },
          { title: "通过", dataIndex: "passed" },
          {
            title: "通过率",
            render: (_, r) => (r.firstSubmissions ? `${Math.round(((r.passed ?? 0) * 100) / r.firstSubmissions)}%` : "-"),
          },
        ]}
      />

      <Modal
        open={staging}
        title="暂存当前版本"
        okText="暂存"
        destroyOnHidden
        confirmLoading={stage.isPending}
        onCancel={() => setStaging(false)}
        modalRender={(node) => (
          <Form layout="vertical" onFinish={(v: { baseUrl?: string }) => stage.mutate(v.baseUrl)}>
            {node}
          </Form>
        )}
        okButtonProps={{ htmlType: "submit" }}
      >
        <Typography.Paragraph>
          按代码版本 {o?.buildVersion} 与线上规范生成快照，包内示例须通过校验。你将成为发布人，需由另一名员工复核后才会发布。
        </Typography.Paragraph>
        {o?.configuredBaseUrl ? null : (
          <Form.Item name="baseUrl" label="公网地址" rules={[{ required: true, message: "请填写开放平台公网地址" }]}>
            <Input placeholder="https://open.example.com" />
          </Form.Item>
        )}
      </Modal>

      <Modal
        open={!!reviewing}
        width={760}
        title={`复核 ${reviewing?.version}`}
        onCancel={() => setReviewing(undefined)}
        footer={
          reviewing?.publishedBy === me ? (
            <Typography.Text type="secondary">这是你暂存的版本，需由另一名员工复核。</Typography.Text>
          ) : (
            <Space>
              <Button danger onClick={() => { setRejecting(reviewing); setReviewing(undefined); }}>驳回</Button>
              <Button type="primary" loading={approve.isPending} onClick={() => approve.mutate(reviewing!)}>通过并发布</Button>
            </Space>
          )
        }
      >
        <Descriptions size="small" column={1}>
          <Descriptions.Item label="校验和"><code>{reviewing?.archiveSha256}</code></Descriptions.Item>
          <Descriptions.Item label="公网地址">{reviewing?.baseUrl}</Descriptions.Item>
          <Descriptions.Item label="发布人">{reviewing?.publishedBy}</Descriptions.Item>
        </Descriptions>
        <Typography.Title level={5}>变更记录</Typography.Title>
        <pre style={{ whiteSpace: "pre-wrap" }}>{reviewing?.changelog}</pre>
        <Typography.Title level={5}>
          文件 · <a href={`/api/admin/v1/listing/skill-releases/${reviewing?.version}/archive`}>下载整包</a>
        </Typography.Title>
        <Table
          rowKey="path"
          size="small"
          pagination={false}
          loading={files.isPending}
          dataSource={files.data}
          columns={[
            { title: "路径", dataIndex: "path" },
            { title: "字节", dataIndex: "size" },
          ]}
        />
      </Modal>

      <Modal
        open={!!rejecting}
        title={`驳回 ${rejecting?.version}`}
        okText="驳回"
        destroyOnHidden
        onCancel={() => setRejecting(undefined)}
        modalRender={(node) => (
          <Form layout="vertical" onFinish={(v: { note: string }) => reject.mutate({ version: rejecting!.version!, note: v.note })}>
            {node}
          </Form>
        )}
        okButtonProps={{ htmlType: "submit", danger: true, loading: reject.isPending }}
      >
        <Form.Item name="note" label="驳回原因" rules={[{ required: true, message: "请填写驳回原因" }, { max: 512 }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Modal>
    </Card>
  );
}
