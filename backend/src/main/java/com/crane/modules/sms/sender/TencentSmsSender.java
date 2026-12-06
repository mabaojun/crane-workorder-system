package com.crane.modules.sms.sender;

import com.crane.modules.system.service.SystemConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 腾讯云短信（SendSms 2021-01-11）通道，TC3-HMAC-SHA256 签名。
 * 凭据、SdkAppId、签名与模板均来自后台 sys_config，未配置时直接失败并给出可操作提示。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TencentSmsSender {

    private static final String HOST = "sms.tencentcloudapi.com";
    private static final String SERVICE = "sms";
    private static final String ACTION = "SendSms";
    private static final String VERSION = "2021-01-11";
    private static final String CONTENT_TYPE = "application/json; charset=utf-8";

    private final SystemConfigService configService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RestTemplate restTemplate = new RestTemplate();

    public SmsSender.Result send(SmsSender.Message message) {
        String secretId = config("sms.tencent.secret_id");
        String secretKey = config("sms.tencent.secret_key");
        String appId = config("sms.tencent.sdk_app_id");
        String signName = config("sms.tencent.sign_name");
        String region = configService.getOrDefault("sms.tencent.region", "ap-guangzhou");
        if (blank(secretId) || blank(secretKey) || blank(appId) || blank(signName)) {
            return new SmsSender.Result(false, false,
                    "腾讯云短信未配置完整（SecretId/SecretKey/SdkAppId/SignName）");
        }
        if (blank(message.templateId())) {
            return new SmsSender.Result(false, false, "短信模板未配置");
        }
        String phone = normalizePhone(message.phone());
        if (phone == null) {
            return new SmsSender.Result(false, false, "手机号格式不正确：" + message.phone());
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("PhoneNumberSet", List.of(phone));
            body.put("SmsSdkAppId", appId);
            body.put("SignName", signName);
            body.put("TemplateId", message.templateId());
            if (message.params() != null && !message.params().isEmpty()) {
                body.put("TemplateParamSet", message.params());
            }
            String payload = objectMapper.writeValueAsString(body);
            long timestamp = Instant.now().getEpochSecond();
            String date = Instant.ofEpochSecond(timestamp).atZone(ZoneOffset.UTC).toLocalDate().toString();
            String authorization = buildAuthorization(secretId, secretKey, timestamp, date, payload);

            HttpHeaders headers = new HttpHeaders();
            // 必须与签名里的 canonical header 完全一致，不能交给 MediaType 重新格式化
            headers.set("Content-Type", CONTENT_TYPE);
            headers.set("X-TC-Action", ACTION);
            headers.set("X-TC-Version", VERSION);
            headers.set("X-TC-Timestamp", String.valueOf(timestamp));
            headers.set("X-TC-Region", region);
            headers.set("Authorization", authorization);
            // Spring 6.1+ 默认 chunked，部分云厂商会拒绝无 Content-Length 的 POST，这里显式带上
            headers.setContentLength(payload.getBytes(StandardCharsets.UTF_8).length);

            String resp = restTemplate.postForObject(
                    "https://" + HOST + "/", new HttpEntity<>(payload, headers), String.class);
            return parseResponse(resp);
        } catch (RestClientException e) {
            log.warn("腾讯云短信请求失败: {}", e.getMessage());
            return new SmsSender.Result(false, true, "短信通道请求失败：" + e.getMessage());
        } catch (Exception e) {
            log.warn("腾讯云短信发送异常: {}", e.getMessage());
            return new SmsSender.Result(false, true, "短信发送异常：" + e.getMessage());
        }
    }

    /** TC3-HMAC-SHA256 签名（包级可见便于单测校验结构） */
    String buildAuthorization(String secretId, String secretKey, long timestamp, String date,
                              String payload) throws Exception {
        String canonicalHeaders = "content-type:" + CONTENT_TYPE + "\nhost:" + HOST + "\n";
        String signedHeaders = "content-type;host";
        String canonicalRequest = "POST\n/\n\n" + canonicalHeaders + "\n" + signedHeaders + "\n"
                + sha256Hex(payload);
        String credentialScope = date + "/" + SERVICE + "/tc3_request";
        String stringToSign = "TC3-HMAC-SHA256\n" + timestamp + "\n" + credentialScope + "\n"
                + sha256Hex(canonicalRequest);

        byte[] kDate = hmacSha256(("TC3" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        byte[] kService = hmacSha256(kDate, SERVICE);
        byte[] kSigning = hmacSha256(kService, "tc3_request");
        String signature = hex(hmacSha256(kSigning, stringToSign));
        return "TC3-HMAC-SHA256 Credential=" + secretId + "/" + credentialScope
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;
    }

    private SmsSender.Result parseResponse(String resp) throws Exception {
        if (blank(resp)) {
            return new SmsSender.Result(false, true, "短信通道返回为空");
        }
        Map<?, ?> root = objectMapper.readValue(resp, Map.class);
        Object responseValue = root.get("Response");
        if (!(responseValue instanceof Map<?, ?> response)) {
            return new SmsSender.Result(false, true, "短信通道返回格式异常");
        }
        if (response.get("Error") instanceof Map<?, ?> error) {
            return new SmsSender.Result(false, true,
                    "短信发送失败：" + str(error.get("Code")) + " " + str(error.get("Message")));
        }
        Object statusesValue = response.get("SendStatusSet");
        if (!(statusesValue instanceof List<?> statuses) || statuses.isEmpty()) {
            return new SmsSender.Result(false, true, "短信通道未返回发送状态");
        }
        Object first = statuses.get(0);
        if (!(first instanceof Map<?, ?> status)) {
            return new SmsSender.Result(false, true, "短信通道发送状态格式异常");
        }
        String code = str(status.get("Code"));
        if ("Ok".equalsIgnoreCase(code)) {
            return new SmsSender.Result(true, true, "OK");
        }
        return new SmsSender.Result(false, true,
                "短信发送失败：" + code + " " + str(status.get("Message")));
    }

    /** 中国大陆 11 位手机号统一补 +86；已带国家码的原样保留 */
    static String normalizePhone(String phone) {
        if (phone == null) {
            return null;
        }
        String value = phone.replaceAll("[^0-9+]", "");
        if (value.startsWith("+86") && value.length() == 14) {
            return value;
        }
        if (value.matches("^1\\d{10}$")) {
            return "+86" + value;
        }
        if (value.startsWith("+") && value.length() > 8) {
            return value;
        }
        return null;
    }

    private String config(String key) {
        return configService.getOrDefault(key, "").trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static byte[] hmacSha256(byte[] key, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(String value) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return hex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
