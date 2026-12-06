package com.crane.modules.sms.sender;

import com.crane.modules.system.service.SystemConfigService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 腾讯云短信通道单元测试：手机号归一化、TC3 签名头结构与未配置时的失败语义。
 * 真实发送需在后台配置腾讯云凭据与已审核模板。
 */
class TencentSmsSenderTest {

    @Test
    void 手机号统一补国家码() {
        assertEquals("+8613800000000", TencentSmsSender.normalizePhone("13800000000"));
        assertEquals("+8613800000000", TencentSmsSender.normalizePhone("+8613800000000"));
        assertEquals("+8613800000000", TencentSmsSender.normalizePhone("138-0000-0000"));
        assertNull(TencentSmsSender.normalizePhone("12345"));
        assertNull(TencentSmsSender.normalizePhone(null));
    }

    @Test
    void TC3签名头格式正确() throws Exception {
        TencentSmsSender sender = new TencentSmsSender(mock(SystemConfigService.class));

        String authorization = sender.buildAuthorization(
                "AKIDxxxx", "SECRETxxxx", 1700000000L, "2023-11-14", "{\"PhoneNumberSet\":[]}");

        assertTrue(authorization.startsWith(
                "TC3-HMAC-SHA256 Credential=AKIDxxxx/2023-11-14/sms/tc3_request, "
                        + "SignedHeaders=content-type;host, Signature="));
        String signature = authorization.substring(authorization.lastIndexOf("Signature=") + 10);
        assertTrue(signature.matches("[0-9a-f]{64}"));
    }

    @Test
    void 未配置凭据直接返回失败且不计费() {
        SystemConfigService configService = mock(SystemConfigService.class);
        when(configService.getOrDefault(anyString(), anyString())).thenReturn("");
        TencentSmsSender sender = new TencentSmsSender(configService);

        SmsSender.Result result = sender.send(new SmsSender.Message(
                "13800000000", "TPL", List.of("参数"), "测试"));

        assertFalse(result.success());
        assertFalse(result.billable());
        assertTrue(result.message().contains("未配置"));
    }
}
