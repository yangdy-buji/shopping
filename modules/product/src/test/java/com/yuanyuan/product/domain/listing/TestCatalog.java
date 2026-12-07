package com.yuanyuan.product.domain.listing;

import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 单测用的内存类目、产品库与图片检查。 */
class TestCatalog implements ValidationLookups {

    static final Category KEYBOARDS = new Category(
            1203,
            "Keyboards",
            "Electronics > Computer Accessories > Keyboards",
            true,
            true,
            null,
            Set.of("BATTERIES"),
            false,
            List.of(
                    new Attribute(
                            "color", "Color", "VARIANT", "SINGLE", null, false, List.of("Black", "White", "Blue")),
                    new Attribute(
                            "connectivity",
                            "Connectivity",
                            "NORMAL",
                            "MULTI",
                            null,
                            true,
                            List.of("Bluetooth", "USB-C", "2.4 GHz")),
                    new Attribute(
                            "switch_type",
                            "Switch Type",
                            "KEY",
                            "SINGLE",
                            null,
                            true,
                            List.of("Tactile", "Linear", "Clicky")),
                    new Attribute(
                            "layout", "Layout", "NORMAL", "SINGLE", null, false, List.of("Full-size", "TKL", "60%")),
                    new Attribute("battery_life", "Battery Life", "NORMAL", "NUMBER", "hours", false, List.of()),
                    new Attribute("cable", "Cable", "NORMAL", "TEXT", null, false, List.of())));
    static final Category ACCESSORIES = new Category(
            12,
            "Computer Accessories",
            "Electronics > Computer Accessories",
            false,
            true,
            null,
            Set.of(),
            false,
            List.of());
    static final Category SNACKS =
            new Category(3001, "Snacks", "Grocery > Snacks", true, true, "FOOD", Set.of(), true, List.of());
    static final Category TOYS = new Category(
            4001,
            "Building Toys",
            "Toys > Building Toys",
            true,
            true,
            null,
            Set.of("CHILDREN", "PROP65", "HAZMAT"),
            false,
            List.of());
    static final Category TOWELS =
            new Category(5001, "Paper Towels", "Household > Paper Towels", true, true, null, Set.of(), true, List.of());
    static final Category DISABLED = new Category(99, "Old", "Old", true, false, null, Set.of(), false, List.of());

    final Map<Long, Category> categories = new HashMap<>();
    final Map<String, ListingCatalog.GtinMapping> gtins = new HashMap<>();
    final Map<String, ListingCatalog.SkuOwner> offers = new HashMap<>();
    final Map<String, String> skuRefs = new HashMap<>();
    final Map<String, ImageCheck> images = new HashMap<>();
    /** inspectImage 被调用的次数（每次相当于一次外部抓取）。 */
    int inspected;

    final ListingSpecGenerator specs = new ListingSpecGenerator();

    TestCatalog() {
        for (Category c : List.of(KEYBOARDS, ACCESSORIES, SNACKS, TOYS, TOWELS, DISABLED)) {
            categories.put(c.id(), c);
        }
    }

    @Override
    public Optional<Category> category(long categoryId) {
        return Optional.ofNullable(categories.get(categoryId));
    }

    @Override
    public String currentSpecEtag(Category category) {
        return specs.etag(category);
    }

    @Override
    public Optional<ListingCatalog.GtinMapping> productByGtin(String gtin14) {
        return Optional.ofNullable(gtins.get(gtin14));
    }

    @Override
    public Optional<ListingCatalog.SkuOwner> offerBySellerSku(String sellerSku) {
        return Optional.ofNullable(offers.get(sellerSku));
    }

    @Override
    public Optional<String> externalRefOfSku(String sellerSku) {
        return Optional.ofNullable(skuRefs.get(sellerSku));
    }

    @Override
    public boolean serviceOfferUsable(long serviceOfferId) {
        return serviceOfferId == 88L;
    }

    @Override
    public boolean warrantyTermsUsable(long warrantyTermsId) {
        return warrantyTermsId == 31;
    }

    @Override
    public ImageCheck inspectImage(ListingDocument.Image image) {
        inspected++;
        if (image.uploadId() != null) {
            return ImageCheck.failed("uploadId not found");
        }
        return images.getOrDefault(image.url(), ImageCheck.ok(1600, 1600, 1.0));
    }
}
