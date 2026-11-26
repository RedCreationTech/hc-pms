-- 回退: 只删除本迁移插入的 hr 账号与其专属部门, 不触碰其他用户与部门.
DELETE FROM sys_user_role WHERE user_id = 900001;
--;;
DELETE FROM sys_user_post WHERE user_id = 900001;
--;;
DELETE FROM sys_user WHERE user_id = 900001 AND user_name = 'hr';
--;;
DELETE FROM sys_dept WHERE dept_id = 900000 AND dept_name = '人力资源部';
--;;