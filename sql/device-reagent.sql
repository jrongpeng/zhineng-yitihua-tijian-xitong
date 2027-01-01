-- =====================================================================
-- P1-8 设备与试剂台账
--   1) pe_device          设备档案（校准/维保计划）
--   2) pe_device_record   设备校准 / 维保 / 维修记录
--   3) pe_reagent         试剂档案
--   4) pe_reagent_batch   试剂批号 · 效期 · 库存
--   5) pe_reagent_flow    试剂出入库流水
--   6) pe_asset_alert     临期 / 到期提醒台账（走站内消息通道）
-- 全部 CREATE TABLE IF NOT EXISTS，可重复执行；后端启动时也会自动建表（AssetSchema 初始化），
-- 本脚本用于留档与手工初始化。
-- 执行：mysql ... -e "source sql/device-reagent.sql"
-- =====================================================================

CREATE TABLE IF NOT EXISTS pe_device (
  device_id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  device_code          VARCHAR(32)  NOT NULL COMMENT '设备编号',
  device_name          VARCHAR(120) NOT NULL COMMENT '设备名称',
  device_type          VARCHAR(20)  DEFAULT '其他' COMMENT '设备类型：检验/影像/超声/心电/其他',
  brand                VARCHAR(60)  NULL COMMENT '品牌',
  model                VARCHAR(60)  NULL COMMENT '型号',
  serial_no            VARCHAR(60)  NULL COMMENT '出厂序列号',
  supplier             VARCHAR(120) NULL COMMENT '供应商',
  purchase_date        DATE         NULL COMMENT '购置日期',
  price                DECIMAL(12,2) NULL COMMENT '购置金额',
  dept_name            VARCHAR(60)  NULL COMMENT '使用科室',
  location             VARCHAR(80)  NULL COMMENT '放置位置',
  manager              VARCHAR(40)  NULL COMMENT '责任人',
  status               TINYINT      NOT NULL DEFAULT 1 COMMENT '1在用 2停用 3维修中 4报废',
  calibrate_cycle_days INT          DEFAULT 365 COMMENT '校准周期（天）',
  last_calibrate_date  DATE         NULL COMMENT '上次校准日期',
  next_calibrate_date  DATE         NULL COMMENT '下次校准日期',
  maintain_cycle_days  INT          DEFAULT 180 COMMENT '维保周期（天）',
  last_maintain_date   DATE         NULL COMMENT '上次维保日期',
  next_maintain_date   DATE         NULL COMMENT '下次维保日期',
  remark               VARCHAR(255) NULL COMMENT '备注',
  is_deleted           TINYINT      NOT NULL DEFAULT 0,
  create_time          DATETIME     DEFAULT CURRENT_TIMESTAMP,
  update_time          DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (device_id),
  UNIQUE KEY uk_device_code (device_code),
  KEY idx_device_next_cal (next_calibrate_date),
  KEY idx_device_next_main (next_maintain_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备档案（P1-8）';

CREATE TABLE IF NOT EXISTS pe_device_record (
  record_id      BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  device_id      BIGINT       NOT NULL COMMENT '设备ID',
  record_type    VARCHAR(16)  NOT NULL COMMENT 'CALIBRATE校准 / MAINTAIN维保 / REPAIR维修',
  record_date    DATE         NOT NULL COMMENT '执行日期',
  next_date      DATE         NULL COMMENT '下次计划日期（校准/维保回填设备）',
  operator       VARCHAR(40)  NULL COMMENT '执行人 / 服务商',
  certificate_no VARCHAR(60)  NULL COMMENT '证书号 / 工单号',
  result         VARCHAR(20)  NULL COMMENT '结果：合格 / 限用 / 不合格',
  cost           DECIMAL(10,2) NULL COMMENT '费用',
  remark         VARCHAR(255) NULL COMMENT '备注',
  create_time    DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (record_id),
  KEY idx_record_device (device_id, record_type, record_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备校准/维保/维修记录（P1-8）';

CREATE TABLE IF NOT EXISTS pe_reagent (
  reagent_id        BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  reagent_code      VARCHAR(32)  NOT NULL COMMENT '试剂编码',
  reagent_name      VARCHAR(120) NOT NULL COMMENT '试剂名称',
  spec              VARCHAR(60)  NULL COMMENT '规格',
  measure_unit      VARCHAR(20)  NULL COMMENT '计量单位（盒/瓶/ml）',
  manufacturer      VARCHAR(120) NULL COMMENT '生产厂家',
  supplier          VARCHAR(120) NULL COMMENT '供应商',
  storage_condition VARCHAR(40)  NULL COMMENT '储存条件：2-8℃ / 常温 / -20℃',
  warn_days         INT          DEFAULT 30 COMMENT '效期提前预警天数',
  min_qty           DECIMAL(12,2) DEFAULT 0 COMMENT '库存下限',
  status            TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  remark            VARCHAR(255) NULL COMMENT '备注',
  is_deleted        TINYINT      NOT NULL DEFAULT 0,
  create_time       DATETIME     DEFAULT CURRENT_TIMESTAMP,
  update_time       DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (reagent_id),
  UNIQUE KEY uk_reagent_code (reagent_code),
  KEY idx_reagent_name (reagent_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂档案（P1-8）';

CREATE TABLE IF NOT EXISTS pe_reagent_batch (
  batch_id        BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  reagent_id      BIGINT       NOT NULL COMMENT '试剂ID',
  batch_no        VARCHAR(60)  NOT NULL COMMENT '批号',
  production_date DATE         NULL COMMENT '生产日期',
  expire_date     DATE         NOT NULL COMMENT '有效期至',
  qty             DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '当前库存',
  in_qty          DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '累计入库',
  out_qty         DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '累计出库',
  status          TINYINT      NOT NULL DEFAULT 1 COMMENT '1正常 2临期 3过期 4用尽 9停用',
  remark          VARCHAR(255) NULL COMMENT '备注',
  create_time     DATETIME     DEFAULT CURRENT_TIMESTAMP,
  update_time     DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (batch_id),
  UNIQUE KEY uk_batch (reagent_id, batch_no),
  KEY idx_batch_expire (expire_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂批号效期库存（P1-8）';

CREATE TABLE IF NOT EXISTS pe_reagent_flow (
  flow_id     BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  batch_id    BIGINT       NOT NULL COMMENT '批号ID',
  reagent_id  BIGINT       NOT NULL COMMENT '试剂ID',
  flow_type   VARCHAR(16)  NOT NULL COMMENT 'IN入库 / OUT出库 / RETURN退库 / SCRAP报废',
  qty         DECIMAL(12,2) NOT NULL COMMENT '数量（正数，方向由类型决定）',
  flow_date   DATE         NOT NULL COMMENT '发生日期',
  target      VARCHAR(80)  NULL COMMENT '领用科室 / 经办人',
  operator    VARCHAR(40)  NULL COMMENT '操作人',
  remark      VARCHAR(255) NULL COMMENT '备注',
  create_time DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (flow_id),
  KEY idx_flow_batch (batch_id, flow_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试剂出入库流水（P1-8）';

CREATE TABLE IF NOT EXISTS pe_asset_alert (
  alert_id   BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  alert_type VARCHAR(24)  NOT NULL COMMENT 'DEVICE_CALIBRATE / DEVICE_MAINTAIN / REAGENT_EXPIRE / REAGENT_STOCK',
  ref_type   VARCHAR(16)  NOT NULL COMMENT 'DEVICE / REAGENT_BATCH / REAGENT',
  ref_id     BIGINT       NOT NULL COMMENT '对象ID',
  ref_name   VARCHAR(160) NULL COMMENT '对象名称',
  ref_code   VARCHAR(60)  NULL COMMENT '对象编号（设备编号 / 批号）',
  due_date   DATE         NULL COMMENT '到期日',
  days_left  INT          NULL COMMENT '剩余天数（负数=逾期）',
  level      TINYINT      NOT NULL DEFAULT 1 COMMENT '1临期 2今日到期 3已逾期',
  status     TINYINT      NOT NULL DEFAULT 0 COMMENT '0待处理 1已处理 2已忽略',
  msg_id     BIGINT       NULL COMMENT '站内消息流水 sys_message_log.id',
  handled_by VARCHAR(40)  NULL COMMENT '处理人',
  handled_time DATETIME   NULL COMMENT '处理时间',
  remark     VARCHAR(255) NULL COMMENT '处理备注',
  create_time DATETIME    DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME    DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (alert_id),
  UNIQUE KEY uk_alert (alert_type, ref_type, ref_id),
  KEY idx_alert_status (status, level, due_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备/试剂临期提醒台账（P1-8）';

-- 站内消息模板（临期提醒）：channel=4 站内，重复执行不会重复插入
INSERT INTO sys_message_template (template_code, channel, title, content, status, variables, sign_name, remark)
SELECT 'ASSET_EXPIRE', 4, '设备/试剂临期提醒',
       '【智能体检】{alertType}：{refName}（{refCode}），{dueInfo}，请及时处理。',
       1, '{alertType},{refName},{refCode},{dueInfo}', '', 'P1-8 设备与试剂台账自动生成'
  FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM sys_message_template WHERE template_code = 'ASSET_EXPIRE' AND channel = 4);

-- 文案随版本对齐（已有旧版正文时覆盖）
UPDATE sys_message_template
   SET content = '【智能体检】{alertType}：{refName}（{refCode}），{dueInfo}，请及时处理。',
       variables = '{alertType},{refName},{refCode},{dueInfo}'
 WHERE template_code = 'ASSET_EXPIRE' AND channel = 4;

-- 站内通道：不依赖外部资质，本地投递
UPDATE sys_message_channel SET provider = 'LOCAL', ready = 1
 WHERE channel_code = 'SITE' AND (provider IS NULL OR provider = 'NONE' OR provider = '');

-- 校验：六张表都在
-- SELECT TABLE_NAME, TABLE_COMMENT FROM information_schema.TABLES
--  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN
--    ('pe_device','pe_device_record','pe_reagent','pe_reagent_batch','pe_reagent_flow','pe_asset_alert');
