package com.yuanyuan.web.admin.b2b;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 双语字段中英文各自不超过 max 个字符（空与 null 放行，完整性由发布判定管）。 */
@Documented
@Constraint(validatedBy = B2bText.Validator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@interface B2bText {

    int max();

    String message() default "text is too long";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<B2bText, B2bDtos.B2bBilingual> {
        private int max;

        @Override
        public void initialize(B2bText a) {
            this.max = a.max();
        }

        @Override
        public boolean isValid(B2bDtos.B2bBilingual v, ConstraintValidatorContext c) {
            return v == null || (len(v.en()) <= max && len(v.zh()) <= max);
        }

        private static int len(String s) {
            return s == null ? 0 : s.codePointCount(0, s.length());
        }
    }
}
