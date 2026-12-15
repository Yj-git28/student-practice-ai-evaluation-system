-- ============================================================
-- V12 数据大屏菜单项（左侧菜单可见）
-- 适用库：training_eval（MySQL 8）
-- 说明：可重复执行；只新增一条菜单权限并授权给三个角色，不改已有权限、不动已有数据。
--
-- 为什么不给菜单配"按钮级权限"：大屏是只读页，能进菜单 = 能看，
-- 数据范围由后端按登录身份裁剪（教师只看自己名下实训、学生只看自己成果）。
-- ============================================================

-- 顶级菜单：数据大屏 → /screen（前端 constantRoutes 里的全屏路由）
-- sort=10 放菜单最下面，避免登录后默认落地到全屏页、老师找不到侧边栏
INSERT IGNORE INTO sys_permission(parent_id, perm_name, perm_type, perm_code, perm_path, icon, sort)
VALUES (0, '数据大屏', 1, 'screen:view', '/screen', 'DataLine', 10);

-- 三个角色都授权
INSERT IGNORE INTO sys_role_permission(role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM sys_role r CROSS JOIN sys_permission p
WHERE p.perm_code = 'screen:view' AND r.role_code IN ('ADMIN', 'TEACHER', 'STUDENT');

-- 自检（只读）
-- SELECT permission_id, perm_name, perm_code, perm_path FROM sys_permission WHERE perm_code = 'screen:view';
-- SELECT r.role_code FROM sys_role_permission rp
--   JOIN sys_role r ON r.role_id = rp.role_id
--   JOIN sys_permission p ON p.permission_id = rp.permission_id
--   WHERE p.perm_code = 'screen:view';
