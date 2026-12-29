package com.yuanyuan.user.application;

import com.webauthn4j.WebAuthnManager;
import com.webauthn4j.converter.AttestedCredentialDataConverter;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.credential.CredentialRecordImpl;
import com.webauthn4j.data.AuthenticationData;
import com.webauthn4j.data.AuthenticationParameters;
import com.webauthn4j.data.AuthenticationRequest;
import com.webauthn4j.data.PublicKeyCredentialParameters;
import com.webauthn4j.data.PublicKeyCredentialType;
import com.webauthn4j.data.RegistrationData;
import com.webauthn4j.data.RegistrationParameters;
import com.webauthn4j.data.RegistrationRequest;
import com.webauthn4j.data.attestation.authenticator.AuthenticatorData;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import com.webauthn4j.data.attestation.statement.NoneAttestationStatement;
import com.webauthn4j.data.client.CollectedClientData;
import com.webauthn4j.data.client.Origin;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.server.ServerProperty;
import com.yuanyuan.user.api.PasskeyApi;
import com.yuanyuan.user.infrastructure.PasskeyStore;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * WebAuthn 校验（webauthn4j，cn-#152）：来源、域名、挑战、签名、签名计数，并要求设备确认过本人（指纹、面容或锁屏密码）。
 * 不要求设备厂商证明（attestation none），不信任任何未校验的输入：格式不对与校验不通过都返回空，由调用方给统一文案，日志只记异常类名。
 */
@Component
class PasskeyCeremonies {

    /** 设备开通结果。 */
    record Registered(
            byte[] credentialId, byte[] credentialData, long signCount, boolean backupEligible, boolean backedUp) {}

    /** 登录校验结果。 */
    record Asserted(long signCount, boolean backedUp) {}

    /** ES256、RS256：覆盖苹果、安卓、Windows Hello。 */
    static final List<Integer> ALGORITHMS = List.of(-7, -257);

    private static final Logger log = LoggerFactory.getLogger(PasskeyCeremonies.class);
    private static final List<PublicKeyCredentialParameters> PARAMETERS = List.of(
            new PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.ES256),
            new PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.RS256));

    private final PasskeySite site;
    private final WebAuthnManager webauthn;
    private final AttestedCredentialDataConverter credentials;

    PasskeyCeremonies(PasskeySite site) {
        this.site = site;
        ObjectConverter converter = new ObjectConverter();
        this.webauthn = WebAuthnManager.createNonStrictWebAuthnManager(converter);
        this.credentials = new AttestedCredentialDataConverter(converter);
    }

    Optional<Registered> register(PasskeyApi.RegisterCommand cmd, byte[] challenge) {
        try {
            RegistrationData data = webauthn.verify(
                    new RegistrationRequest(cmd.attestationObject(), cmd.clientDataJson()),
                    new RegistrationParameters(server(challenge), PARAMETERS, true, true));
            rejectCrossOrigin(data.getCollectedClientData());
            AuthenticatorData<?> auth = data.getAttestationObject().getAuthenticatorData();
            return Optional.of(new Registered(
                    auth.getAttestedCredentialData().getCredentialId(),
                    credentials.convert(auth.getAttestedCredentialData()),
                    auth.getSignCount(),
                    auth.isFlagBE(),
                    auth.isFlagBS()));
        } catch (RuntimeException e) {
            return refused("registration", e);
        }
    }

    Optional<Asserted> authenticate(PasskeyApi.LoginCommand cmd, PasskeyStore.Row row, byte[] challenge) {
        try {
            CredentialRecordImpl record = new CredentialRecordImpl(
                    new NoneAttestationStatement(),
                    true,
                    row.backupEligible(),
                    row.backedUp(),
                    row.signCount(),
                    credentials.convert(row.credentialData()),
                    null,
                    null,
                    null,
                    Set.of());
            AuthenticationData data = webauthn.verify(
                    new AuthenticationRequest(
                            cmd.credentialId(),
                            cmd.userHandle(),
                            cmd.authenticatorData(),
                            cmd.clientDataJson(),
                            cmd.signature()),
                    new AuthenticationParameters(server(challenge), record, null, true, true));
            rejectCrossOrigin(data.getCollectedClientData());
            AuthenticatorData<?> auth = data.getAuthenticatorData();
            return Optional.of(new Asserted(auth.getSignCount(), auth.isFlagBS()));
        } catch (RuntimeException e) {
            return refused("sign-in", e);
        }
    }

    private ServerProperty server(byte[] challenge) {
        Set<Origin> origins = site.origins().stream().map(Origin::new).collect(Collectors.toSet());
        return new ServerProperty(origins, site.rpId(), new DefaultChallenge(challenge));
    }

    /** 登录页不会嵌在别的网站里。 */
    private static void rejectCrossOrigin(CollectedClientData client) {
        if (client != null && Boolean.TRUE.equals(client.getCrossOrigin())) {
            throw new IllegalArgumentException("cross origin");
        }
    }

    private static <T> Optional<T> refused(String step, RuntimeException e) {
        log.info("passkey {} refused: {}", step, e.getClass().getSimpleName());
        return Optional.empty();
    }
}
