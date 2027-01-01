-- =============================================================================
-- 人员表合并迁移：pe_org_roster（单位名册） → pe_person（人员主表）
-- 口径：合并后所有人员统一落在 pe_person，roster 仅作为溯源字段 roster_source_id。
-- 执行前请先备份数据库；本脚本分步，每步可单独执行，最后一步 DROP 需人工确认后再跑。
-- 数据库：hms @ 127.0.0.1:3306
-- =============================================================================

-- -----------------------------------------------------------------------------
-- Step 0：备份名册表（结构 + 数据），保留回滚依据
-- -----------------------------------------------------------------------------
-- DROP TABLE IF EXISTS pe_org_roster_bak_20261229;
-- CREATE TABLE pe_org_roster_bak_20261229 AS SELECT * FROM pe_org_roster;

-- -----------------------------------------------------------------------------
-- Step 1：已匹配人员（身份证能对上未删除档案）——回填名册特有属性，只补空、不覆盖已有业务值
-- -----------------------------------------------------------------------------
UPDATE pe_person p
JOIN pe_org_roster r ON p.id_card_no = r.id_card AND IFNULL(p.is_deleted, 0) = 0
SET
    p.roster_source_id     = IFNULL(p.roster_source_id, r.roster_id),
    p.batch_id             = IFNULL(p.batch_id, r.batch_id),
    p.unit_id              = IFNULL(p.unit_id, r.org_id),
    p.unit_code            = IFNULL(p.unit_code, r.org_id),
    p.work_unit            = COALESCE(NULLIF(p.work_unit, ''), r.org_name),
    p.dept_name            = COALESCE(NULLIF(p.dept_name, ''), r.department),
    p.sex_flag             = IFNULL(p.sex_flag, r.sex),
    p.birthday             = COALESCE(p.birthday, r.birthday),
    p.phone                = COALESCE(NULLIF(p.phone, ''), r.phone),
    p.unit_package_id      = IFNULL(p.unit_package_id, NULLIF(r.org_combo_id, '')),
    p.unit_package_name    = COALESCE(NULLIF(p.unit_package_name, ''), r.combo_name),
    p.pe_no                = COALESCE(NULLIF(p.pe_no, ''), r.exam_no),
    p.contract_id          = IFNULL(p.contract_id, r.contract_id),
    p.contract_code        = COALESCE(NULLIF(p.contract_code, ''), r.contract_no),
    p.contract_name        = COALESCE(NULLIF(p.contract_name, ''), r.contract_name),
    p.work_type            = COALESCE(NULLIF(p.work_type, ''), r.work_type),
    p.hazard_factors       = COALESCE(NULLIF(p.hazard_factors, ''), r.hazard_factors),
    p.hazard_factor        = COALESCE(NULLIF(p.hazard_factor, ''), r.hazard_factors),
    p.exposure_years       = IFNULL(p.exposure_years, r.exposure_years),
    p.exam_stage           = COALESCE(NULLIF(p.exam_stage, ''), r.exam_stage),
    p.occ_combo_codes      = COALESCE(NULLIF(p.occ_combo_codes, ''), r.occ_combo_codes),
    p.occ_combo_names      = COALESCE(NULLIF(p.occ_combo_names, ''), r.occ_combo_names),
    p.roster_status        = IFNULL(p.roster_status, r.roster_status),
    p.roster_status_name   = COALESCE(NULLIF(p.roster_status_name, ''), r.roster_status_name),
    p.import_fail_reason   = COALESCE(NULLIF(p.import_fail_reason, ''), r.fail_reason)
WHERE IFNULL(r.roster_status, 0) <> -1;
-- 注意：data_source_flag 列为 varchar(2)，存不下 'org'；名册来源一律以 roster_source_id IS NOT NULL 判定，不要给该列写 'org'。

-- -----------------------------------------------------------------------------
-- Step 2：未匹配人员（名册里有、档案表里没有）——补建待登记档案（person_status=10，无订单）
-- -----------------------------------------------------------------------------
INSERT INTO pe_person (
    pe_no, name, id_type_flag, id_card_no, sex_flag, birthday, age, phone,
    work_unit, dept_name, register_date, physical_type_flag, person_status,
    unit_id, unit_code, contract_id, contract_code, contract_name,
    work_type, hazard_factor, hazard_factors, exposure_years, exam_stage,
    unit_package_id, unit_package_name, occ_combo_codes, occ_combo_names,
    batch_id, roster_source_id, roster_status, roster_status_name, creator, remark
)
SELECT
    NULLIF(r.exam_no, ''), r.person_name, '1', r.id_card, r.sex, r.birthday,
    CASE WHEN r.birthday IS NOT NULL THEN TIMESTAMPDIFF(YEAR, r.birthday, CURDATE()) ELSE 0 END,
    NULLIF(r.phone, ''), r.org_name, r.department,
    CURDATE(), '1', '10',
    NULLIF(r.org_id, ''), NULLIF(r.org_id, ''), r.contract_id, NULLIF(r.contract_no, ''), NULLIF(r.contract_name, ''),
    NULLIF(r.work_type, ''), NULLIF(r.hazard_factors, ''), NULLIF(r.hazard_factors, ''), r.exposure_years, NULLIF(r.exam_stage, ''),
    NULLIF(r.org_combo_id, ''), NULLIF(r.combo_name, ''), NULLIF(r.occ_combo_codes, ''), NULLIF(r.occ_combo_names, ''),
    r.batch_id, r.roster_id, r.roster_status, NULLIF(r.roster_status_name, ''), '单位名册迁移', '由 pe_org_roster 迁移'
FROM pe_org_roster r
WHERE IFNULL(r.roster_status, 0) <> -1
  AND NOT EXISTS (
      SELECT 1 FROM pe_person p WHERE p.id_card_no = r.id_card AND IFNULL(p.is_deleted, 0) = 0
  );

-- -----------------------------------------------------------------------------
-- Step 3：迁移校验（执行后核对，预期：unmatched=0；名册来源人数 ≈ 名册有效人数）
-- -----------------------------------------------------------------------------
-- 3.1 名册有效人数 vs 档案表名册来源人数
-- SELECT (SELECT COUNT(*) FROM pe_org_roster WHERE IFNULL(roster_status,0)<>-1) AS roster_active,
--        (SELECT COUNT(*) FROM pe_person WHERE roster_source_id IS NOT NULL) AS person_org;

-- 3.2 仍未匹配的名册人员（预期 0）
-- SELECT r.roster_id, r.person_name, r.id_card, r.exam_no
-- FROM pe_org_roster r
-- WHERE IFNULL(r.roster_status,0)<>-1
--   AND NOT EXISTS (SELECT 1 FROM pe_person p WHERE p.id_card_no=r.id_card AND IFNULL(p.is_deleted,0)=0);

-- 3.3 档案表身份证重复检查（同一身份证多条未删除档案）
-- SELECT id_card_no, COUNT(*) n FROM pe_person
-- WHERE IFNULL(is_deleted,0)=0 AND id_card_no<>'' GROUP BY id_card_no HAVING n>1;

-- -----------------------------------------------------------------------------
-- Step 4：确认 Step 0-3 全部通过、后端打包重启并回归无误后，再下线名册表
-- （2026-12-29 已执行：pe_org_roster 已 DROP；备份 pe_org_roster_bak_20261229 保留可回滚）
-- -----------------------------------------------------------------------------
DROP TABLE IF EXISTS pe_org_roster;
-- （pe_org_roster_batch 为导入批次台账，保留；如需一并删除再手动 DROP）
-- 注：早期测试脏数据（身份证 110101199003072316 一批"张三"）由 clean_zs_commit.sql 单独清理，
--     订单/收款子集备份 bak_zs_order_20261229 / bak_zs_payment_20261229 保留。
