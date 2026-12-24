-- =====================================================================
-- 阳性待处理提醒（右下角弹窗消息）表结构
-- 幂等脚本：可重复执行；AdminApi 启动时由 PositiveNoticeBootstrap 自动执行
-- =====================================================================
CREATE TABLE IF NOT EXISTS `pe_positive_notice` (
  `notice_id`      bigint        NOT NULL AUTO_INCREMENT COMMENT '主键',
  `notice_no`      varchar(32)   NOT NULL COMMENT '提醒编号（PN+阳性记录ID）',
  `positive_id`    bigint        DEFAULT NULL COMMENT '来源阳性记录ID（general_positive.id / exam_positive.id）',
  `visit_no`       varchar(64)   NOT NULL COMMENT '体检号',
  `person_name`    varchar(64)   DEFAULT NULL COMMENT '姓名（明文存库，接口脱敏输出）',
  `level`          char(1)       NOT NULL DEFAULT 'B' COMMENT '阳性等级 A/B',
  `msg_type`       varchar(64)   NOT NULL COMMENT '消息类型：阳性管理A类待处理提醒',
  `msg_content`    varchar(1000) NOT NULL COMMENT '消息内容：[项目]结果值',
  `item_name`      varchar(128)  DEFAULT NULL COMMENT '异常项目名称',
  `result_value`   varchar(128)  DEFAULT NULL COMMENT '结果值（含箭头/单位）',
  `institution_id` bigint        DEFAULT NULL COMMENT '机构ID',
  `campus_id`      bigint        DEFAULT NULL COMMENT '院区ID',
  `read_flag`      tinyint       NOT NULL DEFAULT 0 COMMENT '是否已读 0未读 1已读',
  `read_time`      datetime      DEFAULT NULL COMMENT '已读时间',
  `read_by`        varchar(64)   DEFAULT NULL COMMENT '已读操作人',
  `closed_flag`    tinyint       NOT NULL DEFAULT 0 COMMENT '是否已关闭 0未关闭 1已关闭',
  `closed_time`    datetime      DEFAULT NULL COMMENT '关闭时间',
  `closed_by`      varchar(64)   DEFAULT NULL COMMENT '关闭操作人',
  `handle_status`  varchar(16)   NOT NULL DEFAULT 'PENDING' COMMENT '处理状态 PENDING待处理/HANDLING处理中/HANDLED已处理',
  `handle_time`    datetime      DEFAULT NULL COMMENT '处理完成时间',
  `source_type`    varchar(16)   NOT NULL DEFAULT 'SYSTEM' COMMENT '来源 SYSTEM系统/MANUAL手工',
  `created_at`     datetime      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at`     datetime      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `is_deleted`     tinyint       NOT NULL DEFAULT 0 COMMENT '逻辑删除',
  PRIMARY KEY (`notice_id`),
  UNIQUE KEY `uk_notice_no` (`notice_no`),
  UNIQUE KEY `uk_positive_id` (`positive_id`),
  KEY `idx_pending` (`read_flag`,`closed_flag`,`created_at`),
  KEY `idx_visit_no` (`visit_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='阳性待处理提醒（弹窗消息）';
