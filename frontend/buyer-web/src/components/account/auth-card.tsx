import type { ReactNode } from "react";

/** 中国站登录、注册、绑定手机号、重置密码共用的居中卡片（cn-#143）；aside 放标题右侧的次要入口。 */
export function AuthCard({ title, aside, children }: { title: string; aside?: ReactNode; children: ReactNode }) {
  return (
    <div className="vs-card mx-auto max-w-[26rem] space-y-5 p-5 sm:my-6 sm:p-8">
      <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-1">
        <h1 className="text-2xl font-semibold">{title}</h1>
        {aside && <div className="flex items-center gap-1 text-sm text-ink-muted">{aside}</div>}
      </div>
      {children}
    </div>
  );
}
