package me.lendev.flow.field;

import static me.lendev.flow.common.exception.BadRequestException.localized;
import static me.lendev.flow.field.FieldModels.*;

import java.math.BigDecimal;

import org.springframework.context.support.DefaultMessageSourceResolvable;
import tools.jackson.databind.JsonNode;

/**
 * 共用必填、范围与本地化错误规则，保留错误码及参数顺序。
 */
final class FieldChecks {
    private FieldChecks() {
    }

    static final String REQUIRED = "required";
    static final String VALIDATION = "error.field.validation.";

    static String string(JsonNode value, String rule) {
        check(value.isString(), rule);
        return value.asString();
    }

    static void check(boolean valid, String rule, Object... arguments) {
        if (!valid) {
            throw localized(VALIDATION + rule, arguments);
        }
    }

    static DefaultMessageSourceResolvable detail(String key, Object... arguments) {
        return new DefaultMessageSourceResolvable(new String[]{VALIDATION + key}, arguments);
    }

    static <T extends Comparable<? super T>> void range(T min, T max) {
        if (min != null && max != null && min.compareTo(max) > 0) {
            throw localized("error.field.range");
        }
    }

    static <T extends Comparable<? super T>> void checkValueRange(T value, T min, T max) {
        if (min != null && value.compareTo(min) < 0) {
            throw localized("error.field.validation.min", boundText(min));
        }
        if (max != null && value.compareTo(max) > 0) {
            throw localized("error.field.validation.max", boundText(max));
        }
    }

    static String boundText(Object bound) {
        return bound instanceof BigDecimal decimal ? decimal.toPlainString() : bound.toString();
    }
}
