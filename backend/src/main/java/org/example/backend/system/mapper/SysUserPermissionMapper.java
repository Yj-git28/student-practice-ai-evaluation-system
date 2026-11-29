package org.example.backend.system.mapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * 用户个人附加权限关联（sys_user_permission）。
 * 与角色权限取并集：角色继承的权限在授权界面中只读展示，
 * 这里只维护管理员单独追加给某个用户的额外权限。
 */
@Repository
public class SysUserPermissionMapper {

    private final JdbcClient jdbc;

    public SysUserPermissionMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 某用户个人附加权限 ID 列表（去重） */
    public List<Long> selectPersonalPermIds(Long userId) {
        return jdbc.sql("""
                SELECT permission_id FROM sys_user_permission WHERE user_id = :userId
                """)
                .param("userId", userId)
                .query(Long.class)
                .list();
    }

    /** 某用户经角色继承得到的权限 ID 列表（sys_user_role → sys_role_permission） */
    public List<Long> selectRolePermIds(Long userId) {
        return jdbc.sql("""
                SELECT DISTINCT rp.permission_id
                FROM sys_user_role ur
                INNER JOIN sys_role_permission rp ON rp.role_id = ur.role_id
                WHERE ur.user_id = :userId
                """)
                .param("userId", userId)
                .query(Long.class)
                .list();
    }

    /** 覆盖式重写个人附加权限：先删后插 */
    public void deleteByUserId(Long userId) {
        jdbc.sql("DELETE FROM sys_user_permission WHERE user_id = :userId")
                .param("userId", userId)
                .update();
    }

    /** 批量插入；uk(user_id, permission_id) 唯一索引 + INSERT IGNORE 兜底重复 */
    public void batchInsert(Long userId, List<Long> permissionIds) {
        for (Long pid : new LinkedHashSet<>(permissionIds)) {
            if (pid == null || pid <= 0) continue;
            jdbc.sql("INSERT IGNORE INTO sys_user_permission (user_id, permission_id) VALUES (:uid, :pid)")
                    .param("uid", userId)
                    .param("pid", pid)
                    .update();
        }
    }
}
