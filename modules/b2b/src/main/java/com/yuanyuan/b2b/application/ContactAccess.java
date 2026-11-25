package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy;
import com.yuanyuan.b2b.infrastructure.CompanyRepository;
import com.yuanyuan.b2b.infrastructure.CompanyRepository.OwnerRow;
import com.yuanyuan.common.BizException;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 采购商公司与联系人的可见范围、能不能改：只在这里判，展示与执行共用。
 * 看得到 = 主管，或涉及的商机有自己负责的或未分派的（与 {@link OpportunityActionPolicy#visible} 同口径）；
 * 能改 = 主管，或有自己负责的未关闭商机、且没有别人负责的未关闭或已成交商机——手工建一条询盘就能挂到已有联系人名下，不能凭它改同事的客户。
 *
 * <p>当前读的加锁顺序：公司 → 联系人（按 id）→ 商机（按 id）→ 询盘。
 */
@Component("b2bContactAccess")
class ContactAccess {

    private final CompanyRepository repo;

    ContactAccess(CompanyRepository repo) {
        this.repo = repo;
    }

    boolean companyEditable(long companyId, B2bViewer viewer) {
        return viewer.lead() || editable(repo.ownersOfCompany(companyId), viewer);
    }

    boolean contactEditable(long contactId, B2bViewer viewer) {
        return viewer.lead() || editable(repo.ownersOfContact(contactId), viewer);
    }

    /** 普通读；加锁之前先挡一道。 */
    void requireCompany(long companyId, B2bViewer viewer) {
        if (!viewer.lead()) {
            require(repo.ownersOfCompany(companyId), viewer);
        }
    }

    /** 当前读：调用方已锁公司、{@link CompanyRepository#lockContactsOfCompany 公司的联系人}。读到之后又多了的 B2B_CONFLICT。 */
    void requireCompanyLocked(long companyId, Set<Long> lockedContacts, B2bViewer viewer) {
        if (!viewer.lead()) {
            require(
                    repo.ownersOfCompanyLocking(companyId, lockedContacts).orElseThrow(ContactAccess::conflict),
                    viewer);
        }
    }

    void requireContact(long contactId, B2bViewer viewer) {
        if (!viewer.lead()) {
            require(repo.ownersOfContact(contactId), viewer);
        }
    }

    /** 当前读：调用方已锁联系人。 */
    void requireContactLocked(long contactId, B2bViewer viewer) {
        if (!viewer.lead()) {
            require(repo.ownersOfContactLocking(contactId).orElseThrow(ContactAccess::conflict), viewer);
        }
    }

    /** 能不能处理一条询盘的差异：展示与执行共用。 */
    static boolean adoptable(Long ownerId, boolean contactEditable, B2bViewer viewer) {
        return contactEditable && (viewer.lead() || (ownerId != null && ownerId == viewer.staffId()));
    }

    private static BizException conflict() {
        return new BizException(B2bError.B2B_CONFLICT);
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
        boolean mine =
                owners.stream().anyMatch(o -> mine(o, viewer) && !status(o).closed());
        // 成交的客户仍是那位同事的
        boolean others = owners.stream()
                .anyMatch(o -> o.ownerId() != null
                        && !mine(o, viewer)
                        && (!status(o).closed() || status(o) == OpportunityStatus.WON));
        return mine && !others;
    }

    private static boolean mine(OwnerRow o, B2bViewer viewer) {
        return o.ownerId() != null && o.ownerId() == viewer.staffId();
    }

    private static OpportunityStatus status(OwnerRow o) {
        return OpportunityStatus.valueOf(o.status());
    }
}
