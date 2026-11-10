import { Button, Result } from "antd";
import { Link } from "react-router";
import { t } from "../i18n";

export function ForbiddenPage() {
  return <Result status="403" title={t("无权限")} subTitle={t("你没有访问此页面的权限，如需开通请联系管理员。")} />;
}

export function NotFoundPage() {
  return (
    <Result
      status="404"
      title={t("页面不存在")}
      extra={
        <Link to="/">
          <Button type="primary">{t("返回工作台")}</Button>
        </Link>
      }
    />
  );
}
