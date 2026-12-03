package com.crane.modules.stat;

import com.crane.modules.attendance.mapper.AttendanceMapper;
import com.crane.modules.customer.entity.Customer;
import com.crane.modules.customer.mapper.CustomerMapper;
import com.crane.modules.staff.entity.Staff;
import com.crane.modules.staff.entity.Vehicle;
import com.crane.modules.staff.mapper.StaffMapper;
import com.crane.modules.staff.mapper.VehicleMapper;
import com.crane.modules.stat.dto.StatusBoardDtos.BoardVO;
import com.crane.modules.stat.service.StatusBoardService;
import com.crane.modules.workorder.entity.WorkOrder;
import com.crane.modules.workorder.mapper.WorkOrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 状态看板服务单元测试：锁定「人员 / 车辆是否繁忙」的口径，
 * 该口径同时供 PC 工作台与移动端资源卡片使用，避免任一端各自推断。
 */
@ExtendWith(MockitoExtension.class)
class StatusBoardServiceTest {

    @Mock
    private WorkOrderMapper workOrderMapper;
    @Mock
    private StaffMapper staffMapper;
    @Mock
    private VehicleMapper vehicleMapper;
    @Mock
    private CustomerMapper customerMapper;
    @Mock
    private AttendanceMapper attendanceMapper;

    @InjectMocks
    private StatusBoardService service;

    @Test
    void 无工单时人员车辆均空闲() {
        // 第一次查询为当日工单，第二次为活跃工单，均为空
        when(workOrderMapper.selectList(any())).thenReturn(List.of(), List.of());

        Staff staff = new Staff();
        staff.setId(1L);
        staff.setName("张三");
        staff.setPhone("13800000001");
        staff.setPosition("DRIVER");
        staff.setStatus("IDLE");
        when(staffMapper.selectList(any())).thenReturn(List.of(staff));

        Vehicle vehicle = new Vehicle();
        vehicle.setId(2L);
        vehicle.setPlateNo("鲁A12345");
        vehicle.setType("CRANE");
        vehicle.setTonnage(new BigDecimal("25"));
        vehicle.setStatus("IDLE");
        when(vehicleMapper.selectList(any())).thenReturn(List.of(vehicle));

        BoardVO board = service.board(LocalDate.of(2026, 12, 3));

        assertEquals(0, board.getTotalOrders());
        assertEquals(1, board.getStaff().size());
        assertEquals("IDLE", board.getStaff().get(0).getStatus());
        assertNull(board.getStaff().get(0).getCurrentOrder());
        assertEquals(1, board.getVehicles().size());
        assertEquals("鲁A12345", board.getVehicles().get(0).getPlateNo());
        assertEquals("IDLE", board.getVehicles().get(0).getStatus());
    }

    @Test
    void 进行中工单挂到人员与车辆的当前工单() {
        WorkOrder active = new WorkOrder();
        active.setId(10L);
        active.setOrderNo("GD20261203001");
        active.setName("钢结构吊装");
        active.setCustomerId(3L);
        active.setStaffId(1L);
        active.setVehicleId(2L);
        active.setStatus("IN_PROGRESS");
        active.setExpectedStartAt(LocalDateTime.of(2026, 12, 3, 9, 0));
        active.setStartedAt(LocalDateTime.of(2026, 12, 3, 9, 10));
        when(workOrderMapper.selectList(any())).thenReturn(List.of(), List.of(active));

        Customer customer = new Customer();
        customer.setId(3L);
        customer.setName("测试客户");
        when(customerMapper.selectBatchIds(any())).thenReturn(List.of(customer));
        when(attendanceMapper.selectList(any())).thenReturn(List.of());

        Staff staff = new Staff();
        staff.setId(1L);
        staff.setName("张三");
        staff.setPosition("DRIVER");
        staff.setStatus("BUSY");
        when(staffMapper.selectList(any())).thenReturn(List.of(staff));

        Vehicle vehicle = new Vehicle();
        vehicle.setId(2L);
        vehicle.setPlateNo("鲁A12345");
        vehicle.setType("CRANE");
        vehicle.setStatus("BUSY");
        when(vehicleMapper.selectList(any())).thenReturn(List.of(vehicle));

        BoardVO board = service.board(LocalDate.of(2026, 12, 3));

        assertEquals(1, board.getStaff().size());
        assertEquals(10L, board.getStaff().get(0).getCurrentOrder().getId());
        assertTrue(board.getStaff().get(0).getCurrentOrder().isOngoing());
        assertEquals(1, board.getVehicles().size());
        assertEquals(10L, board.getVehicles().get(0).getCurrentOrder().getId());
        assertEquals("测试客户", board.getVehicles().get(0).getCurrentOrder().getCustomerName());
    }
}
