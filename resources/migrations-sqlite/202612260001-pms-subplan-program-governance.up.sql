-- 多层级分权计划、数据源模式与大项目群治理字段 (SQLite).
ALTER TABLE pms_project ADD COLUMN parent_project_id VARCHAR(64);
--;;
ALTER TABLE pms_project ADD COLUMN project_level VARCHAR(20) NOT NULL DEFAULT 'order';
--;;
ALTER TABLE pms_plan_task ADD COLUMN subplan_flag INTEGER NOT NULL DEFAULT 0;
--;;
ALTER TABLE pms_plan_task ADD COLUMN subplan_owner_id BIGINT;
--;;
ALTER TABLE pms_plan_task ADD COLUMN data_source_mode VARCHAR(32) NOT NULL DEFAULT 'manual_report';
--;;
ALTER TABLE pms_plan_task ADD COLUMN external_work_order VARCHAR(100) NOT NULL DEFAULT '';
--;;
ALTER TABLE pms_plan_task ADD COLUMN window_end_date VARCHAR(10);
--;;
