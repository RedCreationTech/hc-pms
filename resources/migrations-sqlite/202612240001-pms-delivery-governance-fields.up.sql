-- 客户关键交期治理字段 (PPT P18): 关联销售订单号 / 客户认可交期 / 采购周期 / 交付条件 (SQLite).
ALTER TABLE pms_project ADD COLUMN sales_order_no VARCHAR(100) NOT NULL DEFAULT '';
--;;
ALTER TABLE pms_project ADD COLUMN customer_delivery_date VARCHAR(10);
--;;
ALTER TABLE pms_project ADD COLUMN procurement_cycle_days INTEGER;
--;;
ALTER TABLE pms_project ADD COLUMN delivery_terms VARCHAR(200) NOT NULL DEFAULT '';
--;;
