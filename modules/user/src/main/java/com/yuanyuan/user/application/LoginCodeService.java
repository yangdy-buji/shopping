package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.user.api.AuthApi.SendOtpResult;
import com.yuanyuan.user.api.LoginCodeApi;
import com.yuanyuan.user.domain.EmailAddresses;
import org.springframework.stereotype.Service;

@Service
class LoginCodeService implements LoginCodeApi {

    /** 与买家登录分开：买家登录的验证码不能拿来登录商家后台，反过来也不行。 */
    static final String PURPOSE_SELLER = "SELLER_LOGIN";

    private final OtpService otp;

    LoginCodeService(OtpService otp) {
        this.otp = otp;
    }

    @Override
    public SendOtpResult sendSellerCode(String email, String ip, String challengeToken, boolean registered) {
        long id = otp.sendQuietly(normalize(email), PURPOSE_SELLER, ip, challengeToken, registered);
        return new SendOtpResult(id, (int) OtpService.COOLDOWN.toSeconds());
    }

    @Override
    public String verifySellerCode(long challengeId, String email, String code) {
        String normalized = normalize(email);
        otp.verify(challengeId, normalized, PURPOSE_SELLER, code);
        return normalized;
    }

    private static String normalize(String email) {
        if (!EmailAddresses.isValid(email)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "user.email"));
        }
        return EmailAddresses.normalize(email);
    }
}
