package com.crane.modules.sms.sender;

import java.util.List;

/**
 * 短信发送通道抽象：业务侧只关心「发给谁、用哪个模板、参数是什么」，
 * 真实通道（腾讯云 / 模拟）由实现决定，便于后续替换供应商。
 */
public interface SmsSender {

    /** 一条待发送短信 */
    record Message(String phone, String templateId, List<String> params, String content) {
    }

    /** 发送结果：billable 表示是否应计入短信计费/限额 */
    record Result(boolean success, boolean billable, String message) {
    }

    Result send(Message message);
}
