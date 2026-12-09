import { keepPreviousData, useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Descriptions, Modal, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { label } from "../../dict";
import { t } from "../../i18n";
import { LoadError } from "./LoadError";
import { FAIL_CODE, RUN_TRIGGER, b2bApi, retryable, runStatusText, time, useAttempt, type B2bPublishRun, type B2bPublishStatus } from "./b2bApi";

/** 状态与计划每 15 秒刷新一次；react-query 默认在页面隐藏时暂停轮询，离开页面（卸载）即停。 */
const POLL_MS = 15_000;
const PAGE = 20;
/** 后端单页上限 100：到了就不再加载更多（更早的记录在发布记录里查不到，回滚只能选最近的）。 */
const MAX_RUNS = 100;

const STATE_COLOR: Record<string, string> = { BUILDING: "processing", WAITING_LIVE: "processing", LIVE: "success", FAILED: "error", SKIPPED: "default" };

/** 页面上的“当前状态”：有进行中的发布看它，否则看最近一次。 */
function stateOf(s?: B2bPublishStatus): B2bPublishRun | undefined {
  return s?.current ?? s?.last ?? undefined;
}

function failText(r: B2bPublishRun) {
  return r.failCode ? label(FAIL_CODE, r.failCode) : undefined;
}

/**
 * B2B 站点发布（权限 b2b:publish）：当前状态、手动发布、回滚、发布记录。发布与回滚只登记请求，由 worker 约每 30 秒一轮执行，
 * 所以结果靠轮询。回滚只能回到曾经上线过的快照；目标里有封禁产品等会被拒绝，原因写在发布记录里。
 */
export function PublishPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [busy, setBusy] = useState(false);
  const [rollbackTo, setRollbackTo] = useState<string>();
  const status = useQuery({ meta: { silentError: true }, queryKey: ["b2b-publish-status"], queryFn: b2bApi.publishStatus, refetchInterval: POLL_MS });
  const [runsSize, setRunsSize] = useState(PAGE);
  const attempt = useAttempt();
  const runs = useQuery({ meta: { silentError: true }, queryKey: ["b2b-publish-runs", runsSize], queryFn: () => b2bApi.publishRuns(1, runsSize), refetchInterval: POLL_MS, placeholderData: keepPreviousData });
  const s = status.data;
  const cur = stateOf(s);
  const rows = runs.data?.items ?? [];
  const available = !!s?.enabled && !!s?.configured;
  const rollbackable = rows.filter(
    (r, i) =>
      r.status === "LIVE" && r.catalogVersion && r.catalogVersion !== s?.liveVersion && rows.findIndex((x) => x.status === "LIVE" && x.catalogVersion === r.catalogVersion) === i,
  );

  const refresh = () => {
    void qc.invalidateQueries({ queryKey: ["b2b-publish-status"] });
    void qc.invalidateQueries({ queryKey: ["b2b-publish-runs"] });
  };

  /** 已有发布在进行中不是故障：提示一下等它完成。 */
  const fail = (e: unknown) => {
    if (e instanceof ApiError && e.code === "B2B_PUBLISH_RUNNING") message.info(t("已有发布在进行中，请等它完成"));
    else message.error(errorMessage(e, t("操作失败")));
    refresh();
  };

  const publishNow = async () => {
    setBusy(true);
    try {
      await attempt("publish", null, (key) => b2bApi.publishSite(key));
      message.success(t("已登记发布，约 30 秒内开始构建"));
      refresh();
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  const rollback = async () => {
    if (!rollbackTo) return;
    setBusy(true);
    try {
      await attempt("rollback", { rollbackTo }, (key) => b2bApi.rollback(rollbackTo, key));
      message.success(t("已登记回滚"));
      setRollbackTo(undefined);
      refresh();
    } catch (e) {
      setRollbackTo(undefined);
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card
      title={t("站点发布")}
      extra={
        <Space>
          <Link to="/b2b/publish/redirects">{t("站点跳转")}</Link>
          <Button type="primary" loading={busy} disabled={!available || s?.current?.status === "BUILDING"} onClick={publishNow}>
            {t("立即发布")}
          </Button>
        </Space>
      }
    >
      <Space orientation="vertical" size="middle" style={{ width: "100%" }}>
        {status.isError && <LoadError error={status.error} onRetry={() => void status.refetch()} />}
        {s && !s.enabled && <Alert type="warning" showIcon message={t("站点发布开关（b2b.site-publish）还没打开，现在不会发布。")} />}
        {s?.enabled && !s.configured && <Alert type="warning" showIcon message={t("站点存储或构建钩子还没配好，发布不可用。配置见运行手册 docs/runbook/b2b-site.md。")} />}
        {s?.dirty && (
          <Alert type="info" showIcon message={t("有修改等待自动发布（最早一次修改在 {{time}}）；安静一段时间后自动发出，也可以立即发布。", { time: time(s.dirtySince) })} />
        )}
        {s?.forced && <Alert type="warning" showIcon message={t("有产品被封禁，已排队强制发布：不等去抖，尽快把它从站点撤下。")} />}
        {s?.rolledBackHashUnknown && <Alert type="warning" showIcon message={t("站点处于回滚状态，有改动未自动上线，确认后手动发布")} />}
        {s?.rolledBack && (
          <Alert type="warning" showIcon message={t("站点停在回滚版本 {{v}}。下一次会影响站点的修改、产品封禁或手动发布，才会发出库里的最新内容。", { v: s.liveVersion ?? "" })} />
        )}

        <div data-testid="publish-state" aria-live="polite">
          {cur ? (
            <Space orientation="vertical" size={4}>
              <Space>
                <Typography.Text strong>{t("当前状态")}</Typography.Text>
                <Tag color={STATE_COLOR[cur.status ?? ""]}>{runStatusText(cur)}</Tag>
              </Space>
              <Typography.Text type="secondary">
                {cur.status === "BUILDING" && t("已登记，worker 约 30 秒一轮，构建完成后站点才更新。")}
                {cur.status === "WAITING_LIVE" && t("快照已写好，等站点构建上线。")}
                {cur.status === "LIVE" && t("站点已更新到这一版（{{time}}）。", { time: time(cur.liveAt) })}
                {cur.status === "SKIPPED" && (cur.failCode ? failText(cur) : t("内容和线上一样，没有重新发布。"))}
                {cur.status === "FAILED" &&
                  (retryable(cur)
                    ? t("{{reason}}；修好后可以再次发布，可重试的原因系统也会自动重试。", { reason: failText(cur) ?? t("内部错误") })
                    : t("{{reason}}；不会自动重试，处理原因或修改内容后再发布。", { reason: failText(cur) ?? t("内部错误") }))}
              </Typography.Text>
            </Space>
          ) : (
            <Typography.Text type="secondary">{status.isPending ? t("加载中") : status.isError ? "—" : t("还没有发布过")}</Typography.Text>
          )}
        </div>

        <Descriptions size="small" column={2} bordered>
          <Descriptions.Item label={t("线上版本")}>{s?.liveVersion ? <code>{s.liveVersion}</code> : "—"}</Descriptions.Item>
          <Descriptions.Item label={t("可回滚版本")}>{rollbackable.length}</Descriptions.Item>
        </Descriptions>

        <Tabs
          items={[
            {
              key: "runs",
              label: t("发布记录"),
              children: (
                <Space orientation="vertical" size={8} style={{ width: "100%" }}>
                  {runs.isError && <LoadError error={runs.error} onRetry={() => void runs.refetch()} />}
                  <Table<B2bPublishRun>
                    rowKey="id"
                    size="middle"
                    sticky={{ offsetHeader: 56 }}
                    scroll={{ x: "max-content", y: "calc(100vh - 490px)" }}
                    loading={runs.isPending}
                    pagination={false}
                    dataSource={rows}
                    columns={[
                      { title: t("请求时间"), dataIndex: "requestedAt", render: time },
                      { title: t("方式"), dataIndex: "trigger", render: (v: string) => label(RUN_TRIGGER, v) },
                      { title: t("状态"), dataIndex: "status", render: (_: string, r) => <Tag color={STATE_COLOR[r.status ?? ""]}>{runStatusText(r)}</Tag> },
                      { title: t("版本"), dataIndex: "catalogVersion", render: (v?: string) => (v ? <code>{v}</code> : "—") },
                      { title: t("上线时间"), dataIndex: "liveAt", render: time },
                      {
                        title: t("原因"),
                        render: (_, r) =>
                          r.failCode ? (
                            <span>
                              {failText(r)}
                              {r.failDetail ? `：${r.failDetail}` : ""}
                            </span>
                          ) : (
                            "—"
                          ),
                      },
                    ]}
                  />
                  {(runs.data?.total ?? 0) > rows.length && rows.length < MAX_RUNS && (
                    <Button onClick={() => setRunsSize((n) => Math.min(MAX_RUNS, n + PAGE))}>{t("加载更多")}</Button>
                  )}
                </Space>
              ),
            },
            {
              key: "rollback",
              label: t("回滚（{{n}}）", { n: rollbackable.length }),
              forceRender: true,
              children: (
                <Space orientation="vertical" size={8} style={{ width: "100%" }}>
                  <Typography.Text type="secondary">
                    {t("只能回到曾经上线过的版本，并且那个版本里的产品都没有被封禁。回滚后站点停在旧版本，之后的修改要等下一次会影响站点的改动才会发出去。")}
                  </Typography.Text>
                  <Table<B2bPublishRun>
                    rowKey="id"
                    size="middle"
                    sticky={{ offsetHeader: 56 }}
                    scroll={{ y: "calc(100vh - 490px)" }}
                    pagination={false}
                    dataSource={rollbackable}
                    locale={{ emptyText: t("没有可回滚的历史版本") }}
                    columns={[
                      { title: t("版本"), dataIndex: "catalogVersion", render: (v: string) => <code>{v}</code> },
                      { title: t("上线时间"), dataIndex: "liveAt", render: time },
                      {
                        title: t("操作"),
                        render: (_, r) => (
                          <Button type="link" size="small" danger onClick={() => setRollbackTo(r.catalogVersion!)}>
                            {t("回滚到此版本")}
                          </Button>
                        ),
                      },
                    ]}
                  />
                </Space>
              ),
            },
          ]}
        />
      </Space>
      <Modal
        title={t("回滚站点")}
        open={!!rollbackTo}
        okText={t("确认回滚")}
        okButtonProps={{ danger: true, loading: busy }}
        cancelText={t("取消")}
        onOk={rollback}
        onCancel={() => setRollbackTo(undefined)}
        destroyOnHidden
      >
        <Alert type="warning" showIcon message={t("站点会回到版本 {{v}}，现在线上的内容会被替换。", { v: rollbackTo ?? "" })} />
      </Modal>
    </Card>
  );
}
