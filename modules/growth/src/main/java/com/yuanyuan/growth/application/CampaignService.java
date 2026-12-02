package com.yuanyuan.growth.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.growth.api.CampaignApi;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.domain.CampaignCodes;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.CampaignRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** 活动（平台 SPI 计划 G2；编码即 utm_campaign，建后不能改）。 */
@Service
class CampaignService implements CampaignApi {

    static final Set<String> STATUSES = Set.of("ACTIVE", "ENDED");

    private final GrowthRepository repo;
    private final GrowthSettings settings;
    private final IdGenerator ids;
    private final Clock clock;

    CampaignService(GrowthRepository repo, GrowthSettings settings, IdGenerator ids, Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public List<CampaignView> list() {
        return repo.listCampaigns().stream().map(CampaignService::view).toList();
    }

    @Override
    public CampaignView get(long campaignId) {
        return view(
                repo.findCampaign(campaignId).orElseThrow(() -> new BizException(GrowthError.GRW_CAMPAIGN_NOT_FOUND)));
    }

    @Override
    public CampaignView create(SaveCampaignCommand cmd) {
        settings.requireEnabled();
        String code = CampaignCodes.normalize(cmd.code());
        if (code == null) {
            throw new BizException(GrowthError.GRW_CAMPAIGN_CODE_INVALID);
        }
        if (repo.campaignCodeExists(code)) {
            throw new BizException(GrowthError.GRW_CAMPAIGN_CODE_TAKEN);
        }
        validate(cmd);
        long id = ids.nextId();
        try {
            repo.insertCampaign(
                    id,
                    code,
                    cmd.name().strip(),
                    PostViews.utc(cmd.startAt()),
                    PostViews.utc(cmd.endAt()),
                    cmd.couponRuleId(),
                    cmd.budget() == null ? null : cmd.budget().amount(),
                    cmd.budget() == null ? null : cmd.budget().currency().getCurrencyCode(),
                    status(cmd.status()),
                    cmd.operatorId(),
                    now());
        } catch (DuplicateKeyException e) {
            throw new BizException(GrowthError.GRW_CAMPAIGN_CODE_TAKEN);
        }
        return get(id);
    }

    @Override
    public CampaignView update(long campaignId, int expectedVersion, SaveCampaignCommand cmd) {
        settings.requireEnabled();
        CampaignRow c =
                repo.findCampaign(campaignId).orElseThrow(() -> new BizException(GrowthError.GRW_CAMPAIGN_NOT_FOUND));
        if (cmd.code() != null && !cmd.code().isBlank() && !c.code().equals(CampaignCodes.normalize(cmd.code()))) {
            throw new BizException(GrowthError.GRW_CAMPAIGN_CODE_INVALID);
        }
        validate(cmd);
        int n = repo.updateCampaign(
                campaignId,
                expectedVersion,
                cmd.name().strip(),
                PostViews.utc(cmd.startAt()),
                PostViews.utc(cmd.endAt()),
                cmd.couponRuleId(),
                cmd.budget() == null ? null : cmd.budget().amount(),
                cmd.budget() == null ? null : cmd.budget().currency().getCurrencyCode(),
                status(cmd.status()),
                now());
        if (n == 0) {
            throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
        }
        return get(campaignId);
    }

    private static void validate(SaveCampaignCommand cmd) {
        if (cmd.name() == null || cmd.name().isBlank() || cmd.name().strip().length() > 128) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        if (cmd.startAt() != null && cmd.endAt() != null && cmd.endAt().isBefore(cmd.startAt())) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        if (cmd.budget() != null && cmd.budget().amount().signum() < 0) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
    }

    private static String status(String raw) {
        String s = raw == null ? "ACTIVE" : raw.strip().toUpperCase();
        if (!STATUSES.contains(s)) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return s;
    }

    private static CampaignView view(CampaignRow c) {
        Money budget = c.budget() == null
                ? null
                : Money.of(
                        c.budget(),
                        Currency.getInstance(c.currency() == null ? SiteContext.currencyCode() : c.currency()));
        return new CampaignView(
                c.id(),
                c.code(),
                c.name(),
                PostViews.instant(c.startAt()),
                PostViews.instant(c.endAt()),
                c.couponRuleId(),
                budget,
                c.status(),
                c.version(),
                PostViews.instant(c.createdAt()),
                PostViews.instant(c.updatedAt()));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
