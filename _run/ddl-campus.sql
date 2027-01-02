ALTER TABLE pe_person ADD COLUMN campus_id bigint NULL COMMENT '院区ID（org_campus.id），S2-P1-4 数据权限';
ALTER TABLE pe_exam_order ADD COLUMN campus_id bigint NULL COMMENT '院区ID（org_campus.id），S2-P1-4 数据权限';
ALTER TABLE visit_register ADD COLUMN campus_id bigint NULL COMMENT '院区ID（org_campus.id），S2-P1-4 数据权限';
ALTER TABLE exam_settlement ADD COLUMN campus_id bigint NULL COMMENT '院区ID（org_campus.id），S2-P1-4 数据权限';
ALTER TABLE pe_report_dispatch ADD COLUMN campus_id bigint NULL COMMENT '院区ID（org_campus.id），S2-P1-4 数据权限';
UPDATE pe_person SET campus_id = (SELECT id FROM org_campus WHERE is_main=1 AND is_deleted=0 ORDER BY id LIMIT 1) WHERE campus_id IS NULL;
UPDATE pe_exam_order SET campus_id = (SELECT id FROM org_campus WHERE is_main=1 AND is_deleted=0 ORDER BY id LIMIT 1) WHERE campus_id IS NULL;
UPDATE visit_register SET campus_id = (SELECT id FROM org_campus WHERE is_main=1 AND is_deleted=0 ORDER BY id LIMIT 1) WHERE campus_id IS NULL;
UPDATE exam_settlement SET campus_id = (SELECT id FROM org_campus WHERE is_main=1 AND is_deleted=0 ORDER BY id LIMIT 1) WHERE campus_id IS NULL;
UPDATE pe_report_dispatch SET campus_id = (SELECT id FROM org_campus WHERE is_main=1 AND is_deleted=0 ORDER BY id LIMIT 1) WHERE campus_id IS NULL;
SELECT 'pe_person' t, COUNT(*) n, COUNT(campus_id) c FROM pe_person
UNION ALL SELECT 'pe_exam_order', COUNT(*), COUNT(campus_id) FROM pe_exam_order
UNION ALL SELECT 'visit_register', COUNT(*), COUNT(campus_id) FROM visit_register
UNION ALL SELECT 'exam_settlement', COUNT(*), COUNT(campus_id) FROM exam_settlement
UNION ALL SELECT 'pe_report_dispatch', COUNT(*), COUNT(campus_id) FROM pe_report_dispatch;
