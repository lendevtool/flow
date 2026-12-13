package me.lendev.flow.field;

import static me.lendev.flow.common.exception.BadRequestException.localized;
import static me.lendev.flow.field.FieldChecks.*;
import static me.lendev.flow.field.FieldModels.*;

import java.util.HashMap;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.support.DefaultMessageSourceResolvable;
import tools.jackson.databind.JsonNode;

/**
 * 单选和多选的重复项、数量和可用选项检查。
 */
final class EnumFieldRules {
    private EnumFieldRules() {
    }

    private static final int OPTION_EXAMPLES_LIMIT = 10;

    static void single(JsonNode value, Set<String> allowedOptions) {
        if (!allowedOptions.contains(string(value, "type.enum"))) {
            throw localized(VALIDATION + "enum.option", optionExamples(allowedOptions));
        }
    }

    static void multi(Config field, JsonNode value, Set<String> allowedOptions, boolean required) {
        check(value.isArray(), "type.enumMulti");
        check(!required || !value.isEmpty(), REQUIRED);
        int count = value.size();
        check(field.enumMinItems() == null || count >= field.enumMinItems(), "enum.min", field.enumMinItems(), count);
        check(field.enumMaxItems() == null || count <= field.enumMaxItems(), "enum.max", field.enumMaxItems(), count);
        var positions = new HashMap<String, Integer>();
        int position = 0;
        for (var item : value) {
            position++;
            check(item.isString(), "enum.item.type", position);
            String code = item.asString();
            if (!allowedOptions.contains(code)) {
                throw localized(VALIDATION + "enum.item.option", position, optionExamples(allowedOptions));
            }
            Integer previous = positions.putIfAbsent(code, position);
            check(previous == null, "enum.item.duplicate", position, previous);
        }
    }

    private static DefaultMessageSourceResolvable optionExamples(Set<String> options) {
        if (options.isEmpty()) {
            return detail("enum.noOptions");
        }
        String codes = options.stream().sorted().limit(OPTION_EXAMPLES_LIMIT).collect(Collectors.joining(" / "));
        return detail("enum.examples", codes);
    }
}
