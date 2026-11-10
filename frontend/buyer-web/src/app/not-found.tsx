import { EmptyState } from "@/components/ui/states";
import { useTranslations } from "next-intl";

export default function NotFound() {
  const t = useTranslations("page.notFound");
  return (
    <EmptyState
      title={t("pageNotFound")}
      description={t("thePageYoureLookingFor")}
      action={{ label: t("goToHomepage"), href: "/" }}
    />
  );
}
