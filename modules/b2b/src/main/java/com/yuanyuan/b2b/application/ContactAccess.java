package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy;
import com.yuanyuan.b2b.infrastructure.CompanyRepository;
import com.yuanyuan.b2b.infrastructure.CompanyRepository.OwnerRow;
import com.yuanyuan.common.BizException;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 采购商公司与联系人的可见范围、能不能改：只在这里判，展示与执行共用。
 * 看得到 = 主管，或涉及的商机有自己负责的或未分派的（与 {@link OpportunityActionPolicy#visible} 同口径）；
 * 能改 = 主管，或有自己负责的、且没有别人负责的未关闭商机——手工建一条询盘就能挂到已有联系人名下，不能凭它改同事正在跟的客户。
 */
@Component("b2bContactAccess")
class ContactAccess {

    private final CompanyRepository repo;

    ContactAccess(CompanyRepository repo) {
        this.repo = repo;
    }

    boolean companyEditable(long companyId, B2bViewer viewer) {
        return viewer.lead() || editable(repo.ownersOfCompany(companyId, false), viewer);
    }

    boolean contactEditable(long contactId, B2bViewer viewer) {
        return viewer.lead() || editable(repo.ownersOfContact(contactId, false), viewer);
    }

    /** @param locking 当前读（调用方已锁公司） */
    void requireCompany(long companyId, B2bViewer viewer, boolean locking) {
        if (!viewer.lead()) {
            require(repo.ownersOfCompany(companyId, locking), viewer);
        }
    }

    /** @param locking 当前读（调用方已锁联系人） */
    void requireContact(long contactId, B2bViewer viewer, boolean locking) {
        if (!viewer.lead()) {
            require(repo.ownersOfContact(contactId, locking), viewer);
        }
    }

    private static void require(List<OwnerRow> owners, B2bViewer viewer) {
        if (owners.stream()
                .noneMatch(o -> OpportunityActionPolicy.visible(
                        OpportunityActionPolicy.ownership(o.ownerId(), viewer.staffId()), false))) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        if (!editable(owners, viewer)) {
            throw new BizException(B2bError.B2B_ACTION_NOT_ALLOWED);
        }
    }

    private static boolean editable(List<OwnerRow> owners, B2bViewer viewer) {
        boolean mine = owners.stream().anyMatch(o -> o.ownerId() != null && o.ownerId() == viewer.staffId());
        boolean others = owners.stream()
                .anyMatch(o -> o.ownerId() != null
                        && o.ownerId() != viewer.staffId()
                        && !OpportunityStatus.valueOf(o.status()).closed());
        return mine && !others;
    }
}
