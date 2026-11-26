-- 内置请假审批模型 leaveApproval 的 HR 确认节点候选人硬编码为 candidateUsers="hr".
-- 种子迁移 202406110014 只创建了 admin, 缺少 hr 账号时请假实例会永久停在 HR 确认节点,
-- 表现为实例 status 仍为 1 但任何人的待办都查不到该任务.
-- 本迁移补齐该账号. 部门单独建 (父为根, 不在种子部门 2/3 之下), 避免改动既有部门的成员构成,
-- 影响按部门做数据权限的既有数据与断言.
-- 密码为 Hr@seed2026 的 bcrypt+sha512 哈希, 首次登录后应由管理员重置.
INSERT INTO sys_dept (dept_id, parent_id, dept_name, order_num, ancestors, leader, status, del_flag, create_by)
SELECT 900000, 0, '人力资源部', 0, '0', '', '0', '0', 'system'
WHERE NOT EXISTS (SELECT 1 FROM sys_dept WHERE dept_name = '人力资源部');
--;;
INSERT INTO sys_user (user_id, dept_id, user_name, nick_name, user_type, email, phonenumber, sex,
                      avatar, password, status, del_flag, create_by, remark)
SELECT 900001, 900000, 'hr', 'HR专员', '00', '', '', '0',
       '', 'bcrypt+sha512$68119958bc56b41c987a1c53233807ee$12$ff63d1c05bf6481b57c3f453a7e20e56220acff15fa59bee',
       '0', '0', 'system', '内置请假审批模型 HR 确认节点候选人'
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE user_name = 'hr');
--;;
-- 授予普通角色, 使其可通过登录鉴权访问办公模块.
INSERT INTO sys_user_role (user_id, role_id)
SELECT u.user_id, 2 FROM sys_user u
WHERE u.user_name = 'hr'
  AND NOT EXISTS (SELECT 1 FROM sys_user_role ur WHERE ur.user_id = u.user_id AND ur.role_id = 2);
--;;