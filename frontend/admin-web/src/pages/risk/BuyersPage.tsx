import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, errorMessage, newIdempotencyKey } from "@yuanyuan/api-client";
import { App, Button, Card, Descriptions, Drawer, Form, Input, List, Modal, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { buyerAdminApi, type BuyerItem } from "../../api";
import { t as tr } from "../../i18n";
import { useStaffSession } from "../../session";
import { formatSiteTime } from "../../siteTime";
import { BuyerTagsCard } from "./BuyerTagsCard";

const STATUS: Record<string, { label: string; color: string }> = {
  NORMAL: { label: tr("正常"), color: "green" },
  FROZEN: { label: tr("冻结"), color: "orange" },
  BANNED: { label: tr("已封禁"), color: "red" },
  CLOSED: { label: tr("已注销"), color: "default" },
};
const statusTag = (s?: string) => (s ? <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag> : "-");

const ACTIONS: Record<string, string> = {
  "user:buyer:ban": tr("封禁"),
  "user:buyer:unban": tr("解封"),
  "risk:refund-abuse:update": tr("退款滥用名单"),
};

const time = (v?: string) => (v ? formatSiteTime(v) : "-");

interface Filter {
  email?: string;
  userId?: string;
  status?: string;
}

/**
 * 买家账号（管理后台 #13“用户与风控”：用户查询（脱敏显示）、封禁与解封；变更 iteration-5 #700–#709）。
 * 查看需 user:read，封禁 / 解封需 user:ban（原因必填，封禁后该买家所有设备立即登出）。邮箱只显示掩码，按邮箱查询须输入完整邮箱。
 */
export function BuyersPage() {
  const [filter, setFilter] = useState<Filter>({});
  const [page, setPage] = useState(1);
  const [openId, setOpenId] = useState<string>();
  const [form] = Form.useForm<Filter>();
  const buyers = useQuery({ meta: { silentError: true },
    queryKey: ["admin-buyers", filter, page],
    queryFn: () => buyerAdminApi.search({ page, size: 20, ...filter }),
  });

  return (
    <Card title={tr("买家账号")}>
      <Form
        form={form}
        layout="inline"
        style={{ marginBottom: 12, rowGap: 8 }}
        onFinish={(v) => {
          setFilter({ email: v.email?.trim() || undefined, userId: v.userId?.trim() || undefined, status: v.status });
          setPage(1);
        }}
      >
        <Form.Item name="email" label={tr("邮箱")}>
          <Input allowClear placeholder={tr("完整邮箱，精确匹配")} style={{ width: 240 }} />
        </Form.Item>
        <Form.Item name="userId" label={tr("买家 ID")}>
          <Input allowClear style={{ width: 200 }} />
        </Form.Item>
        <Form.Item name="status" label={tr("状态")}>
          <Select
            allowClear
            placeholder={tr("全部状态")}
            style={{ width: 200 }}
            options={Object.entries(STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit">{tr("查询")}</Button>
        </Form.Item>
      </Form>
      <Table<BuyerItem>
        rowKey="userId"
        loading={buyers.isPending}
        dataSource={buyers.data?.items}
        locale={buyers.isError ? { emptyText: errorMessage(buyers.error, tr("加载失败")) } : undefined}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 344px)" }}
        pagination={{ current: page, pageSize: 20, total: buyers.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          {
            title: tr("买家 ID"),
            dataIndex: "userId",
            width: 210,
            render: (v: string) => (
              <Typography.Text copyable style={{ whiteSpace: "nowrap", fontVariantNumeric: "tabular-nums" }}>
                {v}
              </Typography.Text>
            ),
          },
          { title: tr("邮箱（脱敏）"), dataIndex: "maskedEmail", render: (v?: string) => v ?? "-" },
          { title: tr("昵称"), dataIndex: "nickname", render: (v?: string) => v ?? "-" },
          { title: tr("状态"), dataIndex: "status", render: statusTag },
          { title: tr("注册时间"), dataIndex: "createdAt", width: 170, render: time },
          { title: tr("最近登录"), dataIndex: "lastLoginAt", width: 170, render: time },
          {
            title: tr("操作"),
            key: "op",
            width: 80,
            render: (_: unknown, b) => (
              <Button type="link" size="small" onClick={() => setOpenId(b.userId)}>{tr("详情")}</Button>
            ),
          },
        ]}
      />
      {openId && <BuyerDrawer userId={openId} onClose={() => setOpenId(undefined)} />}
    </Card>
  );
}

/** 买家详情：账号信息、后台操作记录；持有 user:ban 时可封禁 / 解封。 */
export function BuyerDrawer({ userId, onClose }: { userId: string; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const staff = useStaffSession();
  const perms = new Set(staff.data?.permissions ?? []);
  const canTag = perms.has("*") || perms.has("ext:tag");
  const canBan = perms.has("*") || perms.has("user:ban");
  const [mode, setMode] = useState<"ban" | "unban">();
  const [reason, setReason] = useState("");
  const [key, setKey] = useState("");
  const detail = useQuery({ meta: { silentError: true }, queryKey: ["admin-buyer", userId], queryFn: () => buyerAdminApi.detail(userId) });
  const b = detail.data?.buyer;
  const open = (m: "ban" | "unban") => {
    setMode(m);
    setReason("");
    setKey(newIdempotencyKey());
  };
  const submit = useMutation({
    mutationFn: () =>
      mode === "ban"
        ? buyerAdminApi.ban(userId, reason.trim(), b?.version, key)
        : buyerAdminApi.unban(userId, reason.trim(), b?.version, key),
    onSuccess: () => {
      void message.success(mode === "ban" ? tr("已封禁，该买家所有设备已登出") : tr("已解封"));
      setMode(undefined);
      void qc.invalidateQueries({ queryKey: ["admin-buyer", userId] });
      void qc.invalidateQueries({ queryKey: ["admin-buyers"] });
    },
    onError: (e) => {
      if (e instanceof ApiError && e.code === "COMMON_CONFLICT") {
        // 版本冲突（UAT E31）：别人刚改过该买家（如买家改了资料），刷新详情后按新版本重新提交；换新的幂等键，避免重放旧请求的 409
        void message.warning(tr("数据已更新，请刷新后重试"));
        setKey(newIdempotencyKey());
        void qc.invalidateQueries({ queryKey: ["admin-buyer", userId] });
        void qc.invalidateQueries({ queryKey: ["admin-buyers"] });
        return;
      }
      void message.error(errorMessage(e, tr("操作失败")));
    },
  });

  return (
    <Drawer
      open
      width={640}
      title={tr("买家详情")}
      onClose={onClose}
      extra={
        b && canBan ? (
          b.status === "NORMAL" || b.status === "FROZEN" ? (
            <Button danger onClick={() => open("ban")}>{tr("封禁")}</Button>
          ) : b.status === "BANNED" ? (
            <Button onClick={() => open("unban")}>{tr("解封")}</Button>
          ) : null
        ) : null
      }
    >
      {detail.isError && <Typography.Text type="danger">{errorMessage(detail.error, tr("加载失败"))}</Typography.Text>}
      {b && (
        <Space direction="vertical" style={{ width: "100%" }} size={16}>
          <Descriptions column={2} size="small" bordered>
            <Descriptions.Item label={tr("买家 ID")}>{b.userId}</Descriptions.Item>
            <Descriptions.Item label={tr("邮箱（脱敏）")}>{b.maskedEmail ?? "-"}</Descriptions.Item>
            <Descriptions.Item label={tr("昵称")}>{b.nickname ?? "-"}</Descriptions.Item>
            <Descriptions.Item label={tr("状态")}>{statusTag(b.status)}</Descriptions.Item>
            <Descriptions.Item label={tr("注册方式")}>{b.registerSource ?? "-"}</Descriptions.Item>
            <Descriptions.Item label={tr("注册时间")}>{time(b.createdAt)}</Descriptions.Item>
            <Descriptions.Item label={tr("最近登录")}>{time(b.lastLoginAt)}</Descriptions.Item>
          </Descriptions>
          {canTag && <BuyerTagsCard userId={userId} />}
          <Typography.Title level={5}>{tr("操作记录")}</Typography.Title>
          <List
            size="small"
            locale={{ emptyText: tr("暂无记录") }}
            dataSource={detail.data?.history ?? []}
            renderItem={(h) => (
              <List.Item>
                {ACTIONS[h.action ?? ""] ?? h.action} · {h.reason ?? "-"}（{time(h.createdAt)} {tr("· 员工")} {h.operatorId}）
              </List.Item>
            )}
          />
        </Space>
      )}
      <Modal
        open={!!mode}
        title={mode === "ban" ? tr("封禁买家") : tr("解封买家")}
        okText={mode === "ban" ? tr("封禁") : tr("解封")}
        okButtonProps={{ danger: mode === "ban", disabled: !reason.trim(), loading: submit.isPending }}
        onOk={() => submit.mutate()}
        onCancel={() => setMode(undefined)}
      >
        {mode === "ban" && (
          <Typography.Paragraph type="secondary">{tr("封禁后该买家不能登录，所有设备上的登录立即失效。")}</Typography.Paragraph>
        )}
        <Input.TextArea
          aria-label={tr("原因")}
          maxLength={255}
          rows={3}
          value={reason}
          placeholder={tr("原因（必填，记入审计）")}
          onChange={(e) => setReason(e.target.value)}
        />
      </Modal>
    </Drawer>
  );
}
