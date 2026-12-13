package me.lendev.flow.field;

import static me.lendev.flow.common.exception.BadRequestException.localized;
import static me.lendev.flow.field.AttachmentFieldRules.*;
import static me.lendev.flow.field.EnumFieldRules.*;
import static me.lendev.flow.field.FieldChecks.*;
import static me.lendev.flow.field.FieldModels.*;
import static me.lendev.flow.field.NumericFieldRules.*;
import static me.lendev.flow.field.TemporalFieldRules.*;
import static me.lendev.flow.field.TextFieldRules.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;

import me.lendev.flow.common.exception.BadRequestException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 校验字段定义及可复用的单字段取值约束。
 */
@Component
public class FieldValidator {
    private static final int MAX_DEFAULT_LENGTH = 16384;

    /**
     * 校验规则与类型匹配，并确保已配置的默认值满足规则。
     *
     * @param field          待保存的字段定义
     * @param allowedOptions 枚举默认值可使用的编码集合
     * @throws BadRequestException 规则不适用、范围不合法或默认值无效
     */
    public void definition(Config field, Set<String> allowedOptions) {
        checkApplicable(field);
        checkBounds(field);
        var value = field.defaultValue();
        if (value != null && !value.isNull()) {
            if (field.dataType() == DataType.ATTACHMENT) {
                throw localized("error.field.attachment.default");
            }
            if (value.toString().length() > MAX_DEFAULT_LENGTH) {
                throw localized("error.field.default.size");
            }
            value(field, value, allowedOptions);
        }
    }

    private static void checkBounds(Config field) {
        switch (field.dataType()) {
            case TEXT -> {
                range(field.textMinLength(), field.textMaxLength());
                compile(field.textPattern());
                if (Boolean.TRUE.equals(field.textCharLimitEnabled()) && !selectedCharacters(field)) {
                    throw localized("error.field.characters.empty");
                }
            }
            case INTEGER -> {
                var min = integerBound(field.integerMin());
                var max = integerBound(field.integerMax());
                range(min, max);
                positiveUpperBound(field, max == null ? 1 : Long.signum(max));
            }
            case DECIMAL -> validateDecimalRange(field);
            case DATE -> {
                dateBounds(field.dateMin(), field.dateMax());
                range(field.dateMin(), field.dateMax());
            }
            case DATETIME -> {
                if (!validDateTime(field.dateTimeMin()) || !validDateTime(field.dateTimeMax())) {
                    throw localized("error.field.date");
                }
                range(field.dateTimeMin(), field.dateTimeMax());
            }
            case ENUM_MULTI -> range(field.enumMinItems(), field.enumMaxItems());
            case BOOLEAN, ENUM, ATTACHMENT -> {
                // 这些类型没有需要比较的上下限。
            }
        }
    }

    /**
     * 按字段定义校验单个值。整数和小数以 JSON 字符串传入，以保留精度。
     *
     * @param field          已校验的字段定义
     * @param value          用户输入，缺省时传 {@code null}
     * @param allowedOptions 当前上下文允许使用的枚举编码
     * @throws BadRequestException 值违反规则时，携带第一条失败规则及提示参数
     */
    public void value(Config field, JsonNode value, Set<String> allowedOptions) {
        value(field, value, allowedOptions, field.required());
    }

    /**
     * 使用业务节点的必填配置校验值，其他约束继续取自字段定义。
     *
     * @param field          已校验的字段定义
     * @param value          用户输入，缺省时传 {@code null}
     * @param allowedOptions 当前上下文允许使用的枚举编码
     * @param required       当前业务节点是否要求填写
     * @throws BadRequestException 值违反规则时，携带第一条失败规则及提示参数
     */
    public void value(Config field, JsonNode value, Set<String> allowedOptions, boolean required) {
        if (value == null || value.isNull()) {
            check(!required, REQUIRED);
            return;
        }
        switch (field.dataType()) {
            case TEXT -> text(field, string(value, "type.text"), required);
            case INTEGER ->
                    integerValue(field, integer(string(value, "type.integer"), "error.field.validation.integer.format"));
            case DECIMAL ->
                    decimalValue(field, decimal(string(value, "type.decimal"), "error.field.validation.decimal.format"));
            case BOOLEAN -> check(value.isBoolean(), "type.boolean");
            case DATE -> dateValue(field, parseDate(value, "date", LocalDate::parse));
            case DATETIME -> dateTimeValue(field, parseDate(value, "datetime", LocalDateTime::parse));
            case ENUM -> single(value, allowedOptions);
            case ENUM_MULTI -> multi(field, value, allowedOptions, required);
            case ATTACHMENT -> attachments(value, required);
        }
    }

    private static void checkApplicable(Config f) {
        var type = f.dataType();
        if (misplacedTextRules(f)
                || (Boolean.TRUE.equals(f.numberPositiveOnly()) && type != DataType.INTEGER && type != DataType.DECIMAL)
                || (type != DataType.INTEGER && present(f.integerMin(), f.integerMax()))
                || (type != DataType.DECIMAL && present(f.decimalMin(), f.decimalMax(), f.decimalPrecision(), f.decimalScale()))
                || (type != DataType.DATE && present(f.dateMin(), f.dateMax()))
                || (type != DataType.DATETIME && present(f.dateTimeMin(), f.dateTimeMax()))
                || (type != DataType.ENUM_MULTI && present(f.enumMinItems(), f.enumMaxItems()))
                || (type.isEnum() != (f.paramGroupId() != null))) {
            throw localized("error.field.rules.type");
        }
    }

    private static boolean misplacedTextRules(Config f) {
        boolean text = f.dataType() == DataType.TEXT;
        boolean limitCharacters = Boolean.TRUE.equals(f.textCharLimitEnabled());
        return (!text && (present(f.textMinLength(), f.textMaxLength(), f.textFormat(), f.textPattern())
                || limitCharacters))
                || (selectedCharacters(f) && (!limitCharacters || !text));
    }

    private static boolean present(Object... values) {
        return java.util.Arrays.stream(values).anyMatch(Objects::nonNull);
    }
}
