package com.crane.modules.sms.service;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 短信通知服务单元测试：事件开关、收件人解析、模板参数与去重。
 * 直接使用同步 Executor，避免测试依赖线程池。
 */
@ExtendWith(MockitoExtension.class)
class SmsNotifyServiceTest {

    @Mock
    private SystemConfigService configService;
    @Mock
    private SmsSender smsSender;
    @Mock
    private NotificationRecordMapper notificationRecordMapper;
    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private StaffMapper staffMapper;
    @Mock
    private VehicleMapper vehicleMapper;
    @Mock
    private CustomerMapper customerMapper;
    @Mock
    private CustomerContactMapper customerContactMapper;
    @Mock
    private DemandOrderMapper demandOrderMapper;

    private final Map<String, String> config = new HashMap<>();
    private SmsNotifyService service;

    @BeforeEach
    void setUp() {
        config.clear();
        service = new SmsNotifyService(configService, smsSender, Runnable::run,
                notificationRecordMapper, sysUserMapper, staffMapper, vehicleMapper,
                customerMapper, customerContactMapper, demandOrderMapper);
        lenient().when(configService.getOrDefault(anyString(), anyString()))
                .thenAnswer(inv -> config.getOrDefault(inv.getArgument(0), inv.getArgument(1)));
        lenient().when(configService.getInt(anyString(), anyInt()))
                .thenAnswer(inv -> {
                    String value = config.get(inv.getArgument(0));
                    return value == null || value.isBlank()
                            ? (int) inv.getArgument(1) : Integer.parseInt(value);
                });
        lenient().when(smsSender.send(any())).thenReturn(new SmsSender.Result(true, true, "OK"));
    }

    @Test
    void 总开关关闭时不发送() {
        service.onDemandCreated(customerDemand(), 9L);

        verifyNoInteractions(smsSender);
        verifyNoInteractions(notificationRecordMapper);
    }

    @Test
    void 客户下单通知配置的管理员() {
        config.put("sms.enabled", "true");
        config.put("sms.tpl.demand_created", "TPL_DEMAND");
        when(sysUserMapper.selectList(any())).thenReturn(List.of(admin(1L, "13800000000")));
        Customer customer = new Customer();
        customer.setId(5L);
        customer.setName("济南澳海炭素");
        when(customerMapper.selectById(5L)).thenReturn(customer);

        service.onDemandCreated(customerDemand(), 9L);

        ArgumentCaptor<SmsSender.Message> captor = ArgumentCaptor.forClass(SmsSender.Message.class);
        verify(smsSender).send(captor.capture());
        assertEquals("13800000000", captor.getValue().phone());
        assertEquals("TPL_DEMAND", captor.getValue().templateId());
        assertTrue(captor.getValue().params().contains("XQ202612060001"));
        assertTrue(captor.getValue().content().contains("济南澳海炭素"));
        verify(notificationRecordMapper).insert(any(NotificationRecord.class));
    }

    @Test
    void 工单下发提醒司机接单() {
        config.put("sms.enabled", "true");
        config.put("sms.tpl.order_dispatched", "TPL_DISPATCH");
        Staff staff = new Staff();
        staff.setId(2L);
        staff.setName("张三");
        staff.setPhone("13800000002");
        when(staffMapper.selectById(2L)).thenReturn(staff);
        Customer customer = new Customer();
        customer.setId(5L);
        customer.setName("济南澳海炭素");
        customer.setPhone("13900000005");
        when(customerMapper.selectById(5L)).thenReturn(customer);

        service.onOrderDispatched(order(), 9L);

        ArgumentCaptor<SmsSender.Message> captor = ArgumentCaptor.forClass(SmsSender.Message.class);
        verify(smsSender).send(captor.capture());
        assertEquals("13800000002", captor.getValue().phone());
        assertTrue(captor.getValue().content().contains("请及时接单"));
        assertTrue(captor.getValue().params().contains("13900000005"));
    }

    @Test
    void 司机接单通知客户并携带司机信息() {
        config.put("sms.enabled", "true");
        config.put("sms.tpl.order_accepted", "TPL_ACCEPT");
        WorkOrder order = order();
        order.setContactId(7L);
        CustomerContact contact = new CustomerContact();
        contact.setId(7L);
        contact.setCustomerId(5L);
        contact.setPhone("13900000007");
        when(customerContactMapper.selectById(7L)).thenReturn(contact);
        Staff staff = new Staff();
        staff.setId(2L);
        staff.setName("张三");
        staff.setPhone("13800000002");
        when(staffMapper.selectById(2L)).thenReturn(staff);
        Vehicle vehicle = new Vehicle();
        vehicle.setId(3L);
        vehicle.setPlateNo("鲁A12345");
        when(vehicleMapper.selectById(3L)).thenReturn(vehicle);

        service.onOrderAccepted(order, 9L);

        ArgumentCaptor<SmsSender.Message> captor = ArgumentCaptor.forClass(SmsSender.Message.class);
        verify(smsSender).send(captor.capture());
        assertEquals("13900000007", captor.getValue().phone());
        assertEquals("TPL_ACCEPT", captor.getValue().templateId());
        assertTrue(captor.getValue().params().contains("张三"));
        assertTrue(captor.getValue().params().contains("鲁A12345"));
        assertTrue(captor.getValue().params().contains("钢结构吊装"));
        assertTrue(captor.getValue().params().contains("平阴县某工地"));
        assertTrue(captor.getValue().content().contains("接单成功"));
    }

    @Test
    void 同事件重复触发时去重不重复发送() {
        config.put("sms.enabled", "true");
        when(sysUserMapper.selectList(any())).thenReturn(List.of(admin(1L, "13800000000")));
        when(notificationRecordMapper.insert(any(NotificationRecord.class)))
                .thenThrow(new DuplicateKeyException("dup"));

        service.onDemandCreated(customerDemand(), 9L);

        verify(smsSender, never()).send(any());
    }

    @Test
    void 事件开关关闭时不发送() {
        config.put("sms.enabled", "true");
        config.put("sms.event.order_accepted", "false");

        service.onOrderAccepted(order(), 9L);

        verifyNoInteractions(smsSender);
    }

    private DemandOrder customerDemand() {
        DemandOrder demand = new DemandOrder();
        demand.setId(1L);
        demand.setSource("CUSTOMER_MP");
        demand.setCustomerId(5L);
        demand.setDemandNo("XQ202612060001");
        demand.setAddress("平阴县某工地");
        demand.setExpectedStartAt(LocalDateTime.now().plusDays(1));
        return demand;
    }

    private WorkOrder order() {
        WorkOrder order = new WorkOrder();
        order.setId(10L);
        order.setOrderNo("GD202612060010");
        order.setName("钢结构吊装");
        order.setCustomerId(5L);
        order.setStaffId(2L);
        order.setVehicleId(3L);
        order.setAddress("平阴县某工地");
        order.setExpectedStartAt(LocalDateTime.now().plusDays(1));
        return order;
    }

    private SysUser admin(Long id, String phone) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setPhone(phone);
        user.setRoleId(1L);
        user.setStatus("ACTIVE");
        return user;
    }
}
