-- =====================================================================
-- 阳性判定规则（检验异常 + 影像结节）表结构
-- 幂等脚本：可重复执行；AdminApi 启动时由 PositiveRuleBootstrap 自动执行
-- 规则数据不写死在本文件：启动时若 exam_positive_rule 为空，
-- 由 PositiveRuleBootstrap 从 classpath:positive-rules-seed.json 灌入
-- =====================================================================

-- 规则主表：LAB=检验项目规则（倍数/切点/定性），IMG=影像器官结节规则
CREATE TABLE IF NOT EXISTS `exam_positive_rule` (
  `rule_id`     bigint       NOT NULL AUTO_INCREMENT COMMENT '主键',
  `rule_scope`  varchar(8)   NOT NULL DEFAULT 'LAB' COMMENT '规则域 LAB检验/IMG影像',
  `rule_code`   varchar(64)  DEFAULT '' COMMENT '项目编码（与LIS/PACS对齐，可空）',
  `rule_name`   varchar(128) NOT NULL COMMENT '规则名：检验项目名/器官名',
  `aliases`     varchar(255) DEFAULT '' COMMENT '别名，英文逗号分隔',
  `mode`        varchar(24)  NOT NULL COMMENT '算法 ratio_high/ratio_low/abs_high/abs_low/abs_both/qual_plus/qual_positive/nodule',
  `unit`        varchar(32)  DEFAULT '' COMMENT '单位',
  `tiers_json`  text COMMENT '阈值配置JSON，档位数组必须从重到轻',
  `noref_level` char(1)      DEFAULT '' COMMENT '缺参考范围时的默认级别',
  `level`       char(1)      DEFAULT '' COMMENT '定性阳性项目固定级别',
  `priority`    int          NOT NULL DEFAULT 100 COMMENT '匹配优先级，数字小者优先',
  `enabled`     tinyint      NOT NULL DEFAULT 1 COMMENT '是否启用',
  `evidence`    varchar(500) DEFAULT '' COMMENT '阈值依据（实测样本）',
  `remark`      varchar(200) DEFAULT '' COMMENT '备注',
  `created_at`  datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`  datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `is_deleted`  tinyint      NOT NULL DEFAULT 0 COMMENT '逻辑删除',
  PRIMARY KEY (`rule_id`),
  UNIQUE KEY `uk_scope_name` (`rule_scope`,`rule_name`),
  KEY `idx_scope_mode` (`rule_scope`,`mode`,`enabled`),
  KEY `idx_code` (`rule_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='阳性判定规则（检验+影像）';

-- 影像结节命中明细：一条影像结果可命中多个结节句
CREATE TABLE IF NOT EXISTS `exam_positive_nodule` (
  `finding_id`    bigint       NOT NULL AUTO_INCREMENT COMMENT '主键',
  `institution_id` bigint      DEFAULT NULL COMMENT '机构ID',
  `campus_id`     bigint       DEFAULT NULL COMMENT '院区ID',
  `visit_id`      bigint       DEFAULT NULL COMMENT '体检记录ID',
  `result_id`     bigint       NOT NULL COMMENT 'exam_result.id',
  `item_code`     varchar(32)  DEFAULT '' COMMENT '项目编码',
  `item_name`     varchar(128) DEFAULT '' COMMENT '项目名称',
  `organ`         varchar(32)  DEFAULT '' COMMENT '器官：甲状腺/乳腺/肺/肝/肾/胆囊/子宫附件/前列腺/其他',
  `site`          varchar(64)  DEFAULT '' COMMENT '具体部位：左叶/右乳外上/右肺上叶',
  `echo`          varchar(64)  DEFAULT '' COMMENT '回声/密度：低回声/无回声/磨玻璃/实性',
  `size_text`     varchar(128) DEFAULT '' COMMENT '尺寸原文',
  `size_max_mm`   decimal(8,2) DEFAULT NULL COMMENT '最大径(mm)',
  `size_count`    int          DEFAULT NULL COMMENT '测量维度个数',
  `grade_system`  varchar(16)  DEFAULT '' COMMENT '分级体系 C-TIRADS/BI-RADS/Lung-RADS',
  `grade_value`   varchar(16)  DEFAULT '' COMMENT '分级值 3/4A/4B/5',
  `level`         char(1)      DEFAULT '' COMMENT '判定级别 A/B/C/D，空=不报',
  `pattern_id`    varchar(16)  DEFAULT '' COMMENT '命中的尺寸模式 P1-P7',
  `negated`       tinyint      NOT NULL DEFAULT 0 COMMENT '是否否定句',
  `sentence`      varchar(500) DEFAULT '' COMMENT '命中的原句',
  `scan_version`  varchar(16)  DEFAULT '' COMMENT '规则版本',
  `created_at`    datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`finding_id`),
  KEY `idx_result` (`result_id`),
  KEY `idx_visit_level` (`visit_id`,`level`),
  KEY `idx_organ` (`organ`,`level`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='影像结节命中明细';

-- 未命中/走兜底的项目清单（供规则迭代：攒够样本就补一条项目规则）
CREATE OR REPLACE VIEW `v_positive_rule_unmatched` AS
SELECT p.item_code,
       COUNT(*)                AS cnt,
       MIN(p.created_at)       AS first_seen,
       MAX(p.judge_rule)       AS sample_rule
FROM exam_positive p
WHERE p.judge_rule LIKE '%兜底%'
   OR p.judge_rule LIKE '%未配置%'
   OR p.judge_rule LIKE '%异常标志%'
GROUP BY p.item_code
ORDER BY cnt DESC;
