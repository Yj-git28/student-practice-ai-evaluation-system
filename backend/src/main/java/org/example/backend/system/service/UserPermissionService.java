package org.example.backend.system.service;

import org.example.backend.common.BizException;
import org.example.backend.system.entity.SysRole;
import org.example.backend.system.entity.SysUser;
import org.example.backend.system.log.SysLog;
import org.example.backend.system.mapper.SysPermissionMapper;
import org.example.backend.system.mapper.SysUserMapper;
import org.example.backend.system.mapper.SysUserPermissionMapper;
import org.example.backend.system.mapper.SysUserRoleMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 管理员侧：单用户权限单独修改（个人附加权限）。
 * 口径与登录鉴权保持一致：最终权限 = 角色权限 ∪ 个人附加权限；
 * 角色继承的权限在界面中只读，这里只维护额外追加给该用户的权限项。
 */
@Service
public class UserPermissionService {

    private final SysUserMapper userMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysUserPermissionMapper userPermissionMapper;
    private final SysPermissionMapper permissionMapper;
    private final PermissionService permissionService;

    public UserPermissionService(SysUserMapper userMapper,
                                 SysUserRoleMapper userRoleMapper,
                                 SysUserPermissionMapper userPermissionMapper,
                                 SysPermissionMapper permissionMapper,
                                 PermissionService permissionService) {
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.userPermissionMapper = userPermissionMapper;
        this.permissionMapper = permissionMapper;
        this.permissionService = permissionService;
    }

    /**
     * 授权界面回显：用户基础信息 + 角色继承权限 ID + 个人附加权限 ID。
     */
    public Map<String, Object> detail(Long userId) {
        SysUser user = userMapper.selectById(userId)
                .orElseThrow(() -> new BizException(4004, "用户不存在或已删除"));
        List<SysRole> roles = userRoleMapper.selectRolesByUserId(userId);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("userId", user.getUserId());
        item.put("username", user.getUsername());
        item.put("realName", user.getRealName());
        item.put("email", user.getEmail());
        item.put("roleNames", roles.stream().map(SysRole::getRoleName)
                .collect(Collectors.joining(",")));
        item.put("rolePermIds", userPermissionMapper.selectRolePermIds(userId));
        item.put("personalPermIds", userPermissionMapper.selectPersonalPermIds(userId));
        return item;
    }

    /**
     * 覆盖式保存个人附加权限；保存后精准失效该用户的权限缓存，下次请求重建。
     */
    @SysLog(type = "GRANT_PERM", content = "修改个人权限")
    @Transactional(rollbackFor = Exception.class)
    public void assignPersonal(Long userId, List<Long> permissionIds, Long operatorId) {
        SysUser user = userMapper.selectById(userId)
                .orElseThrow(() -> new BizException(4004, "用户不存在或已删除"));

        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        if (permissionIds != null) {
            for (Long pid : permissionIds) {
                if (pid == null || pid <= 0) continue;
                permissionMapper.selectById(pid)
                        .orElseThrow(() -> new BizException(4002, "权限项不存在：" + pid));
                ids.add(pid);
            }
        }
        // 兜底：已由角色继承的权限不写入个人表，避免重复落库后在弹窗里表现为“取消不掉”
        Set<Long> inherited = new LinkedHashSet<>(userPermissionMapper.selectRolePermIds(userId));
        ids.removeAll(inherited);

        userPermissionMapper.deleteByUserId(userId);
        if (!ids.isEmpty()) {
            userPermissionMapper.batchInsert(userId, new ArrayList<>(ids));
        }
        // operatorId 预留：审计表 create_by 后续接入时使用；当前操作人已由 @SysLog 落库
        afterCommit(() -> permissionService.evict(user.getUserId()));
    }

    private void afterCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { task.run(); }
            });
        } else {
            task.run();
        }
    }
}
