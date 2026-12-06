package com.crane.modules.auth.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 微信服务单元测试：锁定手机号换取请求的报文形态。
 * Spring Framework 6.1+ 的 RestTemplate 默认发送 chunked 请求（无 Content-Length），
 * 微信接口会返回 412 Precondition Failed，因此请求必须显式携带 Content-Length。
 */
class WechatServiceTest {

    private final WechatService service = new WechatService();

    @Test
    void 手机号请求显式携带ContentLength() {
        HttpEntity<String> request = service.buildPhoneRequest("code-abc");

        assertEquals("{\"code\":\"code-abc\"}", request.getBody());
        assertEquals(MediaType.APPLICATION_JSON, request.getHeaders().getContentType());
        assertEquals(
                (long) "{\"code\":\"code-abc\"}".getBytes(StandardCharsets.UTF_8).length,
                request.getHeaders().getContentLength());
    }
}
