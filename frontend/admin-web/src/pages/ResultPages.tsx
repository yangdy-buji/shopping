import { Button, Result } from "antd";
import { Link } from "react-router";

export function ForbiddenPage() {
  return <Result status="403" title="无权限" subTitle="你没有访问此页面的权限，如需开通请联系管理员。" />;
}

export function NotFoundPage() {
  return (
    <Result
      status="404"
      title="页面不存在"
      extra={
        <Link to="/">
          <Button type="primary">返回工作台</Button>
        </Link>
      }
    />
  );
}
