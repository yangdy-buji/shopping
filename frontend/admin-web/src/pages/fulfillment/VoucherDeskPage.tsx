import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Descriptions, Form, Input, InputNumber, Select, Space, Table, Tabs, Tag } from "antd";
import { Button } from "../../ui/async";
import { useMemo, useState } from "react";
import {
  REDEEM_BLOCK_LABELS,
  newRequestId,
  voucherDeskApi,
  type VoucherLookup,
  type VoucherRedemptionRow,
} from "./virtualApi";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

/**
 * 核销台（专题“虚拟商品与租赁”“核销流程”；迭代 5 切片 5A）：选门店 → 扫码（扫码枪输入动态核销码）或备用码 + 手机后 4 位查券 →
 * 确认次数核销（每次核销一个新的 requestId，重复提交返回同一结果）→ 10 分钟内可撤销误核销。
 */
export function VoucherDeskPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const stores = useQuery({ queryKey: ["voucher-desk", "stores"], queryFn: voucherDeskApi.stores });
  const [storeId, setStoreId] = useState<string>();
  const [mode, setMode] = useState("scan");
  const [token, setToken] = useState("");
  const [backup, setBackup] = useState({ code: "", phone: "" });
  const [found, setFound] = useState<VoucherLookup | null>(null);
  const [uses, setUses] = useState(1);
  const [busy, setBusy] = useState(false);
  const [requestId, setRequestId] = useState(newRequestId);
  const currentStore = storeId ?? stores.data?.[0]?.id;
  const redemptions = useQuery({
    queryKey: ["voucher-desk", "redemptions", currentStore],
    queryFn: () => voucherDeskApi.redemptions({ storeId: currentStore }),
    enabled: !!currentStore,
  });

  const lookup = async () => {
    if (!currentStore) return;
    setBusy(true);
    setFound(null);
    try {
      const r = await voucherDeskApi.lookup(
        mode === "scan"
          ? { storeId: currentStore, redeemToken: token.trim() }
          : { storeId: currentStore, backupCode: backup.code.trim(), phoneLast4: backup.phone.trim() || undefined },
      );
      setFound(r);
      setUses(1);
      setRequestId(newRequestId());
    } catch (e) {
      message.error(errorMessage(e, t("查券失败")));
    } finally {
      setBusy(false);
      setToken("");
    }
  };

  const redeem = async () => {
    if (!found || !currentStore) return;
    setBusy(true);
    try {
      const r = await voucherDeskApi.redeem({
        requestId,
        voucherNo: found.voucherNo ?? "",
        storeId: currentStore,
        uses,
      });
      message.success(t("已核销 {{uses}} 次（{{redemptionNo}}）", { uses: r.uses, redemptionNo: r.redemptionNo }));
      setFound(null);
      setRequestId(newRequestId());
      await qc.invalidateQueries({ queryKey: ["voucher-desk", "redemptions"] });
    } catch (e) {
      message.error(errorMessage(e, t("核销失败")));
    } finally {
      setBusy(false);
    }
  };

  const reverse = async (row: VoucherRedemptionRow) => {
    try {
      await voucherDeskApi.reverse(row.redemptionNo ?? "");
      message.success(t("已撤销"));
      await qc.invalidateQueries({ queryKey: ["voucher-desk", "redemptions"] });
    } catch (e) {
      message.error(errorMessage(e, t("撤销失败")));
    }
  };

  const storeOptions = useMemo(
    () => (stores.data ?? []).map((s) => ({ value: s.id ?? "", label: `${s.name}（${s.address}）` })),
    [stores.data],
  );

  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Card title={t("核销台")}>
        <Form layout="vertical">
          <Form.Item label={t("门店")}>
            <Select
              aria-label={t("门店")}
              style={{ maxWidth: 480 }}
              showSearch={{ optionFilterProp: "label" }}
              options={storeOptions}
              value={currentStore}
              onChange={(v) => setStoreId(v)}
              placeholder={t("选择门店")}
            />
          </Form.Item>
          <Tabs
            activeKey={mode}
            onChange={setMode}
            items={[
              {
                key: "scan",
                label: t("扫码"),
                children: (
                  <Space.Compact style={{ maxWidth: 480, width: "100%" }}>
                    <Input
                      aria-label={t("动态核销码")}
                      autoFocus
                      placeholder={t("用扫码枪扫买家手机上的二维码")}
                      value={token}
                      onChange={(e) => setToken(e.target.value)}
                      onPressEnter={lookup}
                    />
                    <Button type="primary" loading={busy} onClick={lookup} disabled={!token.trim()}>
                      {t("查券")}</Button>
                  </Space.Compact>
                ),
              },
              {
                key: "backup",
                label: t("备用码"),
                children: (
                  <Space wrap>
                    <Input
                      aria-label={t("8 位备用码")}
                      placeholder={t("8 位备用码")}
                      maxLength={8}
                      value={backup.code}
                      onChange={(e) => setBackup((b) => ({ ...b, code: e.target.value }))}
                    />
                    <Input
                      aria-label={t("手机后 4 位")}
                      placeholder={t("买家手机号后 4 位")}
                      maxLength={4}
                      value={backup.phone}
                      onChange={(e) => setBackup((b) => ({ ...b, phone: e.target.value }))}
                    />
                    <Button type="primary" loading={busy} onClick={lookup} disabled={backup.code.trim().length !== 8}>
                      {t("查券")}</Button>
                  </Space>
                ),
              },
            ]}
          />
        </Form>
      </Card>
      {found && (
        <Card title={found.title}>
          <Descriptions column={2} size="small">
            <Descriptions.Item label={t("券号")}>{found.voucherNo}</Descriptions.Item>
            <Descriptions.Item label={t("订单")}>{found.orderNo}</Descriptions.Item>
            <Descriptions.Item label={t("买家")}>{found.buyerMasked}</Descriptions.Item>
            <Descriptions.Item label={t("有效期至")}>
              {found.validTo ? formatSiteTime(found.validTo) : ""}
            </Descriptions.Item>
            <Descriptions.Item label={t("次数")}>
              {t("已用")}{" "}{found.usedUses} {" "}{t("/ 共")}{" "}{found.totalUses}{t("，剩余")}{" "}<b>{found.remainingUses}</b>
            </Descriptions.Item>
            <Descriptions.Item label={t("本门店")}>
              {found.storeEligible ? <Tag color="green">{t("适用")}</Tag> : <Tag color="red">{t("不适用")}</Tag>}
            </Descriptions.Item>
          </Descriptions>
          {found.redeemable ? (
            <Space>
              <span>{t("核销次数")}</span>
              <InputNumber
                aria-label={t("核销次数")}
                min={1}
                max={Math.max(1, found.maxUsesPerRedemption ?? 1)}
                value={uses}
                onChange={(v) => setUses(Number(v ?? 1))}
              />
              <Button type="primary" loading={busy} onClick={redeem}>
                {t("确认核销")}</Button>
            </Space>
          ) : (
            <Alert type="warning" showIcon message={t("不可核销：{{value}}", { value: REDEEM_BLOCK_LABELS[found.reason ?? ""] ?? found.reason })} />
          )}
        </Card>
      )}
      <Card title={t("核销记录")}>
        <Table<VoucherRedemptionRow>
          rowKey="redemptionNo"
          size="small"
          loading={redemptions.isLoading}
          dataSource={redemptions.data?.items ?? []}
          pagination={false}
          columns={[
            { title: t("核销号"), dataIndex: "redemptionNo" },
            { title: t("券号"), dataIndex: "voucherNo" },
            { title: t("商品"), dataIndex: "title" },
            { title: t("门店"), dataIndex: "storeName" },
            { title: t("次数"), dataIndex: "uses" },
            {
              title: t("时间"),
              dataIndex: "redeemedAt",
              render: (v: string) => (v ? formatSiteTime(v) : ""),
            },
            {
              title: t("状态"),
              render: (_, r) =>
                r.reversedAt ? (
                  <Tag>{t("已撤销")}</Tag>
                ) : r.reversible ? (
                  <Button size="small" danger onClick={() => reverse(r)}>
                    {t("撤销")}</Button>
                ) : (
                  <Tag color="green">{t("已核销")}</Tag>
                ),
            },
          ]}
        />
      </Card>
    </Space>
  );
}
