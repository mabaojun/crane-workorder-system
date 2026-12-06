package com.crane.modules.sms.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crane.modules.customer.entity.Customer;
import com.crane.modules.customer.entity.CustomerContact;
import com.crane.modules.customer.mapper.CustomerContactMapper;
import com.crane.modules.customer.mapper.CustomerMapper;
import com.crane.modules.demand.entity.DemandOrder;
import com.crane.modules.demand.mapper.DemandOrderMapper;
import com.crane.modules.notify.entity.NotificationRecord;
import com.crane.modules.notify.mapper.NotificationRecordMapper;
import com.crane.modules.sms.sender.SmsSender;
import com.crane.modules.staff.entity.Staff;
import com.crane.modules.staff.entity.Vehicle;
import com.crane.modules.staff.mapper.StaffMapper;
import com.crane.modules.staff.mapper.VehicleMapper;
import com.crane.modules.system.entity.SysUser;
import com.crane.modules.system.mapper.SysUserMapper;
import com.crane.modules.system.service.SystemConfigService;
import com.crane.modules.workorder.entity.WorkOrder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 短信通知服务：客户下单提醒管理员、工单下发提醒司机、接单成功通知客户。
 * 所有发送均为「事务提交后异步执行」，失败只落通知记录，不影响业务主流程。
 * 开关、收件人、模板、通道与限额全部读取 sys_config，可在后台修改并实时生效。
 */
@Slf4j
@Service
public class SmsNotifyService {

    public static final String EVENT_DEMAND_CREATED = "sms.event.demand_created";
    public static final String EVENT_ORDER_DISPATCHED = "sms.event.order_dispatched";
    public static final String EVENT_ORDER_ACCEPTED = "sms.event.order_accepted";

    private static final DateTimeFormatter NO_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final SystemConfigService configService;
    private final SmsSender smsSender;
    private final Executor smsExecutor;
    private final NotificationRecordMapper notificationRecordMapper;
    private final SysUserMapper sysUserMapper;
    private final StaffMapper staffMapper;
    private final VehicleMapper vehicleMapper;
    private final CustomerMapper customerMapper;
    private final CustomerContactMapper customerContactMapper;
    private final DemandOrderMapper demandOrderMapper;

    public SmsNotifyService(SystemConfigService configService,
                            SmsSender smsSender,
                            @Qualifier("smsExecutor") Executor smsExecutor,
                            NotificationRecordMapper notificationRecordMapper,
                            SysUserMapper sysUserMapper,
                            StaffMapper staffMapper,
                            VehicleMapper vehicleMapper,
                            CustomerMapper customerMapper,
                            CustomerContactMapper customerContactMapper,
                            DemandOrderMapper demandOrderMapper) {
        this.configService = configService;
        this.smsSender = smsSender;
        this.smsExecutor = smsExecutor;
        this.notificationRecordMapper = notificationRecordMapper;
        this.sysUserMapper = sysUserMapper;
        this.staffMapper = staffMapper;
        this.vehicleMapper = vehicleMapper;
        this.customerMapper = customerMapper;
        this.customerContactMapper = customerContactMapper;
        this.demandOrderMapper = demandOrderMapper;
    }

    /** 客户提报需求单：通知配置的管理员手机号 */
    public void onDemandCreated(DemandOrder demand, Long operatorId) {
        if (demand == null || !"CUSTOMER_MP".equals(demand.getSource())) {
            return;
        }
        afterCommit(() -> doDemandCreated(demand, operatorId));
    }

    /** 工单下发（直建 / 派单 / 重新派单）：提醒司机接单 */
    public void onOrderDispatched(WorkOrder order, Long operatorId) {
        if (order == null || order.getStaffId() == null) {
            return;
        }
        afterCommit(() -> doOrderDispatched(order, operatorId));
    }

    /** 司机接单：把工单与司机信息通知下单客户 */
    public void onOrderAccepted(WorkOrder order, Long operatorId) {
        if (order == null) {
            return;
        }
        afterCommit(() -> doOrderAccepted(order, operatorId));
    }

    // ==================== 事件实现 ====================

    private void doDemandCreated(DemandOrder demand, Long operatorId) {
        if (!masterEnabled() || !eventEnabled(EVENT_DEMAND_CREATED)) {
            return;
        }
        List<SysUser> admins = adminRecipients();
        if (admins.isEmpty()) {
            log.warn("客户下单短信未发送：未找到可用管理员手机号 demandId={}", demand.getId());
            return;
        }
        Customer customer = demand.getCustomerId() == null
                ? null : customerMapper.selectById(demand.getCustomerId());
        String customerName = customer == null ? "客户" : safe(customer.getName());
        String time = fmt(demand.getExpectedStartAt());
        String contactPhone = safe(demand.getContactPhone());
        String content = "客户下单：" + customerName + " 提交需求 " + safe(demand.getDemandNo())
                + "，联系电话 " + contactPhone + "，地址 " + safe(demand.getAddress()) + "，期望 " + time;
        List<String> params = List.of(param(customerName), param(demand.getDemandNo()),
                param(contactPhone), param(demand.getAddress()), time);
        String template = template("sms.tpl.demand_created");
        for (SysUser admin : admins) {
            sendOne(demand.getId(), null, "DEMAND", "DEMAND_CREATED", "ADMIN",
                    admin.getId(), admin.getPhone(), content, template, params, operatorId,
                    "SMS:DEMAND_CREATED:" + demand.getId() + ":ADMIN:" + admin.getId());
        }
    }

    private void doOrderDispatched(WorkOrder order, Long operatorId) {
        if (!masterEnabled() || !eventEnabled(EVENT_ORDER_DISPATCHED)) {
            return;
        }
        Staff staff = staffMapper.selectById(order.getStaffId());
        if (staff == null || blank(staff.getPhone())) {
            log.warn("工单下发短信未发送：司机手机号缺失 orderId={} staffId={}",
                    order.getId(), order.getStaffId());
            return;
        }
        Customer customer = order.getCustomerId() == null
                ? null : customerMapper.selectById(order.getCustomerId());
        String customerName = customer == null ? "客户" : safe(customer.getName());
        String customerPhone = safe(customerPhone(order));
        String time = fmt(order.getExpectedStartAt());
        String content = "工单下发：" + safe(order.getOrderNo()) + " " + safe(order.getName())
                + "，客户 " + customerName + "（" + customerPhone + "），地址 " + safe(order.getAddress())
                + "，计划 " + time + "，请及时接单";
        List<String> params = List.of(param(order.getOrderNo()), param(order.getName()),
                param(customerName), param(customerPhone), param(order.getAddress()), time);
        String template = template("sms.tpl.order_dispatched");
        sendOne(order.getId(), order.getId(), "ORDER", "DISPATCHED", "DRIVER",
                staff.getId(), staff.getPhone(), content, template, params, operatorId,
                "SMS:DISPATCHED:" + order.getId() + ":DRIVER:" + staff.getId());
    }

    private void doOrderAccepted(WorkOrder order, Long operatorId) {
        if (!masterEnabled() || !eventEnabled(EVENT_ORDER_ACCEPTED)) {
            return;
        }
        if (order.getCustomerId() == null) {
            log.warn("接单短信未发送：工单无客户 orderId={}", order.getId());
            return;
        }
        String phone = customerPhone(order);
        if (blank(phone)) {
            log.warn("接单短信未发送：客户手机号缺失 orderId={}", order.getId());
            return;
        }
        Staff staff = order.getStaffId() == null ? null : staffMapper.selectById(order.getStaffId());
        Vehicle vehicle = order.getVehicleId() == null ? null : vehicleMapper.selectById(order.getVehicleId());
        String driverName = staff == null ? "司机" : safe(staff.getName());
        String driverPhone = staff == null ? "-" : safe(staff.getPhone());
        String plateNo = vehicle == null ? "未派车" : safe(vehicle.getPlateNo());
        String time = fmt(order.getExpectedStartAt());
        String content = "接单成功：" + safe(order.getOrderNo()) + " " + safe(order.getName())
                + "，司机 " + driverName + "（" + driverPhone + "），车辆 " + plateNo
                + "，地址 " + safe(order.getAddress()) + "，计划 " + time;
        List<String> params = List.of(param(order.getOrderNo()), param(order.getName()),
                param(driverName), param(driverPhone), param(plateNo),
                param(order.getAddress()), time);
        String template = template("sms.tpl.order_accepted");
        sendOne(order.getId(), order.getId(), "ORDER", "ACCEPTED", "CUSTOMER",
                order.getCustomerId(), phone, content, template, params, operatorId,
                "SMS:ACCEPTED:" + order.getId() + ":CUSTOMER:" + order.getCustomerId());
    }

    // ==================== 发送与记录 ====================

    private void sendOne(Long bizId, Long orderId, String bizType, String node,
                         String receiverType, Long receiverId, String phone, String content,
                         String templateId, List<String> params, Long operatorId, String dedupKey) {
        if (receiverId == null || blank(phone)) {
            log.warn("短信跳过：接收人或手机号缺失 node={} bizId={}", node, bizId);
            return;
        }
        if (!withinLimits()) {
            log.warn("短信跳过：已超过发送限额 node={} bizId={}", node, bizId);
            return;
        }
        NotificationRecord record = buildRecord(bizId, orderId, bizType, node, receiverType,
                receiverId, phone, content, templateId, operatorId, dedupKey);
        try {
            notificationRecordMapper.insert(record);
        } catch (DuplicateKeyException e) {
            log.info("短信去重跳过 dedupKey={}", dedupKey);
            return;
        }

        int maxRetry = Math.min(configService.getInt("notification.sms_retry_max", 2), 3);
        int attempts = 0;
        SmsSender.Result result = null;
        try {
            for (int i = 0; i <= maxRetry; i++) {
                attempts = i;
                result = smsSender.send(new SmsSender.Message(phone, templateId, params, content));
                if (result.success()) {
                    break;
                }
                if (i < maxRetry) {
                    sleep(300L * (i + 1));
                }
            }
        } catch (Exception e) {
            log.warn("短信通道调用异常 node={} phone={}: {}", node, mask(phone), e.getMessage());
            result = new SmsSender.Result(false, true, "短信通道调用异常：" + e.getMessage());
        }
        boolean success = result != null && result.success();
        record.setSendStatus(success ? "SUCCESS" : "FAILED");
        record.setRetryCount(attempts);
        record.setSentAt(LocalDateTime.now());
        record.setIsBillable(result != null && result.billable() ? 1 : 0);
        record.setFailReason(success
                ? (result.billable() ? null : "模拟发送（未计费）")
                : truncate(result == null ? "未知错误" : result.message(), 255));
        notificationRecordMapper.updateById(record);
        log.info("短信通知已处理 node={} receiver={} phone={} success={}",
                node, receiverType, mask(phone), success);
    }

    private boolean withinLimits() {
        int dailyLimit = configService.getInt("notification.sms_daily_limit", 200);
        if (dailyLimit > 0 && countBillableSince(LocalDate.now().atStartOfDay()) >= dailyLimit) {
            return false;
        }
        int monthlyLimit = configService.getInt("notification.sms_monthly_limit", 3000);
        return monthlyLimit <= 0
                || countBillableSince(LocalDate.now().withDayOfMonth(1).atStartOfDay()) < monthlyLimit;
    }

    private long countBillableSince(LocalDateTime since) {
        Long count = notificationRecordMapper.selectCount(new LambdaQueryWrapper<NotificationRecord>()
                .eq(NotificationRecord::getChannel, "SMS")
                .eq(NotificationRecord::getIsBillable, 1)
                .in(NotificationRecord::getSendStatus, "SUCCESS", "UNKNOWN")
                .ge(NotificationRecord::getSentAt, since));
        return count == null ? 0 : count;
    }

    private NotificationRecord buildRecord(Long bizId, Long orderId, String bizType, String node,
                                           String receiverType, Long receiverId, String phone,
                                           String content, String templateId, Long operatorId,
                                           String dedupKey) {
        NotificationRecord record = new NotificationRecord();
        record.setNotifyNo("NT" + LocalDateTime.now().format(NO_FORMAT)
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000)));
        record.setDedupKey(dedupKey);
        record.setBizType(bizType);
        record.setBizId(bizId);
        record.setOrderId(orderId);
        record.setReceiverType(receiverType);
        record.setReceiverId(receiverId);
        record.setReceiverPhone(phone);
        record.setNotifyNode(node);
        record.setChannel("SMS");
        record.setTemplateCode(blank(templateId) ? node : templateId);
        record.setContent(truncate(content, 1000));
        record.setSendStatus("PENDING");
        record.setRetryCount(0);
        record.setIsBillable(0);
        record.setCreatedBy(operatorId);
        return record;
    }

    // ==================== 收件人 / 配置 ====================

    /** 管理员收件人：优先 sms.admin_phones，留空时取全部启用管理员 */
    private List<SysUser> adminRecipients() {
        String raw = configService.getOrDefault("sms.admin_phones", "").trim();
        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getRoleId, 1L)
                .eq(SysUser::getStatus, "ACTIVE");
        if (!raw.isBlank()) {
            List<String> phones = Arrays.stream(raw.split("[,，;；\\s]+"))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
            if (phones.isEmpty()) {
                return List.of();
            }
            wrapper.in(SysUser::getPhone, phones);
        }
        return sysUserMapper.selectList(wrapper);
    }

    /** 接单短信收件人：工单联系人 > 需求单提报电话 > 客户档案电话 */
    private String customerPhone(WorkOrder order) {
        if (order.getContactId() != null) {
            CustomerContact contact = customerContactMapper.selectById(order.getContactId());
            if (contact != null && !blank(contact.getPhone())) {
                return contact.getPhone();
            }
        }
        if (order.getDemandId() != null) {
            DemandOrder demand = demandOrderMapper.selectById(order.getDemandId());
            if (demand != null && !blank(demand.getContactPhone())) {
                return demand.getContactPhone();
            }
        }
        Customer customer = customerMapper.selectById(order.getCustomerId());
        return customer == null ? null : customer.getPhone();
    }

    private boolean masterEnabled() {
        return "true".equalsIgnoreCase(configService.getOrDefault("sms.enabled", "false"));
    }

    private boolean eventEnabled(String key) {
        return "true".equalsIgnoreCase(configService.getOrDefault(key, "true"));
    }

    private String template(String key) {
        return configService.getOrDefault(key, "").trim();
    }

    // ==================== 异步 / 工具 ====================

    private void afterCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(task);
                }
            });
        } else {
            submit(task);
        }
    }

    private void submit(Runnable task) {
        try {
            smsExecutor.execute(() -> {
                try {
                    task.run();
                } catch (Exception e) {
                    log.error("短信通知任务执行异常", e);
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("短信发送队列已满，跳过本次通知");
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String fmt(LocalDateTime time) {
        return time == null ? "-" : time.format(TIME_FORMAT);
    }

    /** 腾讯云模板变量长度有限，参数统一截断到 20 字，避免长地址导致发送失败 */
    private static String param(String value) {
        String text = safe(value);
        return text.length() <= 20 ? text : text.substring(0, 19) + "…";
    }

    private static String safe(String value) {
        return blank(value) ? "-" : value.trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String mask(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
