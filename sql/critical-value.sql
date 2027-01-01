-- ============================================================
-- 危急值（A/B 级重要异常）闭环处置
-- 依据：docs/体检系统功能补全方案.md 中的 P0-3
-- 口径：
--   1) A 级 = 危急值，发现后 30 分钟内必须电话告知并签收（sla_minutes 默认 30）；
--   2) B 级 = 重要异常，24 小时内告知；
--   3) 一个「体检号 + 项目」只允许一条有效工单（is_deleted = 0），重复来源走幂等忽略；
--   4) 全流程留痕写入 pe_critical_action，禁止只改状态不写时间轴。
-- 执行：mysql -h127.0.0.1 -uhms -p hms < sql/critical-value.sql
-- ============================================================

CREATE TABLE IF NOT EXISTS `pe_critical_value` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `critical_no` varchar(32) NOT NULL COMMENT '危急值单号：CV + 主键',
  `visit_no` varchar(64) NOT NULL COMMENT '体检号',
  `person_id` bigint DEFAULT NULL COMMENT '人员ID（pe_person.person_id）',
  `person_name` varchar(64) DEFAULT NULL COMMENT '姓名（列表按脱敏规则展示）',
  `sex` char(1) DEFAULT NULL COMMENT '性别',
  `age` int DEFAULT NULL COMMENT '年龄',
  `item_code` varchar(64) DEFAULT NULL COMMENT '项目编码',
  `item_name` varchar(128) NOT NULL COMMENT '项目名称',
  `result_value` varchar(128) DEFAULT NULL COMMENT '结果值（含箭头）',
  `unit` varchar(32) DEFAULT NULL COMMENT '单位',
  `ref_range` varchar(64) DEFAULT NULL COMMENT '参考范围',
  `critical_level` char(1) NOT NULL DEFAULT 'A' COMMENT 'A=危急值 B=重要异常',
  `rule_id` bigint DEFAULT NULL COMMENT '命中规则 exam_critical_rule.id',
  `source` varchar(16) NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL 手工/DEPT 科室/CHIEF 总检/OPENAPI 接口/SYNC 阳性同步',
  `found_at` datetime NOT NULL COMMENT '发现时间',
  `found_by` varchar(64) DEFAULT NULL COMMENT '发现人',
  `sla_minutes` int NOT NULL DEFAULT 30 COMMENT '要求告知时限（分钟）',
  `deadline_at` datetime NOT NULL COMMENT '告知截止时间 = found_at + sla_minutes',
  `status` varchar(16) NOT NULL DEFAULT 'WAIT_NOTIFY' COMMENT 'WAIT_NOTIFY 待告知/NOTIFIED 已告知/ACKED 已签收/REFERRED 已转诊/CLOSED 已关闭',
  `notify_at` datetime DEFAULT NULL COMMENT '告知时间',
  `notify_way` varchar(16) DEFAULT NULL COMMENT '告知方式：电话/当面/短信/微信',
  `notify_by` varchar(64) DEFAULT NULL COMMENT '告知人',
  `notify_to` varchar(64) DEFAULT NULL COMMENT '被叫方',
  `notify_relation` varchar(16) DEFAULT NULL COMMENT '与受检者关系：本人/家属/单位',
  `notify_note` varchar(512) DEFAULT NULL COMMENT '告知内容与对方反馈',
  `ack_at` datetime DEFAULT NULL COMMENT '签收时间',
  `ack_by` varchar(64) DEFAULT NULL COMMENT '签收人',
  `ack_relation` varchar(16) DEFAULT NULL COMMENT '签收人与受检者关系',
  `ack_note` varchar(512) DEFAULT NULL COMMENT '签收说明',
  `refer_at` datetime DEFAULT NULL COMMENT '转诊时间',
  `refer_to` varchar(128) DEFAULT NULL COMMENT '转诊去向（科室/医院）',
  `refer_note` varchar(512) DEFAULT NULL COMMENT '转诊说明',
  `closed_at` datetime DEFAULT NULL COMMENT '关闭时间',
  `closed_by` varchar(64) DEFAULT NULL COMMENT '关闭人',
  `close_note` varchar(512) DEFAULT NULL COMMENT '关闭原因',
  `escalated` tinyint NOT NULL DEFAULT 0 COMMENT '是否已升级 0否 1是',
  `escalate_at` datetime DEFAULT NULL COMMENT '升级时间',
  `escalate_to` varchar(64) DEFAULT NULL COMMENT '升级接收人（科主任/总检）',
  `remark` varchar(512) DEFAULT NULL COMMENT '备注',
  `institution_id` bigint NOT NULL DEFAULT 1 COMMENT '机构ID',
  `campus_id` bigint NOT NULL DEFAULT 1 COMMENT '院区ID',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `is_deleted` tinyint NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cv_no` (`critical_no`),
  KEY `idx_status_deadline` (`status`,`deadline_at`),
  KEY `idx_visit` (`visit_no`),
  KEY `idx_found` (`found_at`),
  KEY `idx_level_status` (`critical_level`,`status`),
  KEY `idx_item` (`visit_no`,`item_name`,`is_deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='危急值工单（A/B 级重要异常闭环）';

CREATE TABLE IF NOT EXISTS `pe_critical_action` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `critical_id` bigint NOT NULL COMMENT '危急值工单ID',
  `action_type` varchar(32) NOT NULL COMMENT 'CREATE 登记/NOTIFY 告知/ACK 签收/REFER 转诊/ESCALATE 升级/CLOSE 关闭/NOTE 备注',
  `action_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '动作时间',
  `operator` varchar(64) DEFAULT NULL COMMENT '操作人',
  `content` varchar(1000) DEFAULT NULL COMMENT '动作内容（时间轴展示）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_cv` (`critical_id`,`action_at`),
  KEY `idx_type` (`action_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='危急值处置时间轴（每一步留痕）';
