package com.yuanyuan.user.api;

import com.yuanyuan.common.pii.PiiMasker;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 服务端调用 Passport（变更 5-#785，规格 §6.7、§8）：权限目录登记、成员查询（对账与反查）、外部 ID 回写、迁移导入与激活邮件。
 * 令牌用 client_credentials 取得并缓存；字段名与 Passport 的服务接口一致（线上契约）。
 *
 * <p>调用失败（网络、超时、非 2xx）抛 {@link PassportCallException}。异常信息与日志不含令牌和 client_secret。
 */
public interface PassportApi {

    /**
     * 把权限目录（{@link Permissions} 与预设角色）登记到 Passport。同一 version 重复登记 Passport 不做任何改动。
     * PASSPORT 模式下不登记 {@code system:account}、{@code system:role}（账号与角色改在 Passport 管理）。
     */
    void registerCatalog(String version);

    /**
     * 查询本应用成员（对账用 updatedSince，反查用 permission / status）。参数为 null 表示不按该条件过滤。
     *
     * @param page 从 0 开始
     * @param size 每页条数，不超过 500
     */
    Page<PassportMember> members(Instant updatedSince, String permission, String status, int page, int size);

    /**
     * 查一个成员（scope {@code rbac.read}，{@code GET apps/{appKey}/members/{sub}}）：安全事件到达时按此重新取成员状态，不信任事件
     * 载荷里的状态（重试的旧事件不会覆盖较新的状态）。不是本应用成员时 Passport 返回 404 {@code member_not_found}，此处为空。
     */
    java.util.Optional<PassportMember> member(String sub);

    /** 回写成员的外部 ID（本地员工 ID）。同一应用内唯一，冲突时 Passport 返回 409 {@code external_id_taken}。 */
    void putExternalId(String sub, long localId);

    /**
     * 迁移导入（scope {@code rbac.import}）。正式导入有未决的同邮箱冲突或无效账号时，Passport 返回 409 {@code import_undecided}，
     * 抛出的 {@link PassportCallException#report()} 带回报告。
     */
    ImportReport importStaff(ImportRequest req, boolean dryRun);

    /** 给密码不可用的成员发激活邮件（scope {@code rbac.import}）；不需要时 Passport 返回 409 {@code activation_not_needed}。 */
    void sendActivation(String sub);

    /** 日志与 toString 中的邮箱一律掩码（common 的 {@link PiiMasker}）；null 原样。 */
    private static String maskedEmail(String email) {
        return email == null ? null : PiiMasker.maskEmail(email);
    }

    /** 一页结果。 */
    record Page<T>(List<T> items, int page, int size, long total) {
        public Page {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    /** Passport 成员：status 为 ACTIVE / SUSPENDED 等；roles 为预设或自建角色键；externalId 为本地员工 ID（未关联时为 null）。 */
    record PassportMember(
            String sub,
            String username,
            String email,
            String name,
            boolean accountEnabled,
            String status,
            String externalId,
            List<String> roles,
            Instant updatedAt) {
        @Override
        public String toString() {
            return "PassportMember[sub=" + sub + ", email=" + maskedEmail(email) + ", accountEnabled="
                    + accountEnabled + ", status=" + status + ", externalId=" + externalId + ", roles=" + roles
                    + ", updatedAt=" + updatedAt + "]";
        }
    }

    // ---------------------------------------------------------------- 迁移导入（Passport 计划 Task 11）

    /** 本地角色与其生产权限。 */
    record ImportRole(Long localId, String name, List<String> permissions) {}

    /**
     * 本地账号。passwordHash 为 Argon2 原串，totpSecret 为解密后的 Base32 密钥：只在内存中组装、直接发送，
     * {@link #toString()} 不输出这两项。permissions 为本地算出的权限并集。
     */
    record ImportAccount(
            String externalId,
            String email,
            String name,
            Boolean active,
            Boolean mustChangePassword,
            String passwordHash,
            String totpSecret,
            List<Long> roleLocalIds,
            List<String> permissions) {
        @Override
        public String toString() {
            return "ImportAccount[externalId=" + externalId + ", active=" + active + ", roleLocalIds=" + roleLocalIds
                    + "]";
        }
    }

    /** 同邮箱冲突的人工决定：action 为 {@code link}（关联到 username）、{@code skip} 或 {@code rename}（新用户名 username）。 */
    record Decision(String email, String action, String username) {
        @Override
        public String toString() {
            return "Decision[email=" + maskedEmail(email) + ", action=" + action + "]";
        }
    }

    /** presetIds：本地角色 id（字符串）→ Passport 预设角色键。 */
    record ImportRequest(
            List<ImportRole> roles,
            Map<String, String> presetIds,
            List<ImportAccount> accounts,
            List<Decision> decisions) {}

    record AccountRef(String externalId, String email, String username) {
        @Override
        public String toString() {
            return "AccountRef[externalId=" + externalId + ", email=" + maskedEmail(email) + "]";
        }
    }

    /**
     * 同邮箱冲突。existingAdmin：冲突账号是 Passport 全局管理员（关联前须人工确认）；decision：已有有效决定时为
     * {@code link} / {@code skip}，否则为 null。
     */
    record Collision(String email, String existingUsername, boolean existingAdmin, String decision) {
        @Override
        public String toString() {
            return "Collision[email=" + maskedEmail(email) + ", existingAdmin=" + existingAdmin + ", decision="
                    + decision + "]";
        }
    }

    /** presetIds 中无法映射的条目（reason 如 {@code unknown_preset_role}），会阻止正式导入。 */
    record PresetProblem(Long localId, String key, String reason) {}

    /** reason 如 {@code unknown_role}、{@code bad_password_hash}。 */
    record Invalid(String email, String reason) {
        @Override
        public String toString() {
            return "Invalid[email=" + maskedEmail(email) + ", reason=" + reason + "]";
        }
    }

    record PresetDiff(String key, List<String> onlyInProduction, List<String> onlyInCode) {}

    record RoleMapping(Long localId, String roleKey, boolean preset) {}

    /** action：created、linked、updated 或 skipped（此时 sub 为 null）。 */
    record ResultRow(String externalId, String sub, String action) {}

    /** 密码不可用、需要发激活邮件的账号；dry run 中尚未建号的 sub 为 null。 */
    record Activation(String externalId, String email, String sub) {
        @Override
        public String toString() {
            return "Activation[externalId=" + externalId + ", email=" + maskedEmail(email) + ", sub=" + sub + "]";
        }
    }

    record ImportReport(
            List<AccountRef> wouldCreate,
            List<AccountRef> wouldLink,
            List<AccountRef> wouldUpdate,
            List<String> skipped,
            List<Collision> collisions,
            List<Invalid> invalid,
            List<String> undecided,
            List<PresetDiff> presetDiffs,
            List<RoleMapping> roleMapping,
            List<ResultRow> result,
            List<Activation> needsActivation,
            List<PresetProblem> presetProblems) {}

    /**
     * 调用 Passport 失败。status 为 HTTP 状态（网络错误或超时为 0；响应体无法解析时为该响应的状态，error {@code invalid_response}）；error 为 Passport 返回的错误码
     * （如 insufficient_scope、client_not_bound、rbac_disabled、reserved_code），取不到时为 {@code unavailable} 或 {@code http_<状态>}。
     */
    final class PassportCallException extends RuntimeException {
        private final int status;
        private final String error;
        private final transient ImportReport report;

        public PassportCallException(int status, String error, ImportReport report, Throwable cause) {
            super("passport call failed: status=" + status + " error=" + error, cause);
            this.status = status;
            this.error = error;
            this.report = report;
        }

        public int status() {
            return status;
        }

        public String error() {
            return error;
        }

        /** 仅导入被拒（409 import_undecided）时有值。 */
        public ImportReport report() {
            return report;
        }
    }
}
