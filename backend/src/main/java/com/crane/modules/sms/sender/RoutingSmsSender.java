package com.crane.modules.sms.sender;

import com.crane.modules.system.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 短信发送路由：mock 模式只记录日志不产生费用；否则按 sms.provider 选择真实通道。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RoutingSmsSender implements SmsSender {

    private final SystemConfigService configService;
    private final TencentSmsSender tencentSmsSender;

    @Override
    public Result send(Message message) {
        if ("true".equalsIgnoreCase(configService.getOrDefault("sms.mock", "true"))) {
            log.info("[SMS-MOCK] phone={} template={} params={} content={}",
                    mask(message.phone()), message.templateId(), message.params(), message.content());
            return new Result(true, false, "MOCK");
        }
        String provider = configService.getOrDefault("sms.provider", "tencent").trim();
        if ("tencent".equalsIgnoreCase(provider)) {
            return tencentSmsSender.send(message);
        }
        return new Result(false, true, "不支持的短信通道：" + provider);
    }

    static String mask(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
