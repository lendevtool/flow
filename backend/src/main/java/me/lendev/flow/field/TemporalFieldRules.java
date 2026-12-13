package me.lendev.flow.field;

import static me.lendev.flow.common.exception.BadRequestException.localized;
import static me.lendev.flow.field.FieldChecks.*;
import static me.lendev.flow.field.FieldModels.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.function.Function;

import tools.jackson.databind.JsonNode;

/**
 * 检查日期和日期时间的格式、范围及毫秒精度。
 */
final class TemporalFieldRules {
    private TemporalFieldRules() {
    }

    static <T> T parseDate(JsonNode value, String type, Function<String, T> parse) {
        String input = string(value, "type." + type);
        try {
            return parse.apply(input);
        } catch (DateTimeParseException e) {
            throw localized(VALIDATION + type + ".format");
        }
    }

    static void dateValue(Config f, LocalDate value) {
        check(validDate(value), "date.year");
        checkValueRange(value, f.dateMin(), f.dateMax());
    }

    static void dateTimeValue(Config f, LocalDateTime value) {
        check(validDate(value.toLocalDate()), "date.year");
        check(hasMillisecondPrecision(value), "datetime.precision");
        checkValueRange(value, f.dateTimeMin(), f.dateTimeMax());
    }

    private static boolean validDate(LocalDate value) {
        return value == null || value.getYear() >= 1000 && value.getYear() <= 9999;
    }

    static boolean validDateTime(LocalDateTime value) {
        return value == null || validDate(value.toLocalDate()) && hasMillisecondPrecision(value);
    }

    private static boolean hasMillisecondPrecision(LocalDateTime value) {
        return value.getNano() % 1_000_000 == 0;
    }

    static void dateBounds(LocalDate min, LocalDate max) {
        if (!validDate(min) || !validDate(max)) {
            throw localized("error.field.date");
        }
    }
}
