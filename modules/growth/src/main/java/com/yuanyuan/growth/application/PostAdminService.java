package com.yuanyuan.growth.application;

import com.yuanyuan.common.PageResult;
import com.yuanyuan.growth.api.PostAdminApi;
import java.util.List;
import org.springframework.stereotype.Service;

/** {@link PostAdminApi} 的实现：编辑类委托 {@link PostService}，审核与排期委托 {@link PostReviewService}，出图委托 {@link TemplateRenderer}。 */
@Service
class PostAdminService implements PostAdminApi {

    private final PostService posts;
    private final PostReviewService review;
    private final TemplateRenderer renderer;
    private final GrowthSettings settings;

    PostAdminService(PostService posts, PostReviewService review, TemplateRenderer renderer, GrowthSettings settings) {
        this.posts = posts;
        this.review = review;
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
        review.submit(command);
        return posts.get(command.postId());
    }

    @Override
    public PostView approve(ReviewCommand command) {
        review.approve(command);
        return posts.get(command.postId());
    }

    @Override
    public PostView reject(ReviewCommand command) {
        review.reject(command);
        return posts.get(command.postId());
    }

    @Override
    public PostView schedule(ScheduleCommand command) {
        review.schedule(command);
        return posts.get(command.postId());
    }

    @Override
    public PostView resume(ScheduleCommand command) {
        review.resume(command);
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
