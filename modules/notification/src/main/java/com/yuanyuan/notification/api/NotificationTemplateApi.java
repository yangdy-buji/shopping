package com.yuanyuan.notification.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 通知模板与事件映射管理（通知与统计 §5“模板与映射管理”；管理后台 #15，变更 iteration-5 #246–#248）。调用方：web-admin
 * （权限 notification:template，与审计同一事务）。
 * <ul>
 *   <li>模板只新增版本：DRAFT → 发布为 ACTIVE（原 ACTIVE 转 RETIRED）；发送日志记 template_version，重投仍用当时的版本；</li>
 *   <li>变量只能用当前 ACTIVE 版本已有的（事件负载写在监听器代码里，后台加不了新变量）；分类不可改（决定营销同意关口）；</li>
 *   <li>营销页脚必须保留退订链接与公司地址（CAN-SPAM）；</li>
 *   <li>映射只能启停与改渠道，不能新增事件（监听器在代码里）；渠道须有该模板的 ACTIVE 版本；合规必发的映射不可停用、不可去掉已有渠道。</li>
 * </ul>
 */
public interface NotificationTemplateApi {

    List<TemplateSummaryView> listTemplates();

    /** @throws com.yuanyuan.common.BizException NOTIFY_TEMPLATE_UNKNOWN */
    TemplateDetailView getTemplate(TemplateKey key);

    /**
     * 保存草稿：没有草稿时新建下一版本，已有则覆盖（expectedDraftUpdatedAt 须等于该草稿的 updatedAt，否则 NOTIFY_TEMPLATE_CONFLICT）。
     */
    TemplateDetailView saveDraft(SaveTemplateDraftCommand cmd);

    /** 发布草稿；expectedDraftUpdatedAt 防止发布别人刚改过、自己没看过的内容。 */
    TemplateDetailView publish(PublishTemplateCommand cmd);

    /** 按传入的主题与正文渲染预览；未给值的变量显示为 [name]。不发送、不留痕。 */
    TemplatePreviewView preview(TemplateKey key, String subject, String body, Map<String, String> variables);

    /**
     * 新建语言版本（变更 iteration-5 #529）：复制 sourceLocale 的 ACTIVE 为新语言的草稿，翻译后发布；变量与必含项以来源语言为准。
     *
     * @throws com.yuanyuan.common.BizException NOTIFY_TEMPLATE_UNKNOWN、NOTIFY_TEMPLATE_INVALID（locale 格式）、NOTIFY_TEMPLATE_CONFLICT（已存在）
     */
    TemplateDetailView createLocale(TemplateKey source, String locale, long operatorId);

    List<EventMappingView> listMappings();

    /** 启停、改渠道；条件更新（NOTIFY_TEMPLATE_CONFLICT）。 */
    EventMappingView updateMapping(UpdateEventMappingCommand cmd);

    record TemplateKey(String templateCode, String channel, String locale) {}

    /**
     * @param activeVersion 当前发送用的版本（没有 ACTIVE 时为空）
     * @param draftVersion 待发布的草稿版本
     */
    record TemplateSummaryView(
            String templateCode,
            String channel,
            String locale,
            String category,
            String subject,
            Integer activeVersion,
            Integer draftVersion,
            Instant updatedAt) {}

    record TemplateVersionView(
            int version, String status, String subject, String body, Long updatedBy, Instant updatedAt) {}

    /** @param variables 可用变量（当前 ACTIVE 版本出现过的），按字母序 */
    record TemplateDetailView(
            String templateCode,
            String channel,
            String locale,
            String category,
            List<String> variables,
            List<String> requiredVariables,
            List<TemplateVersionView> versions) {}

    record TemplatePreviewView(String subject, String body) {}

    record SaveTemplateDraftCommand(
            TemplateKey key, String subject, String body, Instant expectedDraftUpdatedAt, long operatorId) {}

    record PublishTemplateCommand(TemplateKey key, int draftVersion, Instant expectedDraftUpdatedAt, long operatorId) {}

    /**
     * @param required 合规必发：不可停用、不可去掉已有渠道、不可加过滤
     * @param conditionExpr 监听器代码里已实现的判定（说明，只读）
     * @param filterExpr 运营设置的发送前过滤（变更 iteration-5 #528）
     */
    record EventMappingView(
            long id,
            String eventType,
            String recipientRole,
            String templateCode,
            List<String> channels,
            String conditionExpr,
            String filterExpr,
            boolean enabled,
            int version,
            Instant updatedAt,
            boolean required) {}

    /** @param filterExpr 为空串 = 清除过滤；null = 不改（语法见 domain.ConditionExpr，只能引用该模板的变量或 tag:） */
    record UpdateEventMappingCommand(
            long id, boolean enabled, List<String> channels, String filterExpr, int expectedVersion, long operatorId) {
        public UpdateEventMappingCommand(
                long id, boolean enabled, List<String> channels, int expectedVersion, long operatorId) {
            this(id, enabled, channels, null, expectedVersion, operatorId);
        }
    }
}
