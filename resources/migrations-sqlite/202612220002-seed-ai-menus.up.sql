-- AI 能力菜单与按钮权限 (SQLite, menu_id 4000+)

INSERT OR IGNORE INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, menu_type, visible, status, perms, icon)
VALUES
  (4000, 'AI 能力', 0, 5, 'ai', '', 'M', '0', '0', '', 'ExperimentOutlined'),
  (4001, 'AI 工作台', 4000, 1, 'workbench', 'ai/workbench/index', 'C', '0', '0', 'ai:workbench:use', 'ThunderboltOutlined'),
  (4002, 'MCP 与模型', 4000, 2, 'mcp', 'ai/mcp/index', 'C', '0', '0', 'ai:mcp:list', 'LinkOutlined');
--;;
INSERT OR IGNORE INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, menu_type, visible, status, perms, icon)
VALUES
  (4013, '试运行 MCP 工具', 4002, 1, '', '', 'F', '0', '0', 'ai:mcp:invoke', '#'),
  (4014, '模型配置查看', 4002, 2, '', '', 'F', '0', '0', 'ai:provider:list', '#'),
  (4015, '模型配置修改', 4002, 3, '', '', 'F', '0', '0', 'ai:provider:edit', '#'),
  (4016, 'AI 审计日志', 4002, 4, '', '', 'F', '0', '0', 'ai:audit:list', '#');
--;;
INSERT OR IGNORE INTO sys_role_menu (role_id, menu_id)
VALUES
  (1, 4000), (1, 4001), (1, 4002),
  (1, 4013), (1, 4014), (1, 4015), (1, 4016),
  (2, 4000), (2, 4001);
