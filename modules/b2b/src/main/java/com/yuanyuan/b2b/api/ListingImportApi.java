package com.yuanyuan.b2b.api;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 站点现有商品的一次性导入（设计 22-B2B 贸易站 §4.4）：输入是站点仓库 {@code PRODUCT_CATALOG.json} 的字段（驼峰命名）加上图片的对象键，
 * 写的是草稿内容，不发布；可重跑：参考编号对应的商品内容没变就不动，已被后台人工改过的默认不覆盖。每个商品、类目、文章各自一个事务，
 * 一个出错只进待补清单、不影响其他。只读站点的展示字段：价格、库存、供应商、货源链接即使出现在输入里也不会被读取。
 */
public interface ListingImportApi {

    /** @param request 站点目录；{@link ImportOptions#dryRun()} 时不写任何数据（也不新建后台类目），只按同样的判定统计 */
    ImportReport importCatalog(ImportRequest request, ImportOptions options, long operatorId);

    /** 已经导入过的图片：sha256 → 对象键（只返回记录里有的）。图片内容没变就不用重传。 */
    Map<String, String> knownImages(Collection<String> sha256s);

    /** @param overwriteManual 后台已人工改过的内容也覆盖（默认不覆盖，进待补清单） */
    record ImportOptions(boolean dryRun, boolean overwriteManual) {}

    /** @param tradeInfo 为空则不导入知识库 */
    record ImportRequest(List<ImportCategory> categories, List<ImportProduct> products, ImportTradeInfo tradeInfo) {}

    /**
     * @param id 站点类目 id（作展示类目 slug）；items 为该类目下的站点商品 id，顺序即排序
     * @param cover 站点页面上该类目现在用的图（已上传）；为空则取该类目第一个商品的首图。coverAlt 是它的替代文本，缺省用类目名
     */
    record ImportCategory(
            String id,
            int sort,
            String labelEn,
            String labelZh,
            String introEn,
            String introZh,
            List<String> items,
            ImportImage cover,
            String coverAltEn,
            String coverAltZh) {}

    /** @param key 已上传的对象键（公开前缀下）；sha256 为图片内容哈希 */
    record ImportImage(String sha256, String key) {}

    /**
     * 站点商品。page 去掉 product- 与 .html 即 slug；ref 即参考编号；specsEn / specsZh 每行是 [名称, 取值]；images 按展示顺序，首张为首图。
     */
    record ImportProduct(
            String id,
            String page,
            String image,
            String ref,
            String titleEn,
            String titleZh,
            String shortEn,
            String shortZh,
            String badgeEn,
            String badgeZh,
            List<String> tagsEn,
            List<String> tagsZh,
            String descEn,
            String descZh,
            List<String> highlightsEn,
            List<String> highlightsZh,
            String customEn,
            String customZh,
            String useEn,
            String useZh,
            List<List<String>> specsEn,
            List<List<String>> specsZh,
            List<String> customOptsEn,
            List<String> customOptsZh,
            List<ImportImage> images) {}

    /** 贸易说明；faqEn / faqZh 每项是 [问, 答]。 */
    record ImportTradeInfo(
            String noteEn,
            String noteZh,
            List<String> packEn,
            List<String> packZh,
            List<String> termsEn,
            List<String> termsZh,
            List<String> flowEn,
            List<String> flowZh,
            List<List<String>> faqEn,
            List<List<String>> faqZh) {}

    /** 一部分（类目或知识库）的统计。 */
    record ImportCounts(int created, int updated, int unchanged) {}

    /**
     * @param created 新建的商品数，updated 更新的，unchanged 没变的（含认领的：库里已有且与导入内容相同）
     * @param todos 没导入或需要人补的事项，按处理顺序
     * @param categories 展示类目的统计，kb 知识库文章的统计
     */
    record ImportReport(
            int created,
            int updated,
            int unchanged,
            List<ImportTodo> todos,
            ImportCounts categories,
            ImportCounts kb) {}

    /**
     * @param refNo 商品参考编号、类目 slug 或知识库文章编码
     * @param field 出问题的部分：specs、content、images、slug、category、backendCategory、manual、kb 等
     * @param code 稳定的事项编码（资源 key 为 {@code B2B_IMPORT_TODO.<code>}，中英文文案在 common-core 的 i18n 资源里，由后台接口按请求语言解析）
     * @param args 文案参数（按 {0}、{1}… 顺序）
     */
    record ImportTodo(String refNo, String field, String code, List<String> args) {

        public ImportTodo {
            args = args == null ? List.of() : List.copyOf(args);
        }
    }
}
