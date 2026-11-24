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
import java.util.List;

/** 双语列表中英文各自最多 items 条、每条最多 max 个字符。 */
@Documented
@Constraint(validatedBy = B2bTextList.Validator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@interface B2bTextList {

    int items();

    int max();

    String message() default "list is too long";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<B2bTextList, B2bDtos.B2bBilingualList> {
        private int items;
        private int max;

        @Override
        public void initialize(B2bTextList a) {
            this.items = a.items();
            this.max = a.max();
        }

        @Override
        public boolean isValid(B2bDtos.B2bBilingualList v, ConstraintValidatorContext c) {
            return v == null || (ok(v.en()) && ok(v.zh()));
        }

        private boolean ok(List<String> l) {
            if (l == null) {
                return true;
            }
            return l.size() <= items && l.stream().allMatch(s -> s == null || s.codePointCount(0, s.length()) <= max);
        }
    }
}
