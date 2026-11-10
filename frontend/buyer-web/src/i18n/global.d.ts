import type messages from "../../messages/en-US.json";
import type { Locale } from "./config";

/** next-intl 类型增强：t("key") 的 key 按 en-US.json 做编译期检查（引用不存在的 key 时 typecheck 失败）。 */
declare module "next-intl" {
  interface AppConfig {
    Locale: Locale;
    Messages: typeof messages;
  }
}
