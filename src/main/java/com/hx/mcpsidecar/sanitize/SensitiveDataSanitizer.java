package com.hx.mcpsidecar.sanitize;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONException;
import com.alibaba.fastjson2.JSONObject;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 敏感信息兜底脱敏：只处理四类非常敏感的信息，命中才处理，未命中原样返回。
 *
 * <ul>
 *   <li>证件号：身份证 18 位，校验日期与校验位后才掩码；</li>
 *   <li>手机号：{@code 1[3-9]} 开头的 11 位数字，另兼容 {@code 138-1234-5678} 写法，保留前 3 后 4；</li>
 *   <li>银行卡/资金账号：16–19 位且通过 Luhn 校验才掩码；</li>
 *   <li>人脸/抓拍图片 URL：字段名 {@code faceUrl/snapUrl/imgUrl/picUrl} 或值路径含
 *       {@code /face/}、{@code /upload/} 且为图片后缀，整条丢弃。</li>
 * </ul>
 *
 * <p>脱敏主责在 Platform 接口源头，这里只是 MCP 出口的兜底。姓名、设备名、菜品名、
 * 设备编号、时间戳、坐标、统计数字、金额等业务字段一律不动。</p>
 */
public final class SensitiveDataSanitizer {

    /** 手机号：前后不能紧邻数字，避免从更长的数字串里误匹配 */
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /** 手机号带分隔符写法（138-1234-5678 / 138 1234 5678），掩码时去掉分隔符 */
    private static final Pattern PHONE_SEPARATED = Pattern.compile("(?<!\\d)1[3-9]\\d[-\\s]\\d{4}[-\\s]\\d{4}(?!\\d)");

    /** 身份证候选：前后不能紧邻字母数字，另做日期与校验位校验 */
    private static final Pattern ID_CARD = Pattern.compile(
            "(?<![0-9A-Za-z])[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx](?![0-9A-Za-z])");

    /** 银行卡候选：16–19 位数字，另做 Luhn 校验 */
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)\\d{16,19}(?!\\d)");

    /** 图片类字段名（小写比较） */
    private static final Set<String> IMAGE_URL_FIELDS = Set.of("faceurl", "snapurl", "imgurl", "picurl");

    /** 图片后缀；URL 可能带查询串，判断前先去掉 */
    private static final String[] IMAGE_SUFFIXES = {".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp"};

    private static final String[] ID_CARD_WEIGHTS = {"7", "9", "10", "5", "8", "4", "2", "1", "6", "3", "7", "9", "10", "5", "8", "4", "2"};
    private static final String ID_CARD_CHECK_CODES = "10X98765432";

    /** JSON 值丢弃标记：与 null 区分开，null 是合法业务值要保留。 */
    private static final Object DROPPED = new Object();

    private SensitiveDataSanitizer() {
    }

    /**
     * 对 MCP 工具返回做兜底脱敏：JSON 走字段名 + 值规则，其他文本只走值规则。
     * 不是合法 JSON 时按纯文本处理。
     */
    public static String sanitize(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            Object parsed = parseJson(trimmed);
            if (parsed != null) {
                return JSON.toJSONString(cleanJson(parsed));
            }
        }
        return maskText(text);
    }

    /** 只做值规则（手机号、身份证、银行卡），供日志脱敏与 JSON 字符串/数字值复用。 */
    public static String maskText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = maskMatches(text, ID_CARD, SensitiveDataSanitizer::isValidIdCard, v -> maskKeep(v, 3, 4));
        masked = maskMatches(masked, PHONE, v -> true, v -> maskKeep(v, 3, 4));
        masked = maskMatches(masked, PHONE_SEPARATED, v -> true, v -> maskKeep(v.replaceAll("[-\\s]", ""), 3, 4));
        return maskMatches(masked, BANK_CARD, SensitiveDataSanitizer::isLuhnValid, v -> maskKeep(v, 3, 4));
    }

    private static Object parseJson(String text) {
        try {
            return JSON.parse(text);
        } catch (JSONException e) {
            return null;
        }
    }

    /** 遍历 JSON 树：图片 URL 字段/值丢弃，其他字符串与数字过值规则，结构与业务字段不变。 */
    private static Object cleanJson(Object node) {
        if (node instanceof JSONObject object) {
            JSONObject cleaned = new JSONObject();
            for (Map.Entry<String, Object> entry : object.entrySet()) {
                if (isImageUrlField(entry.getKey())) {
                    continue;
                }
                Object value = cleanValue(entry.getValue());
                if (value != DROPPED) {
                    cleaned.put(entry.getKey(), value);
                }
            }
            return cleaned;
        }
        if (node instanceof JSONArray array) {
            JSONArray cleaned = new JSONArray();
            for (Object item : array) {
                Object value = cleanValue(item);
                if (value != DROPPED) {
                    cleaned.add(value);
                }
            }
            return cleaned;
        }
        return cleanValue(node);
    }

    /** 单个值的处理；返回 {@link #DROPPED} 表示整条丢弃。 */
    private static Object cleanValue(Object value) {
        if (value instanceof String text) {
            return isImageUrl(text) ? DROPPED : maskText(text);
        }
        if (value instanceof Number number) {
            // JSON 数字型手机号（"phone":13812345678）也要走值规则；未命中保持原数字不变
            String text = number.toString();
            String masked = maskText(text);
            return masked.equals(text) ? value : masked;
        }
        if (value instanceof JSONObject || value instanceof JSONArray) {
            return cleanJson(value);
        }
        return value;
    }

    private static boolean isImageUrlField(String key) {
        return IMAGE_URL_FIELDS.contains(key.toLowerCase());
    }

    private static boolean isImageUrl(String value) {
        String text = value.trim().toLowerCase();
        // 长文本不是 URL，避免在长文本上做无谓扫描
        if (text.length() > 512) {
            return false;
        }
        int query = text.indexOf('?');
        String path = query >= 0 ? text.substring(0, query) : text;
        boolean imageSuffix = false;
        for (String suffix : IMAGE_SUFFIXES) {
            if (path.endsWith(suffix)) {
                imageSuffix = true;
                break;
            }
        }
        return imageSuffix && (path.contains("/face/") || path.contains("/upload/"));
    }

    /** 逐个匹配值规则；只有通过校验的匹配才替换，未通过的保持原样。 */
    private static String maskMatches(String text, Pattern pattern, Predicate<String> valid, UnaryOperator<String> masker) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder result = null;
        int lastEnd = 0;
        while (matcher.find()) {
            String value = matcher.group();
            if (!valid.test(value)) {
                continue;
            }
            if (result == null) {
                result = new StringBuilder(text.length());
            }
            result.append(text, lastEnd, matcher.start()).append(masker.apply(value));
            lastEnd = matcher.end();
        }
        if (result == null) {
            return text;
        }
        return result.append(text, lastEnd, text.length()).toString();
    }

    /** 保留前 keepHead 位与后 keepTail 位，中间用 * 补齐。 */
    private static String maskKeep(String value, int keepHead, int keepTail) {
        int length = value.length();
        if (length <= keepHead + keepTail) {
            return "*".repeat(length);
        }
        return value.substring(0, keepHead)
                + "*".repeat(length - keepHead - keepTail)
                + value.substring(length - keepTail);
    }

    /** 身份证校验：出生日期合法 + 末位校验码一致。 */
    private static boolean isValidIdCard(String value) {
        if (value.length() != 18) {
            return false;
        }
        try {
            LocalDate.parse(value.substring(6, 14), DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeParseException e) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += Character.getNumericValue(value.charAt(i)) * Integer.parseInt(ID_CARD_WEIGHTS[i]);
        }
        char expected = ID_CARD_CHECK_CODES.charAt(sum % 11);
        return Character.toUpperCase(value.charAt(17)) == expected;
    }

    /** Luhn 校验，银行卡/资金账号用来排除流水号类的误伤。 */
    private static boolean isLuhnValid(String value) {
        int sum = 0;
        boolean doubleIt = false;
        for (int i = value.length() - 1; i >= 0; i--) {
            int digit = value.charAt(i) - '0';
            if (doubleIt) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            doubleIt = !doubleIt;
        }
        return sum % 10 == 0;
    }
}
