package com.yuanyuan.cs.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

import com.yuanyuan.common.BizException;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.OpsCaseApi.QueueDto;
import com.yuanyuan.cs.api.OpsCaseApi.SlaPolicyDto;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 客服配置与赔付入参文案（提示文案 I18N 第二阶段 Y 组，设计变更 iteration-4 #270）：英文与迁移前逐字一致，异常带 {@code CODE.variant} key。
 * 校验都在方法开头、早于任何依赖调用，用不经构造器的实例（Mockito CALLS_REAL_METHODS）直接调用。
 */
class CsMessageTextTest {

    @Test
    void configurationAndCompensationInput() throws Exception {
        OpsCaseService ops = mock(OpsCaseService.class, CALLS_REAL_METHODS);
        BizException queue = catchThrowableOfType(
                BizException.class, () -> ops.saveQueue(new QueueDto("Q", "N", null, "RANDOM", null, true), 1));
        assertThat(queue).hasMessage("Unknown assign mode.");
        assertThat(queue.messageKey()).isEqualTo("COMMON_INVALID_ARGUMENT.unknownAssignMode");
        assertThat(queue.details()).containsEntry("field", "assignMode");

        BizException sla = catchThrowableOfType(
                BizException.class,
                () -> ops.saveSlaPolicy(new SlaPolicyDto("S", null, null, "*", 0, 0, false, null), 1));
        assertThat(sla).hasMessage("priority and positive minutes are required.");

        CompensationService comp = mock(CompensationService.class, CALLS_REAL_METHODS);
        BizException missing = catchThrowableOfType(
                BizException.class, () -> comp.create(record(CreateCompensationCommand.class, Map.of())));
        assertThat(missing).hasMessage("sourceType, type and bearer are required.");
        assertThat(missing.messageKey()).isEqualTo("COMMON_INVALID_ARGUMENT.compensationFieldsRequired");

        CreateCompensationCommand ruling = record(
                CreateCompensationCommand.class,
                Map.of(
                        "sourceType", CompensationSource.COMPLAINT_RULING,
                        "type", CompensationType.values()[0],
                        "bearer", CompensationBearer.values()[0]));
        BizException later = catchThrowableOfType(BizException.class, () -> comp.create(ruling));
        assertThat(later).hasMessage("Complaint rulings arrive in a later iteration.");
        assertThat(later.messageKey()).isEqualTo("CS_FEATURE_UNAVAILABLE.complaintRulingsArriveInA");
    }

    /** 按组件名填值，其余为类型默认值（null / 0 / false）。 */
    static <T> T record(Class<T> type, Map<String, Object> values) throws Exception {
        RecordComponent[] cs = type.getRecordComponents();
        Class<?>[] types = Arrays.stream(cs).map(RecordComponent::getType).toArray(Class<?>[]::new);
        Object[] args = new Object[cs.length];
        for (int i = 0; i < cs.length; i++) {
            Object v = values.get(cs[i].getName());
            if (v == null && types[i].isPrimitive()) {
                v = types[i] == boolean.class ? (Object) false : types[i] == long.class ? (Object) 0L : (Object) 0;
            }
            args[i] = v;
        }
        return type.getDeclaredConstructor(types).newInstance(args);
    }
}
