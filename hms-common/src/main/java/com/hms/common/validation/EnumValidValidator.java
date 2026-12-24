package com.hms.common.validation;

import com.hms.common.enums.BaseEnum;
import com.hms.common.enums.EnumUtils;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/**
 * 枚举编码校验器，调用 EnumUtils.isValid 判定。
 *
 * @author hms
 */
public class EnumValidValidator implements ConstraintValidator<EnumValid, Integer> {

    private Class<? extends BaseEnum> enumClass;

    @Override
    public void initialize(EnumValid constraintAnnotation) {
        this.enumClass = constraintAnnotation.enumClass();
    }

    @Override
    public boolean isValid(Integer value, ConstraintValidatorContext context) {
        if (value == null) {
            return true;
        }
        return EnumUtils.isValid(enumClass, value);
    }
}
