package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.crypto.SignedTokens;
import com.yuanyuan.user.api.StepUpApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.domain.EmailAddresses;
import com.yuanyuan.user.domain.PhoneNumbers;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;

/** StepUpApi 实现：查看数字凭证前的邮箱验证码二次验证（迭代 5 切片 5A，变更 iteration-5 #11）。 */
@Service
class StepUpService implements StepUpApi {

    static final String PURPOSE = "VIEW_CREDENTIAL";
    static final Duration TOKEN_TTL = Duration.ofMinutes(10);

    private final UserMapper users;
    private final OtpService otp;
    private final SecurityKeys keys;
    private final Clock clock;

    StepUpService(UserMapper users, OtpService otp, SecurityKeys keys, Clock clock) {
        this.users = users;
        this.otp = otp;
        this.keys = keys;
        this.clock = clock;
    }

    @Override
    public StartView start(long userId, String ip, String deviceId) {
        UserRow u = activeUser(userId);
        if (u.email == null) {
            // 只有手机号的账号（中国站 cn-#27）：验证码发短信，返回掩码手机号
            long challengeId = otp.sendSms(u.phone, PURPOSE, ip, deviceId, u.id, null);
            return new StartView(
                    String.valueOf(challengeId), PhoneNumbers.mask(u.phone), (int) OtpService.COOLDOWN.toSeconds());
        }
        long challengeId = otp.send(u.email, PURPOSE, ip, deviceId, u.id);
        return new StartView(
                String.valueOf(challengeId), EmailAddresses.mask(u.email), (int) OtpService.COOLDOWN.toSeconds());
    }

    @Override
    public TokenView verify(long userId, long challengeId, String code) {
        UserRow u = activeUser(userId);
        if (u.email == null) {
            otp.verifySms(challengeId, u.phone, PURPOSE, code);
        } else {
            otp.verify(challengeId, u.email, PURPOSE, code);
        }
        Instant exp = clock.instant().plus(TOKEN_TTL);
        return new TokenView(
                SignedTokens.issue(keys.hmacKey(), VIEW_CREDENTIAL_PURPOSE, String.valueOf(userId), exp), exp);
    }

    private UserRow activeUser(long userId) {
        UserRow u = users.selectById(userId);
        if (u == null || (u.email == null && u.phone == null) || !BuyerStatus.NORMAL.is(u.status)) {
            throw new BizException(UserError.AUTH_ACCOUNT_UNAVAILABLE);
        }
        return u;
    }
}
