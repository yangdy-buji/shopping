import { errorMessage } from "@yuanyuan/api-client";
import { App, DatePicker, Flex, Typography } from "antd";
import dayjs, { type Dayjs } from "dayjs";
import quarterOfYear from "dayjs/plugin/quarterOfYear";
import { useState } from "react";
import { t } from "../../i18n";
import { Button } from "../../ui/async";
import { downloadFile } from "../b2b/download";

dayjs.extend(quarterOfYear);
const BASE = "/api/admin/v1/settlement/sellers/tax-report";

/** 平台入驻商家的报送数据（中国站，iteration-5 #1073）：导出后由运营按主管部门的表格上传。 */
export function TaxReportTab() {
  const { message } = App.useApp();
  const [quarter, setQuarter] = useState<Dayjs>(() => dayjs().subtract(1, "quarter").startOf("quarter"));
  const download = async (run: () => Promise<void>) => {
    try {
      await run();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };
  return (
    <Flex vertical gap={24} align="start">
      <Typography.Paragraph type="secondary" style={{ margin: 0 }}>
        {t("只包含平台入驻商家；联营商家是平台的供货商，不用报送。导出会记审计，文件里有联系人信息，请妥善保管。")}
      </Typography.Paragraph>
      <div>
        <Typography.Title level={5}>{t("商家身份信息")}</Typography.Title>
        <Typography.Paragraph>{t("每个季度结束后的次月报税务部门；每年 1 月和 7 月报市场监管部门。")}</Typography.Paragraph>
        <Button onClick={() => download(() => downloadFile(`${BASE}/identities`, "seller-identities.csv", {}))}>{t("导出身份信息")}</Button>
      </div>
      <div>
        <Typography.Title level={5}>{t("商家收入信息")}</Typography.Title>
        <Typography.Paragraph>{t("每个季度结束后的次月报税务部门。销售按付款日、退款按退款日统计；全额退款的订单不计入订单数。")}</Typography.Paragraph>
        <Flex gap={8}>
          <DatePicker picker="quarter" aria-label={t("季度")} allowClear={false} value={quarter} onChange={(v) => v && setQuarter(v)} disabledDate={(d) => !d.endOf("quarter").isBefore(dayjs())} />
          <Button
            onClick={() =>
              download(() => {
                const q = { year: quarter.year(), quarter: quarter.quarter() };
                return downloadFile(`${BASE}/incomes`, `seller-incomes-${q.year}Q${q.quarter}.csv`, q);
              })
            }
          >
            {t("导出收入信息")}
          </Button>
        </Flex>
      </div>
    </Flex>
  );
}
