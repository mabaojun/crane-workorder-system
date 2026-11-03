package com.crane.modules.staff.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.crane.common.exception.BizException;
import com.crane.common.exception.ErrorCode;
import com.crane.common.result.PageResult;
import com.crane.modules.staff.dto.StaffUpsertRequest;
import com.crane.modules.staff.entity.Staff;
import com.crane.modules.staff.mapper.StaffMapper;
import com.crane.modules.system.entity.SysUser;
import com.crane.modules.system.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 员工档案服务：档案增删改查、编号生成、可选顺带创建登录账号。
 * 离职员工以 status = RESIGNED 表达，逻辑删除保留档案。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StaffService {

    /** 员工岗位合法取值（02 §3.3.1） */
    private static final Set<String> POSITIONS = Set.of("DRIVER", "EMPLOYEE");

    /** 员工状态合法取值（02 §3.3.1） */
    private static final Set<String> STATUSES = Set.of("IDLE", "BUSY", "AWAY", "RESIGNED");

    /** 管理员 / 司机角色 id（sys_role 种子数据） */
    private static final long ADMIN_ROLE_ID = 1L;
    private static final long DRIVER_ROLE_ID = 2L;

    private static final DateTimeFormatter NO_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private final StaffMapper staffMapper;
    private final SysUserMapper sysUserMapper;
    private final PasswordEncoder passwordEncoder;

    /**
     * 分页查询（name 模糊 / phone 精确 / status 过滤）。
     * 分页参数校验见 03 §1.4：pageNum 从 1 开始，pageSize 默认 20 上限 100，越界或非正数返回 20003。
     */
    public PageResult<Staff> page(int pageNum, int pageSize, String name, String phone, String status) {
        checkPage(pageNum, pageSize);
        LambdaQueryWrapper<Staff> wrapper = new LambdaQueryWrapper<Staff>()
                .like(name != null && !name.isBlank(), Staff::getName, name)
                .eq(phone != null && !phone.isBlank(), Staff::getPhone, phone)
                .eq(status != null && !status.isBlank(), Staff::getStatus, status)
                .orderByDesc(Staff::getId);
        long total = staffMapper.selectCount(wrapper);
        int offset = (pageNum - 1) * pageSize;
        List<Staff> list = staffMapper.selectList(wrapper.last("LIMIT " + offset + "," + pageSize));
        fillAdminRole(list);
        return PageResult.of(total, list);
    }

    /**
     * 创建员工档案；createAccount=true 或 adminRole=true 时顺带创建 / 关联登录账号。
     * 司机可同时拥有管理员附加角色（一人多角色），登录后在小程序选择身份。
     */
    @Transactional
    public Staff create(StaffUpsertRequest req, Long operatorId) {
        checkPosition(req.getPosition());
        checkStatus(req.getStatus());

        // 唯一索引不区分逻辑删除，必须先看已删除记录，否则插入时直接撞 uk_st_phone / uk_st_id_card
        Staff phoneOwner = staffMapper.selectAnyByPhone(req.getPhone());
        if (phoneOwner != null && !isDeleted(phoneOwner)) {
            throw new BizException(ErrorCode.RESOURCE_STATUS_NOT_ALLOWED, "手机号已存在");
        }
        Staff idCardOwner = req.getIdCard() == null || req.getIdCard().isBlank()
                ? null
                : staffMapper.selectAnyByIdCard(req.getIdCard());
        if (idCardOwner != null && !isDeleted(idCardOwner)) {
            throw new BizException(ErrorCode.RESOURCE_STATUS_NOT_ALLOWED, "身份证号已存在");
        }

        // 命中已删除档案说明是同一人重新入职：恢复原档案，保留历史工单关联
        Staff deleted = isDeleted(phoneOwner) ? phoneOwner : (isDeleted(idCardOwner) ? idCardOwner : null);
        if (deleted != null) {
            return restore(deleted, req, operatorId);
        }

        Staff staff = new Staff();
        staff.setStaffNo(generateStaffNo());
        applyUpsert(staff, req);
        staff.setStatus(defaultStatus(req.getStatus()));
        staff.setCreatedBy(operatorId);
        staff.setUpdatedBy(operatorId);
        insertStaff(staff);

        boolean admin = Boolean.TRUE.equals(req.getAdminRole());
        if (Boolean.TRUE.equals(req.getCreateAccount()) || admin) {
            bindAccount(staff, req.getName(), req.getPhone(),
                    normalizeInitialPassword(req.getInitialPassword()), operatorId, admin);
        }
        staff.setAdminRole(admin);
        return staff;
    }

    /** 恢复已逻辑删除的档案（同手机号 / 身份证重新入职），复用原 id 以保留历史工单关联 */
    private Staff restore(Staff staff, StaffUpsertRequest req, Long operatorId) {
        // MyBatis-Plus 的更新会自动追加 deleted = 0 条件，必须先用原生 SQL 解除逻辑删除
        staffMapper.undeleteById(staff.getId());
        staff.setDeleted(0);
        staff.setStaffNo(generateStaffNo());
        applyUpsert(staff, req);
        staff.setStatus(defaultStatus(req.getStatus()));
        staff.setUpdatedBy(operatorId);
        staffMapper.updateById(staff);

        boolean admin = Boolean.TRUE.equals(req.getAdminRole());
        if (Boolean.TRUE.equals(req.getCreateAccount()) || admin) {
            bindAccount(staff, req.getName(), req.getPhone(),
                    normalizeInitialPassword(req.getInitialPassword()), operatorId, admin);
        }
        staff.setAdminRole(admin);
        return staff;
    }

    private String defaultStatus(String status) {
        return status == null || status.isBlank() ? "IDLE" : status;
    }

    private boolean isDeleted(Staff staff) {
        return staff != null && Integer.valueOf(1).equals(staff.getDeleted());
    }

    /**
     * 更新员工档案（全量字段）。更新登录账号侧姓名时同步昵称，保持双向关联一致。
     */
    @Transactional
    public Staff update(Long id, StaffUpsertRequest req, Long operatorId) {
        Staff staff = staffMapper.selectById(id);
        if (staff == null) {
            throw new BizException(ErrorCode.STAFF_NOT_FOUND);
        }
        checkPosition(req.getPosition());
        checkStatus(req.getStatus());
        checkPhoneUnique(req.getPhone(), id);
        checkIdCardUnique(req.getIdCard(), id);
        applyUpsert(staff, req);
        staff.setUpdatedBy(operatorId);
        staffMapper.updateById(staff);

        // 同步登录账号昵称与预留手机号，保证绑定手机号与档案一致
        SysUser user = staff.getUserId() == null ? null : sysUserMapper.selectById(staff.getUserId());
        if (user != null) {
            user.setNickName(staff.getName());
            user.setPhone(staff.getPhone());
            user.setUpdatedBy(operatorId);
            sysUserMapper.updateById(user);
            // 管理员角色与岗位主角色保持一致（司机兼管理员时主角色为司机，登录可选身份）
            if (Boolean.TRUE.equals(req.getAdminRole())) {
                syncAdminRole(user, staff.getPosition(), true, operatorId);
            } else if (req.getAdminRole() != null) {
                syncAdminRole(user, staff.getPosition(), false, operatorId);
            }
            // 离职即账号失效：停用并强制下线，满足「离职/停用后账号自动失效」
            if ("RESIGNED".equals(staff.getStatus())) {
                disableAccount(user.getId(), operatorId, false);
            }
        } else if (Boolean.TRUE.equals(req.getAdminRole())) {
            // 尚未开通账号的员工直接设为管理员时，顺带创建账号
            bindAccount(staff, staff.getName(), staff.getPhone(),
                    normalizeInitialPassword(req.getInitialPassword()), operatorId, true);
        }
        staff.setAdminRole(Boolean.TRUE.equals(req.getAdminRole()));
        return staff;
    }

    /**
     * 逻辑删除员工档案。同步停用绑定的登录账号并强制下线，避免档案删了账号还能登录。
     */
    @Transactional
    public void delete(Long id, Long operatorId) {
        Staff staff = staffMapper.selectById(id);
        if (staff == null) {
            throw new BizException(ErrorCode.STAFF_NOT_FOUND);
        }
        staffMapper.deleteById(id);
        if (staff.getUserId() != null) {
            disableAccount(staff.getUserId(), operatorId, true);
        }
    }

    /**
     * 员工编号生成：YG + yyyyMMdd + 4 位序号；并发冲突时以时间戳兜底重试一次。
     */
    private String generateStaffNo() {
        String prefix = "YG" + LocalDate.now().format(NO_DATE);
        // 取号必须包含已逻辑删除记录，否则编号回退会撞唯一索引 uk_st_staff_no
        String max = staffMapper.selectMaxStaffNo(prefix);
        int seq = 1;
        if (max != null && max.length() == prefix.length() + 4) {
            seq = Integer.parseInt(max.substring(prefix.length())) + 1;
        }
        if (seq <= 9999) {
            return prefix + String.format("%04d", seq);
        }
        // 序号超限兜底：取毫秒后四位，仍有唯一索引兜底
        return prefix + String.format("%04d", (int) (System.currentTimeMillis() % 10000));
    }

    private void insertStaff(Staff staff) {
        try {
            staffMapper.insert(staff);
        } catch (DuplicateKeyException e) {
            // 唯一键冲突兜底：时间戳后四位重新生成一次
            staff.setStaffNo("YG" + LocalDate.now().format(NO_DATE)
                    + String.format("%04d", (int) (System.currentTimeMillis() % 10000)));
            staffMapper.insert(staff);
        }
    }

    /**
     * 创建或关联登录账号：已有同手机号账号直接关联，否则新建（司机主角色、PENDING_BIND），
     * 并双向回写 staff.userId 与 sys_user.staffId。初始密码仅在新建账号时写入（BCrypt 编码）。
     * admin=true 时赋予管理员角色：司机保留司机主角色并追加管理员附加角色；其他岗位以管理员为主角色。
     */
    private void bindAccount(Staff staff, String name, String phone, String initialPassword,
                             Long operatorId, boolean admin) {
        SysUser user = sysUserMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getPhone, phone));
        if (user == null) {
            user = new SysUser();
            user.setPhone(phone);
            user.setNickName(name);
            if (initialPassword != null) {
                user.setPassword(passwordEncoder.encode(initialPassword));
            }
            if (admin && !"DRIVER".equals(staff.getPosition())) {
                user.setRoleId(ADMIN_ROLE_ID);
            } else {
                user.setRoleId(DRIVER_ROLE_ID);
                if (admin) {
                    user.setAdditionalRoleIds(String.valueOf(ADMIN_ROLE_ID));
                }
            }
            user.setStatus("PENDING_BIND");
            user.setCreatedBy(operatorId);
            user.setUpdatedBy(operatorId);
            sysUserMapper.insert(user);
        } else if (admin) {
            syncAdminRole(user, staff.getPosition(), true, operatorId);
        }
        // 员工被删除时账号已被停用并解绑，重新入职恢复同一账号的可用状态
        boolean dirty = false;
        if ("DISABLED".equals(user.getStatus()) && user.getStaffId() == null) {
            user.setStatus(user.getPassword() == null ? "PENDING_BIND" : "ACTIVE");
            dirty = true;
        }
        if (user.getStaffId() == null || !user.getStaffId().equals(staff.getId())) {
            user.setStaffId(staff.getId());
            dirty = true;
        }
        if (dirty) {
            user.setUpdatedBy(operatorId);
            sysUserMapper.updateById(user);
        }
        staff.setUserId(user.getId());
        staffMapper.updateById(staff);
    }

    /** 批量回填管理员标记（列表展示「管理员」角色） */
    private void fillAdminRole(List<Staff> list) {
        List<Long> userIds = list.stream()
                .map(Staff::getUserId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (userIds.isEmpty()) {
            return;
        }
        Map<Long, SysUser> users = sysUserMapper.selectBatchIds(userIds).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        for (Staff staff : list) {
            SysUser user = staff.getUserId() == null ? null : users.get(staff.getUserId());
            staff.setAdminRole(user != null && hasAdminRole(user));
        }
    }

    /** 是否拥有管理员角色（主角色或附加角色） */
    private boolean hasAdminRole(SysUser user) {
        return Long.valueOf(ADMIN_ROLE_ID).equals(user.getRoleId())
                || parseAdditionalRoles(user).contains(ADMIN_ROLE_ID);
    }

    /**
     * 同步管理员角色与岗位主角色：
     * 司机兼管理员 → 主角色司机 + 附加管理员（小程序登录可选身份）；
     * 非司机岗位的管理员 → 主角色管理员，附加角色不再保留管理员；
     * 回收管理员 → 主角色若为管理员则降级为司机，避免账号失去可用身份。
     */
    private void syncAdminRole(SysUser user, String position, boolean admin, Long operatorId) {
        boolean driverPrimary = "DRIVER".equals(position);
        List<Long> extras = parseAdditionalRoles(user);
        boolean changed = false;

        if (admin) {
            long expectedPrimary = driverPrimary ? DRIVER_ROLE_ID : ADMIN_ROLE_ID;
            if (!Long.valueOf(expectedPrimary).equals(user.getRoleId())) {
                user.setRoleId(expectedPrimary);
                changed = true;
            }
            if (driverPrimary) {
                if (!extras.contains(ADMIN_ROLE_ID)) {
                    extras.add(ADMIN_ROLE_ID);
                    changed = true;
                }
            } else if (extras.remove(ADMIN_ROLE_ID)) {
                changed = true;
            }
        } else {
            if (Long.valueOf(ADMIN_ROLE_ID).equals(user.getRoleId())) {
                user.setRoleId(DRIVER_ROLE_ID);
                changed = true;
            }
            if (extras.remove(ADMIN_ROLE_ID)) {
                changed = true;
            }
        }
        if (!changed) {
            return;
        }
        user.setAdditionalRoleIds(extras.isEmpty() ? null : joinRoleIds(extras));
        // 角色变更后强制下线，让新权限立即生效，避免旧令牌继续以管理员身份操作
        user.setForceLogoutAt(LocalDateTime.now());
        user.setUpdatedBy(operatorId);
        // updateById 会忽略 null 字段，附加角色清空必须用 UpdateWrapper 才能真正写入
        sysUserMapper.update(null, new UpdateWrapper<SysUser>()
                .eq("id", user.getId())
                .set("role_id", user.getRoleId())
                .set("additional_role_ids", user.getAdditionalRoleIds())
                .set("force_logout_at", user.getForceLogoutAt())
                .set("updated_by", operatorId));
    }

    /** 停用登录账号并强制下线；unbindStaff=true 时同步解除员工绑定 */
    private void disableAccount(Long userId, Long operatorId, boolean unbindStaff) {
        UpdateWrapper<SysUser> update = new UpdateWrapper<SysUser>()
                .eq("id", userId)
                .set("status", "DISABLED")
                .set("force_logout_at", LocalDateTime.now())
                .set("updated_by", operatorId);
        if (unbindStaff) {
            update.set("staff_id", null);
        }
        sysUserMapper.update(null, update);
    }

    private List<Long> parseAdditionalRoles(SysUser user) {
        List<Long> ids = new ArrayList<>();
        if (user.getAdditionalRoleIds() == null || user.getAdditionalRoleIds().isBlank()) {
            return ids;
        }
        for (String part : user.getAdditionalRoleIds().split(",")) {
            if (part.isBlank()) {
                continue;
            }
            try {
                ids.add(Long.valueOf(part.trim()));
            } catch (NumberFormatException ignored) {
                // 脏数据忽略，避免影响角色授予
            }
        }
        return ids;
    }

    private String joinRoleIds(List<Long> ids) {
        return ids.stream().distinct().map(String::valueOf).collect(Collectors.joining(","));
    }

    /** 初始密码校验：提供时须不少于 6 位，否则返回 20002；空值视为未设置 */
    private String normalizeInitialPassword(String initialPassword) {
        if (initialPassword == null || initialPassword.isBlank()) {
            return null;
        }
        if (initialPassword.length() < 6) {
            throw new BizException(ErrorCode.PARAM_INVALID, "初始密码至少6位");
        }
        return initialPassword;
    }

    private void applyUpsert(Staff staff, StaffUpsertRequest req) {
        staff.setName(req.getName());
        staff.setPhone(req.getPhone());
        staff.setIdCard(req.getIdCard());
        staff.setPosition(req.getPosition());
        if (req.getStatus() != null && !req.getStatus().isBlank()) {
            staff.setStatus(req.getStatus());
        }
        staff.setLicenseType(req.getLicenseType());
        staff.setSpecialCertNo(req.getSpecialCertNo());
        staff.setSpecialCertPhotoUrl(req.getSpecialCertPhotoUrl());
        staff.setEmergencyName(req.getEmergencyName());
        staff.setEmergencyPhone(req.getEmergencyPhone());
        staff.setHireDate(req.getHireDate());
        staff.setRemark(req.getRemark());
    }

    private void checkPosition(String position) {
        if (!POSITIONS.contains(position)) {
            throw new BizException(ErrorCode.ENUM_INVALID, "岗位取值非法：仅允许 DRIVER、EMPLOYEE");
        }
    }

    private void checkStatus(String status) {
        if (status != null && !status.isBlank() && !STATUSES.contains(status)) {
            throw new BizException(ErrorCode.ENUM_INVALID, "员工状态取值非法");
        }
    }

    private void checkPhoneUnique(String phone, Long excludeId) {
        Staff any = staffMapper.selectAnyByPhone(phone);
        if (any != null && !any.getId().equals(excludeId)) {
            throw new BizException(ErrorCode.RESOURCE_STATUS_NOT_ALLOWED,
                    isDeleted(any) ? "手机号已被已删除人员占用，请用该手机号重新添加以恢复档案" : "手机号已存在");
        }
    }

    private void checkIdCardUnique(String idCard, Long excludeId) {
        if (idCard == null || idCard.isBlank()) {
            return;
        }
        Staff any = staffMapper.selectAnyByIdCard(idCard);
        if (any != null && !any.getId().equals(excludeId)) {
            throw new BizException(ErrorCode.RESOURCE_STATUS_NOT_ALLOWED,
                    isDeleted(any) ? "身份证号已被已删除人员占用，请用该身份证号重新添加以恢复档案" : "身份证号已存在");
        }
    }

    private void checkPage(int pageNum, int pageSize) {
        if (pageNum < 1 || pageSize < 1 || pageSize > 100) {
            throw new BizException(ErrorCode.PAGE_INVALID);
        }
    }
}
