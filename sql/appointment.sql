-- ============================================================
-- P0-1 预约与排期中心（2027-01-01）
-- 说明：
--   exam_schedule / exam_appointment 两表在库中已存在（早期原型建过、均为空），
--   本脚本只做「补列 + 索引」，不重建、不动已存在字段语义。
--   启动时由 AppointmentController 的 @PostConstruct 幂等执行同等变更
--   （见 hms-admin-api/src/main/resources/appointment-upgrade.sql）。
-- ============================================================

-- 号源（排期）：一个院区 × 日期 × 时段 一行
ALTER TABLE exam_schedule
  ADD COLUMN remark      VARCHAR(255) NULL COMMENT '备注（停用原因等）' AFTER status,
  ADD COLUMN created_by  VARCHAR(64)  NULL COMMENT '排期人' AFTER remark,
  ADD COLUMN created_at  DATETIME     NULL DEFAULT CURRENT_TIMESTAMP COMMENT '排期时间' AFTER created_by,
  ADD COLUMN updated_at  DATETIME     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间' AFTER created_at;

ALTER TABLE exam_schedule
  ADD UNIQUE KEY uk_schedule (campus_id, schedule_date, time_slot);

-- 预约单：预约 → 到检 / 爽约 / 取消 / 改约
ALTER TABLE exam_appointment
  ADD COLUMN visit_no      VARCHAR(32)  NULL COMMENT '到检后关联的体检号' AFTER time_slot,
  ADD COLUMN pkg_name      VARCHAR(200) NULL COMMENT '套餐名称快照' AFTER package_snapshot,
  ADD COLUMN company_name  VARCHAR(200) NULL COMMENT '单位名称快照' AFTER company_id,
  ADD COLUMN source        VARCHAR(16)  NULL DEFAULT 'WEB' COMMENT '来源 WEB/PERSON/UNIT/ONSITE/MINIAPP' AFTER appoint_status,
  ADD COLUMN checkin_at    DATETIME     NULL COMMENT '到检核销时间' AFTER source,
  ADD COLUMN checkin_by    VARCHAR(64)  NULL COMMENT '核销操作人' AFTER checkin_at,
  ADD COLUMN move_count    INT          NULL DEFAULT 0 COMMENT '累计改约次数' AFTER checkin_by,
  ADD COLUMN move_log      TEXT         NULL COMMENT '改约留痕（时间|原日期时段→新日期时段|操作人）' AFTER move_count,
  ADD COLUMN remark        VARCHAR(255) NULL COMMENT '备注' AFTER move_log;

ALTER TABLE exam_appointment
  ADD UNIQUE KEY uk_appointment_no (appointment_no),
  ADD KEY idx_appt_date (appoint_date, time_slot),
  ADD KEY idx_appt_status (appoint_status),
  ADD KEY idx_appt_idcard (id_card_no);

-- 早期原型建表：id 是应用侧雪花号（无自增），且多列 NOT NULL，改为自增 + 放宽必填
-- （两表在改造时均为空表，改造无数据风险；主键口径与 pe_payment 等主业务表一致）
ALTER TABLE exam_schedule    MODIFY id BIGINT NOT NULL AUTO_INCREMENT;
ALTER TABLE exam_schedule    MODIFY institution_id BIGINT NULL DEFAULT 0, MODIFY campus_id BIGINT NULL DEFAULT 0;
ALTER TABLE exam_appointment MODIFY id BIGINT NOT NULL AUTO_INCREMENT;
ALTER TABLE exam_appointment
  MODIFY institution_id BIGINT NULL DEFAULT 0,
  MODIFY campus_id     BIGINT NULL DEFAULT 0,
  MODIFY gender        TINYINT NULL,
  MODIFY phone         VARCHAR(32) NULL,
  MODIFY package_id    BIGINT NULL,
  MODIFY package_snapshot JSON NULL,
  MODIFY schedule_id   BIGINT NULL,
  MODIFY appoint_status TINYINT NULL DEFAULT 1,
  MODIFY created_by    BIGINT NULL;

