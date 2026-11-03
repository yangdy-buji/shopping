package com.yuanyuan.trade.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.trade.infrastructure.FieldWhitelistMapper;
import com.yuanyuan.trade.infrastructure.FieldWhitelistRow;
import java.util.List;
import org.junit.jupiter.api.Test;

/** SET_FIELD 白名单的拒绝原因为 COMMON_INVALID_ARGUMENT.trade.* key，英文与迁移前一致（iteration-4 #290）。 */
class FieldWhitelistTextTest {

    @Test
    void reasonsAreKeysWithTheOriginalEnglish() {
        FieldWhitelistMapper mapper = mock(FieldWhitelistMapper.class);
        FieldWhitelistRow note = new FieldWhitelistRow();
        note.pathPattern = "orderAttrs.plat.note";
        note.valueType = "STRING";
        note.maxLength = 3;
        FieldWhitelistRow flag = new FieldWhitelistRow();
        flag.pathPattern = "orderAttrs.plat.flag";
        flag.valueType = "BOOL";
        FieldWhitelistRow code = new FieldWhitelistRow();
        code.pathPattern = "orderAttrs.plat.code";
        code.valueType = "STRING";
        code.valueRegex = "[A-Z]+";
        when(mapper.selectList(any())).thenReturn(List.of(note, flag, code));
        FieldWhitelist w = new FieldWhitelist(mapper);

        assertReason(w, "", "x", "fieldPathRequired", "Field path is required.");
        assertReason(w, "orderAttrs.plat.note", "toolong", "fieldTooLong", "This field is too long.");
        assertReason(w, "orderAttrs.plat.flag", "maybe", "fieldBoolean", "This field must be true or false.");
        assertReason(w, "orderAttrs.plat.code", "abc", "fieldValueNotAllowed", "This value isn't allowed.");
        assertReason(w, "orderAttrs.other", "x", "fieldNotChangeable", "This field can't be changed.");
        assertThat(w.validate("orderAttrs.plat.note", "ok")).isEmpty();
        assertThat(w.validate("orderAttrs.plat.flag", "")).isEmpty();
    }

    private static void assertReason(FieldWhitelist w, String path, String value, String variant, String english) {
        MessageText t = w.validate(path, value).orElseThrow();
        assertThat(t.key()).isEqualTo("COMMON_INVALID_ARGUMENT.trade." + variant);
        assertThat(DefaultMessages.find(t)).contains(english);
    }
}
