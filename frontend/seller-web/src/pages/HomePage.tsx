import { useQuery } from "@tanstack/react-query";
import { Alert, Card, Col, Row, Statistic } from "antd";
import { Link } from "react-router";
import { sellerApi } from "../api";
import { t } from "../i18n";
import { PERM, useCan, useSession } from "../session";
import { PageTitle } from "../ui/common";

export function HomePage() {
  const session = useSession().data;
  const canProfile = useCan(PERM.PROFILE);
  const canShip = useCan(PERM.ORDER_SHIP);
  const q = useQuery({ queryKey: ["home"], queryFn: sellerApi.home });
  const d = q.data;
  const onboarding = session?.sellerStatus === "ONBOARDING";
  const cards: [string, number | undefined | null, string][] = [
    [t("待发货"), d?.toShip, "/deliveries"],
    [t("已超过发货时限"), d?.overdue, "/deliveries?tab=OVERDUE"],
    [t("待处理的售后"), d?.aftersaleToReview, "/aftersales"],
    [t("待验收的退货"), d?.returnsToInspect, "/aftersales?view=inspect"],
    [t("在售商品"), d?.onShelf, "/products?status=ON_SHELF"],
  ];
  return (
    <>
      <PageTitle>{t("首页")}</PageTitle>
      {onboarding && (
        <Alert
          type="info"
          showIcon
          title={t("还差一步：提交店铺资料")}
          description={canProfile ? <Link to="/profile">{t("去填写资料或查看审核结果")}</Link> : t("店长提交资料并通过审核后，你就可以开始工作。")}
        />
      )}
      {!onboarding && d?.shippingReady === false && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          title={t("还没有设置发货地址和运费，现在不能上架商品")}
          description={canShip ? <Link to="/shipping">{t("去设置")}</Link> : t("请店长或仓库同事设置。")}
        />
      )}
      {!onboarding && (
        <Row gutter={[16, 16]}>
          {cards
            .filter(([, n]) => n !== undefined && n !== null)
            .map(([title, n, to]) => (
              <Col key={title} xs={12} md={8} xl={4}>
                <Link to={to}>
                  <Card hoverable>
                    <Statistic title={title} value={n!} />
                  </Card>
                </Link>
              </Col>
            ))}
        </Row>
      )}
    </>
  );
}
