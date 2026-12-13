package me.lendev.flow.field;

import static me.lendev.flow.common.exception.BadRequestException.localized;
import static me.lendev.flow.field.FieldChecks.*;
import static me.lendev.flow.field.FieldModels.*;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * 按整数和定点小数的精度、符号与范围约束校验定义和取值。
 */
final class NumericFieldRules {
    private NumericFieldRules() {
    }

    private static final Pattern INTEGER = Pattern.compile("[+-]?\\d{1,19}");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?\\d{1,20}(?:\\.\\d{1,18})?");
    private static final String INVALID_NUMBER = "error.field.number";

    static long integer(String value, String error) {
        if (INTEGER.matcher(value).matches()) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException e) {
                throw localized(error);
            }
        }
        throw localized(error);
    }

    static Long integerBound(String value) {
        return value == null ? null : integer(value, INVALID_NUMBER);
    }

    static BigDecimal decimal(String value, String error) {
        if (!DECIMAL.matcher(value).matches()) {
            throw localized(error);
        }
        return new BigDecimal(value);
    }

    static void integerValue(Config f, long value) {
        check(!f.numberPositiveOnly() || value > 0, "number.positive");
        checkValueRange(value, integerBound(f.integerMin()), integerBound(f.integerMax()));
    }

    static void decimalValue(Config f, BigDecimal value) {
        int scale = f.decimalScale() == null ? 18 : f.decimalScale();
        int precision = f.decimalPrecision() == null ? 38 : f.decimalPrecision();
        int integerDigits = Math.max(0, value.precision() - value.scale());
        int integerLimit = f.decimalPrecision() != null && f.decimalScale() != null
                ? precision - scale : 20;
        check(!f.numberPositiveOnly() || value.signum() > 0, "number.positive");
        check(value.scale() <= scale, "decimal.scale", scale);
        check(value.precision() <= precision, "decimal.precision", precision);
        check(integerDigits <= integerLimit, "decimal.integerDigits", integerLimit);
        checkValueRange(value, decimalBound(f.decimalMin()), decimalBound(f.decimalMax()));
    }

    static void validateDecimalRange(Config f) {
        if (f.decimalPrecision() != null && f.decimalScale() != null && f.decimalScale() > f.decimalPrecision()) {
            throw localized("error.field.scale");
        }
        var min = decimalBound(f.decimalMin());
        var max = decimalBound(f.decimalMax());
        range(min, max);
        positiveUpperBound(f, max == null ? 1 : max.signum());
    }

    private static BigDecimal decimalBound(String value) {
        return value == null ? null : decimal(value, INVALID_NUMBER);
    }

    static void positiveUpperBound(Config field, int sign) {
        if (Boolean.TRUE.equals(field.numberPositiveOnly()) && sign <= 0) {
            throw localized("error.field.positive.range");
        }
    }
}
