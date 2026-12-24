-- =============================================================================
-- 检查单设置 · 增量 DDL 与权限初始化（幂等，可重复执行）
-- 表：pe_check_sheet_template / pe_check_sheet_template_item / pe_check_sheet_print_config
-- 可由 CheckSheetBootstrap 启动时自动执行，也可手工导入：
--   mysql -uhms -p hms < sql/check-sheet-upgrade.sql
-- =============================================================================
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `pe_check_sheet_template` (
  `check_sheet_template_id`  BIGINT UNSIGNED NOT NULL COMMENT '检查单模板ID（雪花ID）',
  `template_code`            VARCHAR(32)     NOT NULL COMMENT '模板编码，唯一，如 JCD100001',
  `template_name`            VARCHAR(100)    NOT NULL COMMENT '模板名称',
  `alphabet`                 VARCHAR(10)     DEFAULT NULL COMMENT '字母索引，拼音首字母',
  `hospital_id`              VARCHAR(32)     DEFAULT NULL COMMENT '院区ID，空表示全院通用',
  `hospital_name`            VARCHAR(100)    DEFAULT NULL COMMENT '院区名称（冗余）',
  `examination_category`     INT             DEFAULT NULL COMMENT '体检类别编码，字典 examinationCategory',
  `examination_category_name` VARCHAR(50)    DEFAULT NULL COMMENT '体检类别名称',
  `sex_limit`                TINYINT         NOT NULL DEFAULT 3 COMMENT '性别限制：3不限/2女/1男',
  `sex_limit_name`           VARCHAR(10)     DEFAULT NULL COMMENT '性别限制名称',
  `marital_status`           TINYINT         DEFAULT NULL COMMENT '婚姻限制编码',
  `marital_status_name`      VARCHAR(20)     DEFAULT NULL COMMENT '婚姻限制名称',
  `default_flag`             TINYINT         NOT NULL DEFAULT 0 COMMENT '是否默认模板：1是/0否',
  `default_flag_name`        VARCHAR(4)      DEFAULT NULL COMMENT '是否默认名称',
  `active_flag`              TINYINT         NOT NULL DEFAULT 1 COMMENT '状态：1启用/0停用',
  `active_flag_name`         VARCHAR(4)      DEFAULT NULL COMMENT '状态名称',
  `sort`                     INT             NOT NULL DEFAULT 0 COMMENT '排序号',
  `memo`                     VARCHAR(200)    DEFAULT NULL COMMENT '备注',
  `create_time`              DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time`              DATETIME        DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `create_by`                VARCHAR(64)     DEFAULT NULL COMMENT '创建人',
  `update_by`                VARCHAR(64)     DEFAULT NULL COMMENT '更新人',
  PRIMARY KEY (`check_sheet_template_id`),
  UNIQUE KEY `uk_template_code` (`template_code`),
  KEY `idx_hospital_category` (`hospital_id`, `examination_category`),
  KEY `idx_default_flag` (`default_flag`),
  KEY `idx_active_sort` (`active_flag`, `sort`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
  COMMENT='检查单模板主表';

CREATE TABLE IF NOT EXISTS `pe_check_sheet_template_item` (
  `item_id`                    BIGINT UNSIGNED NOT NULL COMMENT '明细ID（雪花ID）',
  `check_sheet_template_id`    BIGINT UNSIGNED NOT NULL COMMENT '所属检查单模板ID',
  `item_type`                  TINYINT         NOT NULL DEFAULT 2 COMMENT '类型：1组合项目/2体检项目/3分组标题/4固定文本',
  `item_type_name`             VARCHAR(20)     DEFAULT NULL COMMENT '类型名称',
  `ref_id`                     VARCHAR(32)     DEFAULT NULL COMMENT '引用ID（组合项目/体检项目）',
  `ref_code`                   VARCHAR(32)     DEFAULT NULL COMMENT '引用编码',
  `ref_name`                   VARCHAR(100)    DEFAULT NULL COMMENT '引用名称快照',
  `hospital_department_id`     VARCHAR(32)     DEFAULT NULL COMMENT '所属科室ID',
  `hospital_department_name`   VARCHAR(100)    DEFAULT NULL COMMENT '所属科室名称',
  `group_title`                VARCHAR(100)    DEFAULT NULL COMMENT '分组标题',
  `display_name`               VARCHAR(100)    DEFAULT NULL COMMENT '打印显示名（可改写原名）',
  `sort`                       INT             NOT NULL DEFAULT 0 COMMENT '显示顺序',
  `print_flag`                 TINYINT         NOT NULL DEFAULT 1 COMMENT '是否打印：1是/0否',
  `print_flag_name`            VARCHAR(4)      DEFAULT NULL COMMENT '是否打印名称',
  `new_page_flag`              TINYINT         NOT NULL DEFAULT 0 COMMENT '是否另起一页：1是/0否',
  `new_page_flag_name`         VARCHAR(4)      DEFAULT NULL COMMENT '另起一页名称',
  `create_time`                DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time`                DATETIME        DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`item_id`),
  KEY `idx_template_sort` (`check_sheet_template_id`, `sort`),
  KEY `idx_ref` (`item_type`, `ref_id`),
  KEY `idx_department` (`hospital_department_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
  COMMENT='检查单模板明细表';

CREATE TABLE IF NOT EXISTS `pe_check_sheet_print_config` (
  `config_id`                 BIGINT UNSIGNED NOT NULL COMMENT '打印参数ID（雪花ID）',
  `check_sheet_template_id`   BIGINT UNSIGNED NOT NULL COMMENT '所属检查单模板ID',
  `paper_size`                VARCHAR(20)     NOT NULL DEFAULT 'A4' COMMENT '纸张：A4/A5/A4-2',
  `orientation`               TINYINT         NOT NULL DEFAULT 1 COMMENT '方向：1纵向/2横向',
  `orientation_name`          VARCHAR(10)     DEFAULT NULL COMMENT '方向名称',
  `margin_top`                DECIMAL(5,1)    NOT NULL DEFAULT 15.0 COMMENT '上边距(mm)',
  `margin_bottom`             DECIMAL(5,1)    NOT NULL DEFAULT 15.0 COMMENT '下边距(mm)',
  `margin_left`               DECIMAL(5,1)    NOT NULL DEFAULT 15.0 COMMENT '左边距(mm)',
  `margin_right`              DECIMAL(5,1)    NOT NULL DEFAULT 15.0 COMMENT '右边距(mm)',
  `title_font_size`           TINYINT         NOT NULL DEFAULT 16 COMMENT '标题字号(pt)',
  `body_font_size`            TINYINT         NOT NULL DEFAULT 10 COMMENT '正文字号(pt)',
  `header_text`               VARCHAR(200)    DEFAULT NULL COMMENT '页眉文本',
  `footer_text`               VARCHAR(200)    DEFAULT NULL COMMENT '页脚文本',
  `show_logo_flag`            TINYINT         NOT NULL DEFAULT 1 COMMENT '打印院徽：1是/0否',
  `show_barcode_flag`         TINYINT         NOT NULL DEFAULT 1 COMMENT '打印条码：1是/0否',
  `show_qr_flag`              TINYINT         NOT NULL DEFAULT 0 COMMENT '打印二维码：1是/0否',
  `print_copies`              TINYINT         NOT NULL DEFAULT 1 COMMENT '打印份数1-5',
  `duplex_flag`               TINYINT         NOT NULL DEFAULT 0 COMMENT '双面打印：1是/0否',
  `duplex_flag_name`          VARCHAR(4)      DEFAULT NULL COMMENT '双面打印名称',
  `create_time`               DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time`               DATETIME        DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`config_id`),
  UNIQUE KEY `uk_template` (`check_sheet_template_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci
  COMMENT='检查单打印参数表';

-- 编码全局序列（JCD + 6 位数字，复用 sys_code_seq；若 V4 已建表则跳过）
CREATE TABLE IF NOT EXISTS `sys_code_seq` (
  `id`          BIGINT      NOT NULL AUTO_INCREMENT COMMENT 'primary key',
  `created_at`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='knowledge base code sequence';

-- 权限点：checkSheet:list / add / edit / delete / preview
INSERT INTO sys_menu (id, parent_id, menu_code, menu_name, menu_type, sort_no) VALUES
(100, 0, 'checkSheet', '检查单设置', 1, 9),
(101, 100, 'checkSheet:list', '检查单模板列表', 2, 1),
(102, 100, 'checkSheet:add', '新增模板', 3, 2),
(103, 100, 'checkSheet:edit', '编辑模板', 3, 3),
(104, 100, 'checkSheet:delete', '删除模板', 3, 4),
(105, 100, 'checkSheet:preview', '预览打印', 3, 5)
ON DUPLICATE KEY UPDATE menu_code = VALUES(menu_code), menu_name = VALUES(menu_name),
  parent_id = VALUES(parent_id), menu_type = VALUES(menu_type), sort_no = VALUES(sort_no);

-- 管理员角色（role_id=1）授予全部检查单权限
INSERT INTO sys_role_menu (role_id, menu_id) VALUES
(1, 100), (1, 101), (1, 102), (1, 103), (1, 104), (1, 105)
ON DUPLICATE KEY UPDATE role_id = VALUES(role_id);
