-- ============================================================================
-- N9+ C 端增强：健康问卷推荐套餐 / 电子会员卡 / 积分 / 检前须知
-- 说明：三张表由 CPortalExtController#bootstrap 幂等建表，本脚本用于留档与手工初始化。
-- ============================================================================

CREATE TABLE IF NOT EXISTS `pe_c_member` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `institution_id` bigint NOT NULL DEFAULT 1000000000000000001,
  `member_no` varchar(20) NOT NULL COMMENT '会员号 M+8位流水',
  `pe_no` varchar(32) NOT NULL COMMENT '体检号（唯一，一个体检号一张卡）',
  `name` varchar(64) DEFAULT NULL,
  `level` varchar(16) NOT NULL DEFAULT 'SILVER' COMMENT 'SILVER/GOLD/PLATINUM/DIAMOND',
  `points` int NOT NULL DEFAULT 0 COMMENT '当前可用积分',
  `points_total` int NOT NULL DEFAULT 0 COMMENT '累计积分（决定等级）',
  `join_date` date DEFAULT NULL,
  `expire_date` date DEFAULT NULL,
  `status` tinyint NOT NULL DEFAULT 1,
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_member_no` (`member_no`),
  UNIQUE KEY `uk_pe_no` (`pe_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='C 端电子会员卡';

CREATE TABLE IF NOT EXISTS `pe_c_member_point` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `member_no` varchar(20) NOT NULL,
  `change_points` int NOT NULL DEFAULT 0,
  `biz_type` varchar(16) NOT NULL DEFAULT 'MIGRATE' COMMENT 'MIGRATE/VISIT/FEEDBACK/INTERPRET/REDEEM/ADJUST',
  `biz_ref` varchar(64) DEFAULT NULL,
  `remark` varchar(200) DEFAULT NULL,
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_member_time` (`member_no`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会员积分明细';

CREATE TABLE IF NOT EXISTS `pe_c_quiz_answer` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `pe_no` varchar(32) NOT NULL,
  `answers` varchar(1000) DEFAULT NULL COMMENT '扁平化答案 k=v&k=v',
  `top_pkg_id` bigint DEFAULT NULL,
  `top_pkg_name` varchar(100) DEFAULT NULL,
  `top_names` varchar(300) DEFAULT NULL COMMENT '推荐前 3 名',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_pe_no_time` (`pe_no`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='C 端健康问卷答案与推荐结果';
