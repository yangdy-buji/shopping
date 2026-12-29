import { useTranslations } from "next-intl";
import type { ProductOffer } from "@/lib/product";

type Seller = NonNullable<ProductOffer["seller"]>;

/**
 * 第三方商家的公示信息与举报入口（变更 iteration-5 #1069）：美国站按 INFORM Consumers Act 展示，中国站公示经营主体。
 * 自营商品没有 seller，不显示。
 */
export function SellerInfoCard({ seller, offerId, servicePhone, className, titleClassName }: { seller: Seller; offerId?: string; servicePhone?: string; className?: string; titleClassName?: string }) {
  const t = useTranslations("product.sellerInfo");
  const rows: [string, React.ReactNode][] = [
    [t("legalName"), seller.legalName],
    [t("registrationNo"), seller.registrationNo],
    [
      t("license"),
      seller.licenseUrl && (
        <a className="font-semibold text-brand-600 underline" href={seller.licenseUrl} target="_blank" rel="noopener noreferrer">{t("viewLicense")}</a>
      ),
    ],
    [
      t("address"),
      seller.address && (
        <>
          {seller.address}
          {seller.homeAddress && <span className="block text-xs text-ink-muted">{t("homeAddress")}</span>}
        </>
      ),
    ],
    [t("phone"), seller.phone && <a className="hover:underline" href={tel(seller.phone)}>{seller.phone}</a>],
    [t("email"), seller.email && <a className="hover:underline" href={`mailto:${seller.email}`}>{seller.email}</a>],
  ];
  return (
    <section aria-labelledby="seller-h" className={className} data-testid="seller-info">
      <h2 id="seller-h" className={titleClassName}>{t("title")}</h2>
      <p className="font-semibold">{seller.shopName}</p>
      <dl className="grid grid-cols-[auto_1fr] gap-x-6 gap-y-2 text-sm">
        {rows
          .filter(([, v]) => v)
          .map(([label, v]) => (
            <div key={label} className="contents">
              <dt className="text-ink-muted">{label}</dt>
              <dd className="min-w-0 break-words">{v}</dd>
            </div>
          ))}
      </dl>
      <p className="text-sm">
        {t("report")}{" "}
        <a className="font-semibold text-brand-600 underline" href={offerId ? `/report?offerId=${encodeURIComponent(offerId)}` : "/report"}>{t("reportOnline")}</a>
        {servicePhone && (
          <>
            {" "}
            <a className="font-semibold text-brand-600 underline" href={tel(servicePhone)} data-testid="seller-report-phone">{t("reportPhone", { phone: servicePhone })}</a>
          </>
        )}
      </p>
    </section>
  );
}

function tel(phone: string) {
  return `tel:${phone.replace(/[^0-9+]/g, "")}`;
}
