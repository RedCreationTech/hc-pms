-- 蓝图偏差追平 (A06/D07/E06/B18): pms_delivery_record kind 白名单新增 order-match/procurement/export-request/unfreeze.
PRAGMA foreign_keys=OFF;
--;;
CREATE TABLE pms_delivery_record_new (
  record_id VARCHAR(36) PRIMARY KEY, project_id VARCHAR(36) NOT NULL,
  kind VARCHAR(30) NOT NULL, code VARCHAR(100) NOT NULL, revision INTEGER NOT NULL DEFAULT 1,
  status VARCHAR(30) NOT NULL, created_by BIGINT NOT NULL, owner_id BIGINT,
  payload TEXT NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE(project_id,kind,code,revision),
  FOREIGN KEY(project_id) REFERENCES pms_project(project_id),
  CHECK(kind IN ('configuration','material','bom','assembly','test','shipment','service','survey','handover','site-task','direct-ship','order-match','procurement','export-request','unfreeze')),
  CHECK(status IN ('registered','draft','in_review','approved','rejected','frozen','partial','ready','in_progress','released','shipped','received','conditional','returned','open','closed'))
);
--;;
INSERT INTO pms_delivery_record_new (record_id,project_id,kind,code,revision,status,created_by,owner_id,payload,created_at,updated_at)
  SELECT record_id,project_id,kind,code,revision,status,created_by,owner_id,payload,created_at,updated_at FROM pms_delivery_record;
--;;
DROP TABLE pms_delivery_record;
--;;
ALTER TABLE pms_delivery_record_new RENAME TO pms_delivery_record;
--;;
CREATE INDEX idx_delivery_project_kind ON pms_delivery_record(project_id,kind,status);
--;;
PRAGMA foreign_keys=ON;
--;;
