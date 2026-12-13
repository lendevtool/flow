package me.lendev.flow.field;

import static me.lendev.flow.common.exception.BadRequestException.localized;
import static me.lendev.flow.field.FieldChecks.*;
import static me.lendev.flow.field.FieldModels.*;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.springframework.context.support.DefaultMessageSourceResolvable;

/**
 * 文本长度、字符类别及有计算预算的正则检查。
 */
final class TextFieldRules {
    private TextFieldRules() {
    }

    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@.]+(?:\\.[^\\s@.]+)++");
    private static final String CHINESE_PUNCTUATION = "，。！？、；：“”‘’《》〈〉（）【】「」『』…—·";
    private static final String ENGLISH_PUNCTUATION = ",.!?;:'\"()[]{}";

    static boolean selectedCharacters(Config f) {
        return Arrays.stream(TextCharacterClass.values()).anyMatch(category -> category.enabled.test(f));
    }

    static void text(Config f, String value, boolean required) {
        check(!required || !value.isBlank(), REQUIRED);
        int length = value.codePointCount(0, value.length());
        check(f.textMinLength() == null || length >= f.textMinLength(), "text.min", f.textMinLength(), length);
        check(f.textMaxLength() == null || length <= f.textMaxLength(), "text.max", f.textMaxLength(), length);
        if (Boolean.TRUE.equals(f.textCharLimitEnabled())) {
            checkCharacters(f, value);
        }
        if (f.textFormat() != null) {
            check(format(f.textFormat(), value), f.textFormat() == TextFormat.EMAIL ? "text.email" : "text.url");
        }
        Pattern pattern = compile(f.textPattern());
        check(pattern == null || matches(pattern, value), "text.pattern", f.textPattern());
    }

    private static void checkCharacters(Config f, String value) {
        var classes = Arrays.stream(TextCharacterClass.values()).filter(category -> category.enabled.test(f)).toList();
        var codePoints = value.codePoints().iterator();
        for (int position = 1; codePoints.hasNext(); position++) {
            int ch = codePoints.nextInt();
            if (!allowed(classes, ch)) {
                var labels = classes.stream().map(category -> category.label)
                        .reduce((left, right) -> detail("text.characters.join", left, right))
                        .orElseGet(() -> detail("text.characters.none"));
                throw localized(VALIDATION + "text.characters", position, labels, describeRejectedCharacter(ch));
            }
        }
    }

    private static DefaultMessageSourceResolvable describeRejectedCharacter(int ch) {
        String name = switch (ch) {
            case ' ' -> "plainSpace";
            case '\t' -> "tab";
            case '\n' -> "lineBreak";
            case '\r' -> "carriageReturn";
            case 0x00A0 -> "nonBreakingSpace";
            case 0x3000 -> "fullWidthSpace";
            default -> null;
        };
        if (name != null) {
            return detail("text.characters.named", detail("text.characters." + name));
        }
        var actualClass = Arrays.stream(TextCharacterClass.values())
                .filter(category -> category.includes.test(ch))
                .findFirst().map(category -> category.label)
                .orElseGet(() -> detail("text.characters.other"));
        String character = Character.isLetterOrDigit(ch) || (ch >= '!' && ch <= '~')
                ? Character.toString(ch) : "U+%04X".formatted(ch);
        return detail("text.characters.classified", character, actualClass);
    }

    private static boolean allowed(List<TextCharacterClass> classes, int ch) {
        for (var category : classes) {
            if (category.includes.test(ch)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 每个类别的配置开关、取值规则和提示名称使用同一映射。
     */
    private enum TextCharacterClass {
        CHINESE(Config::textAllowChinese,
                ch -> Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN && Character.isLetter(ch), "chinese"),
        ENGLISH(Config::textAllowEnglish, ch -> (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z'), "english"),
        DIGITS(Config::textAllowDigits, ch -> ch >= '0' && ch <= '9', "digits"),
        SPACE(Config::textAllowSpace, ch -> ch == ' ', "space"),
        SEPARATORS(Config::textAllowSeparators, ch -> ch == '-' || ch == '_', "separators"),
        CHINESE_MARKS(Config::textAllowChinesePunctuation, ch -> CHINESE_PUNCTUATION.indexOf(ch) >= 0,
                "chinesePunctuation", CHINESE_PUNCTUATION),
        ENGLISH_MARKS(Config::textAllowEnglishPunctuation, ch -> ENGLISH_PUNCTUATION.indexOf(ch) >= 0,
                "englishPunctuation", ENGLISH_PUNCTUATION);

        private final Predicate<Config> enabled;
        private final IntPredicate includes;
        private final DefaultMessageSourceResolvable label;

        TextCharacterClass(Predicate<Config> enabled, IntPredicate includes, String label, Object... arguments) {
            this.enabled = enabled;
            this.includes = includes;
            this.label = detail("text.characters." + label, arguments);
        }
    }

    private static boolean format(TextFormat format, String value) {
        if (format == TextFormat.EMAIL) {
            return value.length() <= 254 && EMAIL.matcher(value).matches();
        }
        try {
            URI uri = URI.create(value);
            return uri.getHost() != null && ("http".equalsIgnoreCase(uri.getScheme())
                    || "https".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static Pattern compile(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Pattern.compile(value);
        } catch (PatternSyntaxException e) {
            throw localized("error.field.pattern");
        }
    }

    private static boolean matches(Pattern pattern, String value) {
        try {
            return pattern.matcher(new BoundedText(value)).matches();
        } catch (RegexBudgetExceeded | StackOverflowError e) {
            throw localized("error.field.pattern.complex");
        }
    }

    /**
     * 限制管理员配置的正则对单个文本反复回溯。
     */
    private static final class BoundedText implements CharSequence {

        private final String value;
        private int remaining = 1_000_000;

        BoundedText(String value) {
            this.value = value;
        }

        @Override
        public int length() {
            return value.length();
        }

        @Override
        public char charAt(int index) {
            if (--remaining < 0) {
                throw new RegexBudgetExceeded();
            }
            return value.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return value.substring(start, end);
        }
    }

    private static final class RegexBudgetExceeded extends RuntimeException {
    }
}
