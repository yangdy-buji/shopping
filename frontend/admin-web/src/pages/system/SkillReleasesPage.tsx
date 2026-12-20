import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Descriptions, Form, Input, Modal, Space, Table, Tag, Tooltip, Typography } from "antd";
import { useState } from "react";
import { adminApi, type SkillRelease } from "../../api";
import { useStaffSession } from "../../session";
import { t } from "../../i18n";
import { useStaffNames } from "./useStaffNames";
import { formatSiteTime } from "../../siteTime";

const STATUS: Record<string, { label: string; color: string }> = {
  STAGED: { label: t("待复核"), color: "gold" },
  PUBLISHED: { label: t("已发布"), color: "green" },
  REJECTED: { label: t("已驳回"), color: "red" },
  DEPRECATED: { label: t("已废弃"), color: "default" },
};

const CLIENT: Record<string, string> = { API: t("开放接口"), MCP: "MCP", AGENT_INTERNAL: t("站内助手"), WORKBENCH: t("工作台导入"), SELECTION: t("智能选品") };

const time = (v?: string) => (v ? formatSiteTime(v) : "-");

/**
 * 系统设置 / 发品技能包：暂存当前代码版本（生成不可变快照）→ 另一名员工复核后发布 → 废弃旧版。
 * 发布人不能复核自己暂存的版本（后端同样校验）；复核时带上看到的校验和，内容被替换后需重新复核。
 */
export function SkillReleasesPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const me = session.data?.staffId;
  const staffName = useStaffNames();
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
  const fail = (e: unknown) => void message.error(errorMessage(e, t("操作失败")));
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
    <Card title={t("发品技能包")} extra={<Button type="primary" onClick={() => setStaging(true)}>{t("暂存当前版本")}</Button>}>
      <Descriptions size="small" column={3} style={{ marginBottom: 16 }}>
        <Descriptions.Item label={t("代码版本")}>{o?.buildVersion ?? "-"}</Descriptions.Item>
        <Descriptions.Item label={t("线上稳定版本")}>{o?.servedVersion ?? "-"}</Descriptions.Item>
        <Descriptions.Item label={t("公网地址")}>{o?.configuredBaseUrl || t("未配置，暂存时填写")}</Descriptions.Item>
      </Descriptions>
      {releases.data?.some((r) => r.status === "PUBLISHED") ? null : (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={t("还没有发布过版本")}
          description={t("目前技能包按代码与线上规范实时生成，内容会随类目变化。上线前请发布首个版本。")}
        />
      )}
      <Table<SkillRelease>
        rowKey="version"
        loading={releases.isPending}
        dataSource={releases.data}
        pagination={false}
        columns={[
          { title: t("版本"), dataIndex: "version", width: 100 },
          { title: t("状态"), dataIndex: "status", width: 90, render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag> },
          { title: t("校验和"), dataIndex: "archiveSha256", width: 140, render: (s: string) => <code style={{ whiteSpace: "nowrap" }}>{s?.slice(0, 12)}</code> },
          { title: t("发布人"), dataIndex: "publishedBy", width: 140, ellipsis: true, render: (v?: string) => staffName(v) },
          { title: t("复核人"), dataIndex: "approvedBy", width: 140, ellipsis: true, render: (v?: string) => staffName(v) },
          { title: t("发布时间"), dataIndex: "publishedAt", width: 170, render: time },
          { title: t("下载量"), dataIndex: "downloadCount", width: 80 },
          {
            // 驳回原因单独成列，操作列只放操作（UX 第二轮）
            title: t("备注"),
            dataIndex: "rejectNote",
            ellipsis: { showTitle: false },
            render: (v?: string) =>
              v ? (
                <Tooltip title={v}>
                  <Typography.Text type="secondary">{v}</Typography.Text>
                </Tooltip>
              ) : (
                "-"
              ),
          },
          {
            title: t("操作"),
            width: 110,
            render: (_, r) => (
              <Space>
                {r.status === "STAGED" ? (
                  <Button type="link" size="small" onClick={() => setReviewing(r)}>{t("复核")}</Button>
                ) : null}
                {r.status === "PUBLISHED" ? (
                  <Button
                    type="link"
                    size="small"
                    danger
                    onClick={() =>
                      modal.confirm({
                        title: t("废弃 {{version}}？", { version: r.version }),
                        content: t("v1 与 latest 不再指向它，固定版本目录仍可下载。"),
                        onOk: () => deprecate.mutateAsync(r.version!),
                      })
                    }
                  >
                    {t("废弃")}</Button>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      <Typography.Title level={5} style={{ marginTop: 24 }}>
        {t("首次提交校验通过率（近")}{" "}{o?.passRateDays ?? 30} {" "}{t("天，第一版提交；dryRun 校验不计）")}</Typography.Title>
      <Table
        rowKey="clientType"
        size="small"
        pagination={false}
        dataSource={o?.passRates}
        columns={[
          { title: t("来源"), dataIndex: "clientType", render: (c: string) => CLIENT[c] ?? c },
          { title: t("第一版提交"), dataIndex: "firstSubmissions" },
          { title: t("通过"), dataIndex: "passed" },
          {
            title: t("通过率"),
            render: (_, r) => (r.firstSubmissions ? `${Math.round(((r.passed ?? 0) * 100) / r.firstSubmissions)}%` : "-"),
          },
        ]}
      />

      <Modal
        open={staging}
        title={t("暂存当前版本")}
        okText={t("暂存")}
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
          {t("按代码版本")}{" "}{o?.buildVersion} {" "}{t("与线上规范生成快照，包内示例须通过校验。你将成为发布人，需由另一名员工复核后才会发布。")}</Typography.Paragraph>
        {o?.configuredBaseUrl ? null : (
          <Form.Item name="baseUrl" label={t("公网地址")} rules={[{ required: true, message: t("请填写开放平台公网地址") }]}>
            <Input placeholder="https://open.example.com" />
          </Form.Item>
        )}
      </Modal>

      <Modal
        open={!!reviewing}
        width={760}
        title={t("复核 {{version}}", { version: reviewing?.version })}
        onCancel={() => setReviewing(undefined)}
        footer={
          reviewing?.publishedBy === me ? (
            <Typography.Text type="secondary">{t("这是你暂存的版本，需由另一名员工复核。")}</Typography.Text>
          ) : (
            <Space>
              <Button danger onClick={() => { setRejecting(reviewing); setReviewing(undefined); }}>{t("驳回")}</Button>
              <Button type="primary" loading={approve.isPending} onClick={() => approve.mutate(reviewing!)}>{t("通过并发布")}</Button>
            </Space>
          )
        }
      >
        <Descriptions size="small" column={1}>
          <Descriptions.Item label={t("校验和")}><code>{reviewing?.archiveSha256}</code></Descriptions.Item>
          <Descriptions.Item label={t("公网地址")}>{reviewing?.baseUrl}</Descriptions.Item>
          <Descriptions.Item label={t("发布人")}>{staffName(reviewing?.publishedBy)}</Descriptions.Item>
        </Descriptions>
        <Typography.Title level={5}>{t("变更记录")}</Typography.Title>
        <pre style={{ whiteSpace: "pre-wrap" }}>{reviewing?.changelog}</pre>
        <Typography.Title level={5}>
          {t("文件 ·")}{" "}<a href={`/api/admin/v1/listing/skill-releases/${reviewing?.version}/archive`}>{t("下载整包")}</a>
        </Typography.Title>
        <Table
          rowKey="path"
          size="small"
          pagination={false}
          loading={files.isPending}
          dataSource={files.data}
          columns={[
            { title: t("路径"), dataIndex: "path" },
            { title: t("字节"), dataIndex: "size" },
          ]}
        />
      </Modal>

      <Modal
        open={!!rejecting}
        title={t("驳回 {{version}}", { version: rejecting?.version })}
        okText={t("驳回")}
        destroyOnHidden
        onCancel={() => setRejecting(undefined)}
        modalRender={(node) => (
          <Form layout="vertical" onFinish={(v: { note: string }) => reject.mutate({ version: rejecting!.version!, note: v.note })}>
            {node}
          </Form>
        )}
        okButtonProps={{ htmlType: "submit", danger: true, loading: reject.isPending }}
      >
        <Form.Item name="note" label={t("驳回原因")} rules={[{ required: true, message: t("请填写驳回原因") }, { max: 512 }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Modal>
    </Card>
  );
}
