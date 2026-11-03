package com.crane.modules.staff;

import com.crane.common.exception.BizException;
import com.crane.modules.staff.dto.StaffUpsertRequest;
import com.crane.modules.staff.entity.Staff;
import com.crane.modules.staff.mapper.StaffMapper;
import com.crane.modules.staff.service.StaffService;
import com.crane.modules.system.entity.SysUser;
import com.crane.modules.system.mapper.SysUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 员工档案服务单元测试：重复手机号、非法岗位、编号生成、创建账号初始密码。
 */
class StaffServiceTest {

    private StaffMapper staffMapper;
    private SysUserMapper sysUserMapper;
    private StaffService staffService;

    @BeforeEach
    void setUp() {
        staffMapper = mock(StaffMapper.class);
        sysUserMapper = mock(SysUserMapper.class);
        staffService = new StaffService(staffMapper, sysUserMapper, new BCryptPasswordEncoder());
    }

    private StaffUpsertRequest validRequest() {
        StaffUpsertRequest req = new StaffUpsertRequest();
        req.setName("张三");
        req.setPhone("13800000001");
        req.setPosition("DRIVER");
        return req;
    }

    @Test
    void 重复手机号应抛出40004() {
        Staff existing = new Staff();
        existing.setId(1L);
        existing.setDeleted(0);
        when(staffMapper.selectAnyByPhone("13800000001")).thenReturn(existing);
        BizException e = assertThrows(BizException.class, () -> staffService.create(validRequest(), 1L));
        assertEquals(40004, e.getCode());
        assertEquals("手机号已存在", e.getMessage());
    }

    /** 删除后用同一手机号重新添加：应恢复原档案而不是撞唯一索引报 500 */
    @Test
    void 删除后用同一手机号新增应恢复原档案() {
        Staff deleted = new Staff();
        deleted.setId(100L);
        deleted.setPhone("13800000001");
        deleted.setDeleted(1);
        when(staffMapper.selectAnyByPhone("13800000001")).thenReturn(deleted);

        Staff created = staffService.create(validRequest(), 1L);

        assertEquals(100L, created.getId());
        assertEquals(0, created.getDeleted());
        verify(staffMapper).undeleteById(100L);
        verify(staffMapper).updateById(deleted);
        verify(staffMapper, never()).insert(any(Staff.class));
    }

    /** 重新入职时恢复原档案并重新绑定此前被停用的登录账号 */
    @Test
    void 重新入职应恢复被停用账号的可用状态() {
        Staff deleted = new Staff();
        deleted.setId(100L);
        deleted.setPhone("13800000001");
        deleted.setDeleted(1);

        SysUser disabled = new SysUser();
        disabled.setId(9L);
        disabled.setPhone("13800000001");
        disabled.setPassword("$2a$10$abcdefghijklmnopqrstuv");
        disabled.setStatus("DISABLED");
        disabled.setStaffId(null);

        when(staffMapper.selectAnyByPhone("13800000001")).thenReturn(deleted);
        when(sysUserMapper.selectOne(any())).thenReturn(disabled);

        StaffUpsertRequest req = validRequest();
        req.setCreateAccount(true);
        staffService.create(req, 1L);

        assertEquals("ACTIVE", disabled.getStatus());
        assertEquals(100L, disabled.getStaffId());
        verify(sysUserMapper, never()).insert(any(SysUser.class));
    }

    @Test
    void 非法岗位应抛出20008() {
        StaffUpsertRequest req = validRequest();
        req.setPosition("CHEF");
        BizException e = assertThrows(BizException.class, () -> staffService.create(req, 1L));
        assertEquals(20008, e.getCode());
    }

    @Test
    void 员工编号生成非空且符合规则() {
        when(staffMapper.insert(any(Staff.class))).thenAnswer(inv -> {
            inv.getArgument(0, Staff.class).setId(1L);
            return 1;
        });

        Staff staff = staffService.create(validRequest(), 1L);

        assertNotNull(staff.getStaffNo());
        assertTrue(staff.getStaffNo().startsWith("YG"));
        // YG + yyyyMMdd(8) + 4 位序号 = 14 位
        assertEquals(14, staff.getStaffNo().length());
        assertEquals("IDLE", staff.getStatus());
    }

    /** 创建账号并携带合法初始密码时，新账号写入 BCrypt 编码密码而非明文 */
    @Test
    void 创建账号携带初始密码时应写入BCrypt编码密码() {
        when(staffMapper.insert(any(Staff.class))).thenAnswer(inv -> {
            inv.getArgument(0, Staff.class).setId(1L);
            return 1;
        });

        StaffUpsertRequest req = validRequest();
        req.setCreateAccount(true);
        req.setInitialPassword("123456");
        staffService.create(req, 1L);

        ArgumentCaptor<SysUser> captor = ArgumentCaptor.forClass(SysUser.class);
        verify(sysUserMapper).insert(captor.capture());
        String encoded = captor.getValue().getPassword();
        assertNotNull(encoded);
        assertTrue(encoded.startsWith("$2"));
        assertFalse(encoded.contains("123456"));
    }

    /** 删除员工应停用绑定账号并强制下线，避免删档后仍可登录 */
    @Test
    void 删除员工应停用绑定账号并强制下线() {
        Staff staff = new Staff();
        staff.setId(100L);
        staff.setUserId(9L);
        when(staffMapper.selectById(100L)).thenReturn(staff);

        staffService.delete(100L, 1L);

        verify(staffMapper).deleteById(100L);
        verify(sysUserMapper).update(isNull(), any());
    }

    /** 取消管理员权限应真正清空附加角色并强制下线 */
    @Test
    void 取消管理员权限应清空附加角色并强制下线() {
        Staff staff = new Staff();
        staff.setId(100L);
        staff.setUserId(9L);
        staff.setPosition("DRIVER");
        when(staffMapper.selectById(100L)).thenReturn(staff);

        SysUser user = new SysUser();
        user.setId(9L);
        user.setRoleId(2L);
        user.setAdditionalRoleIds("1");
        when(sysUserMapper.selectById(9L)).thenReturn(user);

        StaffUpsertRequest req = validRequest();
        req.setAdminRole(false);
        staffService.update(100L, req, 1L);

        assertNull(user.getAdditionalRoleIds());
        assertNotNull(user.getForceLogoutAt());
        verify(sysUserMapper).update(isNull(), any());
    }

    /** 员工岗位改为司机后，主角色应从管理员调整为司机，并保留管理员附加角色 */
    @Test
    void 岗位改为司机后主角色应调整为司机并保留管理员() {
        Staff staff = new Staff();
        staff.setId(100L);
        staff.setUserId(9L);
        staff.setPosition("EMPLOYEE");
        when(staffMapper.selectById(100L)).thenReturn(staff);

        SysUser user = new SysUser();
        user.setId(9L);
        user.setRoleId(1L);
        user.setAdditionalRoleIds(null);
        when(sysUserMapper.selectById(9L)).thenReturn(user);

        StaffUpsertRequest req = validRequest();
        req.setAdminRole(true);
        staffService.update(100L, req, 1L);

        assertEquals(2L, user.getRoleId());
        assertEquals("1", user.getAdditionalRoleIds());
        assertNotNull(user.getForceLogoutAt());
        verify(sysUserMapper).update(isNull(), any());
    }

    /** 初始密码不足 6 位返回 20002 */
    @Test
    void 初始密码过短应抛出20002() {
        when(staffMapper.insert(any(Staff.class))).thenAnswer(inv -> {
            inv.getArgument(0, Staff.class).setId(1L);
            return 1;
        });

        StaffUpsertRequest req = validRequest();
        req.setCreateAccount(true);
        req.setInitialPassword("123");
        BizException e = assertThrows(BizException.class, () -> staffService.create(req, 1L));

        assertEquals(20002, e.getCode());
        assertEquals("初始密码至少6位", e.getMessage());
    }
}
