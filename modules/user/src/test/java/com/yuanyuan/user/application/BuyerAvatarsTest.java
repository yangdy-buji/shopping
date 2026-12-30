package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import javax.imageio.ImageIO;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** 买家头像（cn-#160）：签发校验、保存、清空、重试与旧文件清理。 */
@SuppressWarnings("unchecked")
class BuyerAvatarsTest {

    static final String HEX = "0123456789abcdef0123456789abcdef";
    static final String KEY = "avatar-upload/7/" + HEX;
    static final String PUBLIC_KEY = "assets/avatar/" + HEX + ".jpg";
    static final String URL = "https://s.test/shop-media/" + PUBLIC_KEY;
    static final String OLD_KEY = "assets/avatar/ffffffffffffffffffffffffffffffff.jpg";

    final ObjectStorage storage = mock(ObjectStorage.class);
    final UserMapper users = mock(UserMapper.class);
    final Clock clock = Clock.fixed(Instant.parse("2026-12-30T00:00:00Z"), ZoneOffset.UTC);
    final ObjectProvider<ObjectStorage> provider = mock(ObjectProvider.class);
    final BuyerAvatars avatars = new BuyerAvatars(provider);
    final BuyerService buyers = new BuyerService(users, null, null, null, null, avatars, clock, "CN");
    final UserRow row = new UserRow();

    @BeforeEach
    void setUp() throws Exception {
        when(provider.getIfAvailable()).thenReturn(storage);
        when(storage.publicUrl(anyString())).thenAnswer(i -> "https://s.test/shop-media/" + i.getArgument(0));
        when(storage.presignPut(anyString(), anyString(), anyLong(), any()))
                .thenReturn(new ObjectStorage.PresignedPut("https://s.test/put", clock.instant()));
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "png", png);
        when(storage.get(eq(KEY), anyLong())).thenReturn(Optional.of(png.toByteArray()));
        row.id = 7L;
        row.status = "NORMAL";
        row.version = 1;
        when(users.selectById(7L)).thenReturn(row);
        when(users.update(isNull(), any(Wrapper.class))).thenReturn(1);
    }

    static void fails(ThrowingCallable call, String code, int status) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.category().httpStatus()).isEqualTo(status);
        });
    }

    @Test
    void uploadChecksTypeAndSize() {
        BuyerApi.AvatarUpload u = buyers.createAvatarUpload(7L, "image/webp", BuyerAvatars.MAX_BYTES);
        assertThat(u.key()).matches("avatar-upload/7/[0-9a-f]{32}");
        assertThat(u.headers()).containsEntry("Content-Type", "image/webp");
        fails(() -> buyers.createAvatarUpload(7L, "image/gif", 10), "USER_AVATAR_TYPE_UNSUPPORTED", 415);
        fails(() -> buyers.createAvatarUpload(7L, null, 10), "USER_AVATAR_TYPE_UNSUPPORTED", 415);
        fails(
                () -> buyers.createAvatarUpload(7L, "image/png", BuyerAvatars.MAX_BYTES + 1),
                "USER_AVATAR_TOO_LARGE",
                413);
        fails(() -> buyers.createAvatarUpload(7L, "image/png", 0), "USER_PROFILE_INVALID", 400);
    }

    @Test
    void savingAnAvatarOnlyPublishesItAndRemovesTheOldOne() {
        row.avatarUrl = "https://old.test/shop-media/" + OLD_KEY;
        BuyerApi.BuyerView v = buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand(null, KEY));
        assertThat(v.avatarUrl()).isEqualTo(URL);
        assertThat(v.nickname()).isNull();
        verify(storage).put(eq(PUBLIC_KEY), eq("image/jpeg"), any());
        verify(storage).delete(OLD_KEY);
        verify(storage).delete(KEY);
    }

    @Test
    void repeatingTheSameSaveOrEchoingTheCurrentUrlChangesNothing() {
        row.avatarUrl = URL;
        assertThat(buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand(null, KEY))
                        .avatarUrl())
                .isEqualTo(URL);
        assertThat(buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand(null, URL))
                        .avatarUrl())
                .isEqualTo(URL);
        verify(users, never()).update(any(), any(Wrapper.class));
        verify(storage, never()).delete(anyString());
    }

    @Test
    void nicknameOnlyKeepsTheAvatarAndEmptyClearsIt() {
        row.avatarUrl = URL;
        assertThat(buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand("Ann", null))
                        .avatarUrl())
                .isEqualTo(URL);
        verify(storage, never()).delete(anyString());
        assertThat(buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand(null, ""))
                        .avatarUrl())
                .isNull();
        verify(storage).delete(PUBLIC_KEY);
    }

    @Test
    void foreignUrlsOtherBuyersKeysAndNonImagesAreRejected() {
        for (String bad : new String[] {
            "https://x.test/a.png",
            "https://s.test/shop-media/product/2026/12/1.jpg",
            "avatar-upload/8/" + HEX,
            KEY + "/../x",
            "data:image/png;base64,AAAA"
        }) {
            fails(
                    () -> buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand(null, bad)),
                    "USER_PROFILE_INVALID",
                    400);
        }
        when(storage.get(eq(KEY), anyLong())).thenReturn(Optional.of("<svg></svg>, not an image".getBytes()));
        fails(
                () -> buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand(null, KEY)),
                "USER_PROFILE_INVALID",
                400);
        when(storage.get(eq(KEY), anyLong())).thenReturn(Optional.empty());
        fails(
                () -> buyers.updateProfile(7L, new BuyerApi.UpdateProfileCommand(null, KEY)),
                "USER_PROFILE_INVALID",
                400);
        verify(storage, never()).put(anyString(), anyString(), any());
        verify(users, never()).update(any(), any(Wrapper.class));
    }
}
