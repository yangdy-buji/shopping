package com.yuanyuan.product.application.catalog;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.CatalogAdminApi.FrontendCategoryAdminNode;
import com.yuanyuan.product.api.CatalogAdminApi.SaveFrontendCategoryCommand;
import com.yuanyuan.product.api.ProductBuyerApi.FrontendCategoryNode;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.domain.catalog.CatalogRules;
import com.yuanyuan.product.infrastructure.catalog.CatalogSqlMapper;
import com.yuanyuan.product.infrastructure.catalog.FrontendCategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.FrontendCategoryRow;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 前台类目：维护、绑定后台叶子类目、后台与买家端的类目树。从 {@link CategoryService} 拆出（2026-11-02 review 跟进 D），
 * 写操作的事务注解随方法一起迁移，事务边界不变。
 */
@Service
public class FrontendCategoryService {

    private final FrontendCategoryMapper frontend;
    private final CategoryService categories;
    private final CatalogSqlMapper sql;
    private final ProductSupport support;

    FrontendCategoryService(
            FrontendCategoryMapper frontend, CategoryService categories, CatalogSqlMapper sql, ProductSupport support) {
        this.frontend = frontend;
        this.categories = categories;
        this.sql = sql;
        this.support = support;
    }

    @Transactional
    public long saveFrontendCategory(SaveFrontendCategoryCommand cmd) {
        ProductSupport.require(
                !ProductSupport.blank(cmd.name()),
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "product.nameRequired"));
        if (cmd.parentId() != 0) {
            frontendCategory(cmd.parentId());
        }
        LocalDateTime now = support.now();
        FrontendCategoryRow f;
        if (cmd.frontendCategoryId() == null) {
            f = new FrontendCategoryRow();
            f.id = support.nextId();
            f.createdAt = now;
        } else {
            f = frontendCategory(cmd.frontendCategoryId());
        }
        f.parentId = cmd.parentId();
        f.name = cmd.name().trim();
        f.icon = cmd.icon();
        f.sort = cmd.sort();
        f.status = cmd.enabled() ? "ENABLED" : "DISABLED";
        f.updatedAt = now;
        if (cmd.frontendCategoryId() == null) {
            frontend.insert(f);
        } else {
            frontend.updateById(f);
        }
        return f.id;
    }

    @Transactional
    public void bindFrontendCategory(long frontendCategoryId, List<Long> leafCategoryIds) {
        frontendCategory(frontendCategoryId);
        Set<Long> ids = new LinkedHashSet<>(leafCategoryIds == null ? List.of() : leafCategoryIds);
        for (Long id : ids) {
            if (!Boolean.TRUE.equals(categories.category(id).isLeaf)) {
                throw new BizException(ProductError.PRODUCT_CATEGORY_NOT_LEAF);
            }
        }
        sql.clearFrontendBindings(frontendCategoryId);
        ids.forEach(id -> sql.bindFrontend(frontendCategoryId, id));
    }

    /** 删除前台类目（变更 iteration-5 #1054）：先删子类目；绑定的后台类目下还有商品的拒绝，须先解除绑定。 */
    @Transactional
    public void deleteFrontendCategory(long id) {
        frontendCategory(id);
        if (frontend.selectCount(new QueryWrapper<FrontendCategoryRow>().eq("parent_id", id)) > 0) {
            throw new BizException(ProductError.PRODUCT_CATEGORY_HAS_CHILDREN);
        }
        if (categories.hasProducts(sql.categoriesOfFrontend(id))) {
            throw new BizException(ProductError.PRODUCT_FRONTEND_CATEGORY_IN_USE);
        }
        sql.clearFrontendBindings(id);
        frontend.deleteById(id);
    }

    private FrontendCategoryRow frontendCategory(long id) {
        FrontendCategoryRow f = frontend.selectById(id);
        if (f == null) {
            throw new BizException(ProductError.PRODUCT_FRONTEND_CATEGORY_NOT_FOUND);
        }
        return f;
    }

    public List<FrontendCategoryAdminNode> getFrontendCategoryTreeForAdmin() {
        Map<Long, List<Long>> bindings = bindings();
        Map<Long, List<FrontendCategoryRow>> byParent = frontendRows(false);
        return adminNodes(0L, byParent, bindings);
    }

    public List<FrontendCategoryNode> getFrontendCategoryTree() {
        Map<Long, List<Long>> bindings = bindings();
        Map<Long, List<FrontendCategoryRow>> byParent = frontendRows(true);
        return buyerNodes(0L, byParent, bindings);
    }

    public List<Long> frontendCategoriesOf(long categoryId) {
        return sql.frontendCategoriesOf(categoryId);
    }

    private Map<Long, List<FrontendCategoryRow>> frontendRows(boolean enabledOnly) {
        return frontend
                .selectList(new QueryWrapper<FrontendCategoryRow>().eq(enabledOnly, "status", "ENABLED"))
                .stream()
                .sorted(Comparator.comparing((FrontendCategoryRow r) -> r.sort).thenComparing(r -> r.id))
                .collect(Collectors.groupingBy(r -> r.parentId));
    }

    private Map<Long, List<Long>> bindings() {
        Map<Long, List<Long>> out = new HashMap<>();
        for (Map<String, Object> m : sql.allFrontendBindings()) {
            out.computeIfAbsent(((Number) m.get("fc")).longValue(), k -> new ArrayList<>())
                    .add(((Number) m.get("c")).longValue());
        }
        return out;
    }

    private List<FrontendCategoryAdminNode> adminNodes(
            long parent, Map<Long, List<FrontendCategoryRow>> byParent, Map<Long, List<Long>> b) {
        return byParent.getOrDefault(parent, List.of()).stream()
                .map(r -> new FrontendCategoryAdminNode(
                        r.id,
                        r.parentId,
                        r.name,
                        r.icon,
                        r.sort,
                        r.status,
                        b.getOrDefault(r.id, List.of()),
                        adminNodes(r.id, byParent, b)))
                .toList();
    }

    private List<FrontendCategoryNode> buyerNodes(
            long parent, Map<Long, List<FrontendCategoryRow>> byParent, Map<Long, List<Long>> b) {
        return byParent.getOrDefault(parent, List.of()).stream()
                .map(r -> new FrontendCategoryNode(
                        r.id,
                        r.name,
                        r.icon,
                        r.sort,
                        b.getOrDefault(r.id, List.of()),
                        buyerNodes(r.id, byParent, b),
                        CatalogRules.slug(r.name, "c")))
                .toList();
    }
}
