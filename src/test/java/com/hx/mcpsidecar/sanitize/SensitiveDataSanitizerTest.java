package com.hx.mcpsidecar.sanitize;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("敏感信息兜底脱敏")
class SensitiveDataSanitizerTest {

    private static final String VALID_ID_CARD = "11010519491231002X";
    private static final String INVALID_ID_CARD = "110105194912310021";
    private static final String VALID_BANK_CARD = "6222020200112233446";
    private static final String INVALID_BANK_CARD = "6222020200112233445";

    @Test
    @DisplayName("手机号掩码保留前三后四")
    void masksPhone() {
        assertEquals("张三 138****5678 已入园", SensitiveDataSanitizer.sanitize("张三 13812345678 已入园"));
    }

    @Test
    @DisplayName("带分隔符的手机号和 JSON 数字型手机号同样掩码")
    void masksSeparatedAndNumericPhone() {
        assertEquals("电话 138****5678", SensitiveDataSanitizer.sanitize("电话 138-1234-5678"));
        assertEquals("电话 138****5678", SensitiveDataSanitizer.sanitize("电话 138 1234 5678"));
        assertEquals("{\"phone\":\"138****5678\"}", SensitiveDataSanitizer.sanitize("{\"phone\":13812345678}"));
    }

    @Test
    @DisplayName("身份证校验通过才掩码，校验不通过原样返回")
    void masksOnlyValidIdCard() {
        assertEquals("证件 110***********002X", SensitiveDataSanitizer.sanitize("证件 " + VALID_ID_CARD));
        assertEquals("证件 " + INVALID_ID_CARD, SensitiveDataSanitizer.sanitize("证件 " + INVALID_ID_CARD));
    }

    @Test
    @DisplayName("银行卡 Luhn 通过才掩码，不通过原样返回")
    void masksOnlyLuhnValidBankCard() {
        assertEquals("卡号 622************3446", SensitiveDataSanitizer.sanitize("卡号 " + VALID_BANK_CARD));
        assertEquals("卡号 " + INVALID_BANK_CARD, SensitiveDataSanitizer.sanitize("卡号 " + INVALID_BANK_CARD));
    }

    @Test
    @DisplayName("JSON 里人脸/抓拍图片字段整条丢弃，业务字段保留")
    void dropsImageUrlFieldInJson() {
        String json = "{\"name\":\"1号楼烟感\",\"count\":3,\"faceUrl\":\"http://host/face/a.jpg\",\"snapUrl\":\"http://host/x/b.png\"}";
        assertEquals("{\"name\":\"1号楼烟感\",\"count\":3}", SensitiveDataSanitizer.sanitize(json));
    }

    @Test
    @DisplayName("JSON 字符串值里的手机号走值规则掩码，字段名保留")
    void masksPhoneInsideJsonValue() {
        assertEquals("{\"phone\":\"138****5678\"}", SensitiveDataSanitizer.sanitize("{\"phone\":\"13812345678\"}"));
    }

    @Test
    @DisplayName("值路径含 /face/ 或 /upload/ 的图片 URL 即使字段名普通也丢弃")
    void dropsImageUrlByValuePath() {
        String json = "{\"name\":\"抓拍\",\"img\":\"http://host/upload/pic.jpg?x=1\",\"url\":\"http://host/page/detail\"}";
        assertEquals("{\"name\":\"抓拍\",\"url\":\"http://host/page/detail\"}", SensitiveDataSanitizer.sanitize(json));
    }

    @Test
    @DisplayName("设备名/菜名/编号/时间戳/坐标/统计数字/金额不被误伤")
    void keepsBusinessFields() {
        String json = "{\"name\":\"清蒸鲈鱼\",\"code\":\"MH-001\",\"serial\":\"10579000000\",\"ts\":1700000000000,"
                + "\"lng\":121.4737,\"lat\":31.2304,\"count\":10579,\"amount\":12800,\"deviceName\":\"1号楼门禁\"}";
        assertEquals(json, SensitiveDataSanitizer.sanitize(json));
    }

    @Test
    @DisplayName("非 JSON 文本整体走值规则，null 与空串原样返回")
    void handlesPlainTextAndNull() {
        assertNull(SensitiveDataSanitizer.sanitize(null));
        assertEquals("", SensitiveDataSanitizer.sanitize(""));
        assertEquals("没有敏感信息", SensitiveDataSanitizer.sanitize("没有敏感信息"));
        assertTrue(SensitiveDataSanitizer.sanitize("13812345678").contains("****"));
        assertFalse(SensitiveDataSanitizer.sanitize("13812345678").contains("13812345678"));
    }

    @Test
    @DisplayName("不是合法 JSON 但以 { 开头的文本按纯文本处理，不抛异常")
    void invalidJsonFallsBackToPlainText() {
        assertEquals("{坏的 138****5678", SensitiveDataSanitizer.sanitize("{坏的 13812345678"));
    }
}
