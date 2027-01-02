-- ============================================================
-- S4 / N10 数据归档与备份（2027-01-02）
-- 目标：每日 mysqldump + 保留 N 天；历史体检数据按年度归档成 CSV；提供归档批次台账
-- ============================================================
SET NAMES utf8mb4;

-- 1) 备份记录
CREATE TABLE IF NOT EXISTS `sys_backup_record` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `file_name` VARCHAR(200) NOT NULL,
  `file_path` VARCHAR(500) NOT NULL,
  `file_size` BIGINT NOT NULL DEFAULT 0 COMMENT '字节',
  `cost_ms` BIGINT NOT NULL DEFAULT 0,
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '1 成功 / 0 失败',
  `message` VARCHAR(500) DEFAULT NULL,
  `backup_type` VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL 手动 / AUTO 定时',
  `operator` VARCHAR(64) DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_sbr_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据库备份记录';

-- 2) 归档批次（一次归档 = 一批，可查某年某表归档了多少行、落在哪个文件）
CREATE TABLE IF NOT EXISTS `sys_archive_batch` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `batch_no` VARCHAR(32) NOT NULL COMMENT 'AR-yyyyMMdd-HHmmss',
  `table_name` VARCHAR(64) NOT NULL,
  `date_column` VARCHAR(64) NOT NULL,
  `cutoff_year` INT NOT NULL COMMENT '归档该年（含）之前的数据',
  `row_count` BIGINT NOT NULL DEFAULT 0,
  `file_path` VARCHAR(500) DEFAULT NULL,
  `file_size` BIGINT NOT NULL DEFAULT 0,
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '1 成功 / 0 失败',
  `message` VARCHAR(500) DEFAULT NULL,
  `operator` VARCHAR(64) DEFAULT NULL,
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sab_no_table` (`batch_no`, `table_name`),
  KEY `idx_sab_year` (`cutoff_year`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据归档批次';

-- 3) 参数
INSERT INTO `sys_param` (`param_key`, `param_value`, `param_name`, `group_code`, `remark`)
VALUES ('backup.dir', 'D:\\DownLoad\\hms-backup', '备份与归档目录', 'backup', 'mysqldump 文件与归档 CSV 落地目录，需保证磁盘空间')
ON DUPLICATE KEY UPDATE `remark` = VALUES(`remark`);

INSERT INTO `sys_param` (`param_key`, `param_value`, `param_name`, `group_code`, `remark`)
VALUES ('backup.keep.days', '30', '备份保留天数', 'backup', '超过该天数的备份文件会被「清理过期备份」删除')
ON DUPLICATE KEY UPDATE `remark` = VALUES(`remark`);

INSERT INTO `sys_param` (`param_key`, `param_value`, `param_name`, `group_code`, `remark`)
VALUES ('backup.mysqldump', 'D:/Program/mysql8/bin/mysqldump.exe', 'mysqldump 路径', 'backup', '服务器上 mysqldump 可执行文件路径')
ON DUPLICATE KEY UPDATE `remark` = VALUES(`remark`);
