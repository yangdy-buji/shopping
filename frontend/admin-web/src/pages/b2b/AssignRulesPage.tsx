import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Popconfirm, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { ActionModal } from "./ActionModal";
import { LoadError } from "./LoadError";
import { useAttempt } from "./b2bApi";
import { oppApi, type AssignRule } from "./opportunityApi";

const KEY = ["b2b-assign-rules"];
const nameOf = (r: AssignRule) => r.categoryName?.zh || r.categoryName?.en || r.categoryId || "";

function RuleModal({ rule, onClose, onDone }: { rule: AssignRule; onClose: () => void; onDone: () => void }) {
  const attempt = useAttempt();
  const staff = useQuery({ meta: { silentError: true }, queryKey: ["b2b-assignable-staff"], queryFn: oppApi.assignableStaff });
  const [staffId, setStaffId] = useState(rule.staffActive ? rule.staff?.id : undefined);
  return (
    <ActionModal
      title={t("“{{name}}”的默认负责人", { name: nameOf(rule) })}
      okText={t("保存")}
      disabled={!staffId || (!!rule.staffActive && staffId === rule.staff?.id)}
      notFoundText={t("这个类目已不存在，请关闭后刷新列表")}
      onClose={onClose}
      onGone={onClose}
      onDone={onDone}
      run={() => attempt(`rule-${rule.categoryId}`, staffId, (key) => oppApi.saveAssignRule(rule.categoryId!, staffId!, key))}
    >
      {staff.isError && <LoadError error={staff.error} onRetry={() => void staff.refetch()} />}
      <Select
        aria-label={t("默认负责人")}
        style={{ width: "100%" }}
        showSearch
        optionFilterProp="label"
        loading={staff.isPending}
        value={staffId}
        onChange={setStaffId}
        options={(staff.data ?? []).map((s) => ({ value: s.id!, label: s.lead ? t("{{name}}（主管）", { name: s.name ?? "" }) : (s.name ?? s.id) }))}
        notFoundContent={staff.isPending ? t("加载中") : t("没有可分派的员工")}
      />
    </ActionModal>
  );
}

/** 商机分派规则（权限 b2b:opportunity-lead）：按询盘首个商品的展示类目指定默认负责人。 */
export function AssignRulesPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ meta: { silentError: true }, queryKey: KEY, queryFn: oppApi.assignRules });
  const [editing, setEditing] = useState<AssignRule>();

  const remove = async (r: AssignRule) => {
    try {
      await oppApi.removeAssignRule(r.categoryId!);
      message.success(t("已清除，改为轮转"));
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      void qc.invalidateQueries({ queryKey: KEY });
    }
  };

  return (
    <Card title={t("分派规则")}>
      {q.isError && <LoadError error={q.error} onRetry={() => void q.refetch()} />}
      <Typography.Paragraph type="secondary">
        {t("新商机按首个商品的展示类目找默认负责人；没有指定、或那人已停用、没有商机权限时，轮转业务员，没有业务员则轮转主管。只影响以后的新商机。")}
      </Typography.Paragraph>
      <Table<AssignRule>
        rowKey="categoryId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 314px)" }}
        loading={q.isPending}
        dataSource={q.data ?? []}
        pagination={false}
        locale={{ emptyText: q.isError ? " " : t("还没有展示类目") }}
        columns={[
          {
            title: t("展示类目"),
            render: (_, r) => (
              <Space>
                {nameOf(r)}
                {r.categoryEnabled === false && <Tag>{t("已停用")}</Tag>}
              </Space>
            ),
          },
          {
            title: t("默认负责人"),
            render: (_, r) =>
              r.staff ? (
                <Space>
                  {r.staff.name ?? r.staff.id}
                  {r.staffActive === false && <Tag color="warning">{t("已停用，按轮转")}</Tag>}
                </Space>
              ) : (
                <Typography.Text type="secondary">{t("未指定，按轮转")}</Typography.Text>
              ),
          },
          {
            title: t("操作"),
            render: (_, r) => (
              <Space>
                <Button type="link" size="small" aria-label={t("指定 {{name}} 的负责人", { name: nameOf(r) })} onClick={() => setEditing(r)}>
                  {t("指定")}
                </Button>
                {r.staff && (
                  <Popconfirm title={t("清除后这个类目的新商机按轮转分派，确定？")} okText={t("确认")} cancelText={t("取消")} onConfirm={() => remove(r)}>
                    <Button type="link" size="small" danger aria-label={t("清除 {{name}} 的负责人", { name: nameOf(r) })}>
                      {t("清除")}
                    </Button>
                  </Popconfirm>
                )}
              </Space>
            ),
          },
        ]}
      />
      {editing && (
        <RuleModal
          rule={editing}
          onClose={() => setEditing(undefined)}
          onDone={() => {
            setEditing(undefined);
            message.success(t("已保存"));
            void qc.invalidateQueries({ queryKey: KEY });
          }}
        />
      )}
    </Card>
  );
}
