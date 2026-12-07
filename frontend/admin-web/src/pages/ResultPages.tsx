import { Button, Result } from "antd";
import { Link, isRouteErrorResponse, useRouteError } from "react-router";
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

/**
 * 路由出错页（变更 iteration-5 #838）：页面渲染抛错时由路由的 errorElement 接住，只换掉内容区，菜单照常可用；
 * 原来没有错误边界，一个页面抛错整个后台白屏。只显示错误类型与消息，不显示堆栈。
 */
export function RouteErrorPage() {
  const error = useRouteError();
  const detail = isRouteErrorResponse(error)
    ? `${error.status} ${error.statusText}`
    : error instanceof Error
      ? `${error.name}: ${error.message}`
      : String(error);
  return (
    <Result
      status="error"
      title={t("页面出错了")}
      subTitle={t("这个页面出错了，其他页面不受影响。可以刷新重试；一直出现请把下面的信息发给技术同事。")}
      extra={[
        <Button key="reload" type="primary" onClick={() => window.location.reload()}>
          {t("刷新页面")}
        </Button>,
        <Link key="home" to="/">
          <Button>{t("返回工作台")}</Button>
        </Link>,
      ]}
    >
      <pre data-testid="route-error-detail" style={{ margin: 0, whiteSpace: "pre-wrap", wordBreak: "break-word" }}>
        {detail}
      </pre>
    </Result>
  );
}
