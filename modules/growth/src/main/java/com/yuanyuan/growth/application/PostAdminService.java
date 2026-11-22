package com.yuanyuan.growth.application;

import com.yuanyuan.common.PageResult;
import com.yuanyuan.growth.api.PostAdminApi;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * {@link PostAdminApi} 的实现：编辑类委托 {@link PostService}，提交审核、审核通过、驳回与重新排期经动作网关（{@link PostGatewayFlow}，AGW），改排期委托
 * {@link PostReviewService}，出图委托 {@link TemplateRenderer}。
 */
@Service
class PostAdminService implements PostAdminApi {

    private final PostService posts;
    private final PostReviewService review;
    private final PostGatewayFlow gateway;
    private final TemplateRenderer renderer;
    private final GrowthSettings settings;

    PostAdminService(
            PostService posts,
            PostReviewService review,
            PostGatewayFlow gateway,
            TemplateRenderer renderer,
            GrowthSettings settings) {
        this.posts = posts;
        this.review = review;
        this.gateway = gateway;
        this.renderer = renderer;
        this.settings = settings;
    }

    @Override
    public Status status() {
        return new Status(
                settings.enabled(),
                settings.aiCreative(),
                settings.renderConfigured(),
                settings.minStockForPost(),
                settings.scheduleMinGap().toMinutes(),
                settings.warmupDays(),
                settings.bioEnabled(),
                settings.offerPauseEnabled(),
                settings.channelCouponEnabled());
    }

    @Override
    public PostView get(long postId) {
        return posts.get(postId);
    }

    @Override
    public PageResult<PostSummary> list(PostFilter filter) {
        return posts.list(filter);
    }

    @Override
    public PostView editPost(EditPostCommand command) {
        return posts.editPost(command);
    }

    @Override
    public PostView editVariant(EditVariantCommand command) {
        return posts.editVariant(command);
    }

    @Override
    public CheckReport check(long postId) {
        return review.check(postId);
    }

    @Override
    public PostView submitForReview(SubmitCommand command) {
        gateway.submit(command);
        return posts.get(command.postId());
    }

    @Override
    public PostView approve(ReviewCommand command) {
        gateway.approve(command);
        return posts.get(command.postId());
    }

    @Override
    public PostView reject(ReviewCommand command) {
        gateway.reject(command);
        return posts.get(command.postId());
    }

    @Override
    public PostView schedule(ScheduleCommand command) {
        review.schedule(command);
        return posts.get(command.postId());
    }

    @Override
    public PostView resume(ScheduleCommand command) {
        gateway.resume(command);
        return posts.get(command.postId());
    }

    @Override
    public PostView archive(ArchiveCommand command) {
        return posts.archive(command);
    }

    @Override
    public RenderedImage renderImage(RenderCommand command) {
        return renderer.render(command);
    }

    @Override
    public int revertForUnlicensedAssets(List<Long> variantIds, long operatorId) {
        return posts.revertForUnlicensedAssets(variantIds, operatorId);
    }
}
