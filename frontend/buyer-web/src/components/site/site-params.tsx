"use client";

import { createContext, useContext, type ReactNode } from "react";
import { DEFAULT_SITE_PARAMS, type SiteParams } from "@/lib/site";

const SiteParamsContext = createContext<SiteParams>(DEFAULT_SITE_PARAMS);

/** 站点参数（币种、语言、业务日时区、国家；中国站 cn-#26）下发给客户端组件：根布局用运行时站点设置包住全站。 */
export function SiteParamsProvider({
  value,
  children,
}: {
  value: SiteParams;
  children: ReactNode;
}) {
  return (
    <SiteParamsContext.Provider value={value}>
      {children}
    </SiteParamsContext.Provider>
  );
}

/** 没有包 Provider（组件测试）时为美国站缺省值。 */
export function useSiteParams(): SiteParams {
  return useContext(SiteParamsContext);
}

/** 站点国家（US / CN）：决定地址表单的字段与格式。 */
export function useSiteCountry(): string {
  return useSiteParams().country;
}
