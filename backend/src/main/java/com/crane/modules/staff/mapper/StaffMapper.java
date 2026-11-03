package com.crane.modules.staff.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crane.modules.staff.entity.Staff;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 员工档案 Mapper。
 *
 * 说明：biz_staff 的 phone / id_card / staff_no 建了唯一索引，而唯一索引不区分 deleted。
 * 因此「删除后再用同一手机号重新添加」必须能看见逻辑删除记录，相关查询走原生 SQL 绕过 @TableLogic 过滤。
 */
public interface StaffMapper extends BaseMapper<Staff> {

    /** 按手机号查档案（含已逻辑删除记录），用于重新入职时恢复原档案 */
    @Select("SELECT * FROM biz_staff WHERE phone = #{phone} ORDER BY deleted ASC, id DESC LIMIT 1")
    Staff selectAnyByPhone(@Param("phone") String phone);

    /** 按身份证号查档案（含已逻辑删除记录） */
    @Select("SELECT * FROM biz_staff WHERE id_card = #{idCard} ORDER BY deleted ASC, id DESC LIMIT 1")
    Staff selectAnyByIdCard(@Param("idCard") String idCard);

    /** 查询当天最大员工编号（含已逻辑删除记录），保证编号与唯一索引一致 */
    @Select("SELECT staff_no FROM biz_staff WHERE staff_no LIKE CONCAT(#{prefix}, '%') ORDER BY staff_no DESC LIMIT 1")
    String selectMaxStaffNo(@Param("prefix") String prefix);

    /** 恢复逻辑删除的档案；MyBatis-Plus 的 update 会自动追加 deleted = 0 条件，只能走原生 SQL */
    @Update("UPDATE biz_staff SET deleted = 0 WHERE id = #{id}")
    int undeleteById(@Param("id") Long id);
}
