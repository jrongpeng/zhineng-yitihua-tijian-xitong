-- 体检系统扩展（打印/样本/单位业务）表结构 v1.0
-- 依据《体检系统_功能规划与表结构.md》第四章，幂等（CREATE TABLE IF NOT EXISTS）
-- 全部为新增表，不改动任何现有表。

-- ===== 打印（2 张）=====
CREATE TABLE IF NOT EXISTS `pe_print_task` (
  `print_task_id`     BIGINT UNSIGNED NOT NULL COMMENT '打印任务ID',
  `print_type`        TINYINT      NOT NULL COMMENT '类型：1导检单/2条码单/3检验条码/4检查单/5报告',
  `print_type_name`   VARCHAR(20)  DEFAULT NULL COMMENT '类型名称',
  `template_id`       VARCHAR(32)  DEFAULT NULL COMMENT '检查单模板ID（print_type=4时）',
  `template_name`     VARCHAR(100) DEFAULT NULL COMMENT '模板名称快照',
  `person_id`         VARCHAR(32)  NOT NULL COMMENT '人员ID',
  `exam_no`           VARCHAR(32)  NOT NULL COMMENT '体检号',
  `person_name`       VARCHAR(50)  DEFAULT NULL COMMENT '姓名快照',
  `print_count`       INT          NOT NULL DEFAULT 1 COMMENT '第几次打印（补打递增）',
  `reprint_flag`      TINYINT      NOT NULL DEFAULT 0 COMMENT '是否补打：1是/0否',
  `reprint_reason`    VARCHAR(100) DEFAULT NULL COMMENT '补打原因',
  `printer_name`      VARCHAR(100) DEFAULT NULL COMMENT '打印机',
  `print_status`      TINYINT      NOT NULL DEFAULT 0 COMMENT '状态：0待打印/1已打印/2失败',
  `print_status_name` VARCHAR(10)  DEFAULT NULL COMMENT '状态名称',
  `fail_reason`       VARCHAR(200) DEFAULT NULL COMMENT '失败原因',
  `operator_id`       VARCHAR(32)  DEFAULT NULL COMMENT '操作人ID',
  `operator_name`     VARCHAR(50)  DEFAULT NULL COMMENT '操作人',
  `print_time`        DATETIME     DEFAULT NULL COMMENT '打印时间',
  `create_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`       DATETIME     DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`print_task_id`),
  KEY `idx_exam_no` (`exam_no`),
  KEY `idx_person_type` (`person_id`, `print_type`),
  KEY `idx_time` (`print_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='打印任务表';

CREATE TABLE IF NOT EXISTS `pe_print_task_item` (
  `task_item_id`     BIGINT UNSIGNED NOT NULL COMMENT '明细ID',
  `print_task_id`    BIGINT UNSIGNED NOT NULL COMMENT '打印任务ID',
  `ref_type`         TINYINT      NOT NULL DEFAULT 2 COMMENT '引用类型：1组合项目/2体检项目',
  `ref_id`           VARCHAR(32)  DEFAULT NULL COMMENT '引用ID',
  `ref_code`         VARCHAR(32)  DEFAULT NULL COMMENT '引用编码',
  `ref_name`         VARCHAR(100) DEFAULT NULL COMMENT '引用名称快照',
  `hospital_department_name` VARCHAR(100) DEFAULT NULL COMMENT '科室',
  `barcode`          VARCHAR(64)  DEFAULT NULL COMMENT '条码内容（体检号+项目码）',
  `sort`             INT          NOT NULL DEFAULT 0 COMMENT '排序',
  `create_time`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`task_item_id`),
  KEY `idx_task` (`print_task_id`, `sort`),
  KEY `idx_barcode` (`barcode`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='打印任务明细表';

-- ===== 样本（2 张）=====
CREATE TABLE IF NOT EXISTS `pe_sample` (
  `sample_id`         BIGINT UNSIGNED NOT NULL COMMENT '样本ID',
  `sample_no`         VARCHAR(32)  NOT NULL COMMENT '样本号，唯一',
  `barcode`           VARCHAR(64)  DEFAULT NULL COMMENT '条码内容',
  `sample_type`       TINYINT      NOT NULL COMMENT '样本类型：1血/2尿/3便/4其他',
  `sample_type_name`  VARCHAR(10)  DEFAULT NULL COMMENT '样本类型名称',
  `container_name`    VARCHAR(50)  DEFAULT NULL COMMENT '容器（紫管/黄管/尿杯）',
  `person_id`         VARCHAR(32)  NOT NULL COMMENT '人员ID',
  `exam_no`           VARCHAR(32)  NOT NULL COMMENT '体检号',
  `person_name`       VARCHAR(50)  DEFAULT NULL COMMENT '姓名',
  `sex_name`          VARCHAR(10)  DEFAULT NULL COMMENT '性别',
  `age`               INT          DEFAULT NULL COMMENT '年龄',
  `org_name`          VARCHAR(100) DEFAULT NULL COMMENT '单位',
  `collect_status`    TINYINT      NOT NULL DEFAULT 0 COMMENT '0待采集/1已采集/2已确认/3已送检/4已接收/5已出结果/9已作废',
  `collect_status_name` VARCHAR(10) DEFAULT NULL COMMENT '状态名称',
  `collect_by`        VARCHAR(50)  DEFAULT NULL COMMENT '采集人',
  `collect_time`      DATETIME     DEFAULT NULL COMMENT '采集时间',
  `confirm_by`        VARCHAR(50)  DEFAULT NULL COMMENT '确认人',
  `confirm_time`      DATETIME     DEFAULT NULL COMMENT '确认时间',
  `send_time`         DATETIME     DEFAULT NULL COMMENT '送检时间',
  `receive_by`        VARCHAR(50)  DEFAULT NULL COMMENT '接收人',
  `receive_time`      DATETIME     DEFAULT NULL COMMENT '接收时间',
  `remark`            VARCHAR(200) DEFAULT NULL COMMENT '备注（溶血/量不足）',
  `create_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`       DATETIME     DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`sample_id`),
  UNIQUE KEY `uk_sample_no` (`sample_no`),
  KEY `idx_exam_no` (`exam_no`),
  KEY `idx_status_type` (`collect_status`, `sample_type`),
  KEY `idx_collect_time` (`collect_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='样本表';

CREATE TABLE IF NOT EXISTS `pe_sample_item` (
  `sample_item_id`        BIGINT UNSIGNED NOT NULL COMMENT '关联ID',
  `sample_id`             BIGINT UNSIGNED NOT NULL COMMENT '样本ID',
  `examination_item_id`   VARCHAR(32)  NOT NULL COMMENT '体检项目ID',
  `examination_item_code` VARCHAR(32)  DEFAULT NULL COMMENT '项目编码',
  `examination_item_name` VARCHAR(100) DEFAULT NULL COMMENT '项目名称快照',
  `hospital_department_name` VARCHAR(100) DEFAULT NULL COMMENT '执行科室',
  `result_status`         TINYINT      NOT NULL DEFAULT 0 COMMENT '0未出结果/1已出结果',
  `create_time`           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`sample_item_id`),
  UNIQUE KEY `uk_sample_item` (`sample_id`, `examination_item_id`),
  KEY `idx_item` (`examination_item_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='样本与体检项目关联表';

-- ===== 单位业务（7 张）=====
CREATE TABLE IF NOT EXISTS `pe_org_roster_batch` (
  `batch_id`        BIGINT UNSIGNED NOT NULL COMMENT '批次ID',
  `batch_no`        VARCHAR(32)  NOT NULL COMMENT '批次号，唯一',
  `org_id`          VARCHAR(32)  NOT NULL COMMENT '单位ID',
  `org_name`        VARCHAR(100) DEFAULT NULL COMMENT '单位名称',
  `batch_name`      VARCHAR(100) DEFAULT NULL COMMENT '批次名称（如2025年3月入职体检）',
  `source_type`     TINYINT      NOT NULL DEFAULT 1 COMMENT '来源：1Excel/2接口',
  `total_count`     INT          NOT NULL DEFAULT 0 COMMENT '总行数',
  `success_count`   INT          NOT NULL DEFAULT 0 COMMENT '成功行数',
  `fail_count`      INT          NOT NULL DEFAULT 0 COMMENT '失败行数',
  `import_status`   TINYINT      NOT NULL DEFAULT 0 COMMENT '0处理中/1全部成功/2部分失败/3失败',
  `import_status_name` VARCHAR(10) DEFAULT NULL COMMENT '状态名称',
  `error_file_url`  VARCHAR(300) DEFAULT NULL COMMENT '失败明细文件',
  `operator_name`   VARCHAR(50)  DEFAULT NULL COMMENT '导入人',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`batch_id`),
  UNIQUE KEY `uk_batch_no` (`batch_no`),
  KEY `idx_org` (`org_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单位名单导入批次表';

CREATE TABLE IF NOT EXISTS `pe_org_roster` (
  `roster_id`       BIGINT UNSIGNED NOT NULL COMMENT '名单ID',
  `batch_id`        BIGINT UNSIGNED DEFAULT NULL COMMENT '导入批次ID',
  `org_id`          VARCHAR(32)  NOT NULL COMMENT '单位ID',
  `org_name`        VARCHAR(100) DEFAULT NULL COMMENT '单位名称',
  `department`      VARCHAR(100) DEFAULT NULL COMMENT '部门',
  `person_name`     VARCHAR(50)  NOT NULL COMMENT '姓名',
  `sex`             TINYINT      DEFAULT NULL COMMENT '性别：1男/2女',
  `id_card`         VARCHAR(18)  DEFAULT NULL COMMENT '身份证号',
  `phone`           VARCHAR(20)  DEFAULT NULL COMMENT '手机号',
  `birthday`        DATE         DEFAULT NULL COMMENT '出生日期',
  `marital_status`  TINYINT      DEFAULT NULL COMMENT '婚姻状况',
  `org_combo_id`    VARCHAR(32)  DEFAULT NULL COMMENT '分配的套餐（单位套餐ID）',
  `combo_name`      VARCHAR(100) DEFAULT NULL COMMENT '套餐名称快照',
  `exam_no`         VARCHAR(32)  DEFAULT NULL COMMENT '登记后生成的体检号',
  `roster_status`   TINYINT      NOT NULL DEFAULT 0 COMMENT '0待登记/1已登记/2已体检/3已退检/9已作废',
  `roster_status_name` VARCHAR(10) DEFAULT NULL COMMENT '状态名称',
  `register_time`   DATETIME     DEFAULT NULL COMMENT '登记时间',
  `fail_reason`     VARCHAR(200) DEFAULT NULL COMMENT '导入失败原因',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`     DATETIME     DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`roster_id`),
  KEY `idx_batch` (`batch_id`),
  KEY `idx_org_status` (`org_id`, `roster_status`),
  KEY `idx_id_card` (`id_card`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单位名单人员表';

CREATE TABLE IF NOT EXISTS `pe_org_combo` (
  `org_combo_id`    BIGINT UNSIGNED NOT NULL COMMENT '单位套餐ID',
  `org_id`          VARCHAR(32)  NOT NULL COMMENT '单位ID',
  `org_name`        VARCHAR(100) DEFAULT NULL COMMENT '单位名称',
  `combo_id`        VARCHAR(32)  NOT NULL COMMENT '套餐ID（baseCombo）',
  `combo_code`      VARCHAR(32)  DEFAULT NULL COMMENT '套餐编码',
  `combo_name`      VARCHAR(100) DEFAULT NULL COMMENT '套餐名称',
  `original_price`  DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '套餐原价',
  `agreement_price` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '协议价',
  `discount`        DECIMAL(5,2) NOT NULL DEFAULT 1.00 COMMENT '折扣，1=不打折',
  `effective_date`  DATE         DEFAULT NULL COMMENT '生效日期',
  `expire_date`     DATE         DEFAULT NULL COMMENT '失效日期',
  `person_limit`    INT          DEFAULT NULL COMMENT '约定人数上限',
  `used_count`      INT          NOT NULL DEFAULT 0 COMMENT '已使用人数',
  `active_flag`     TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  `active_flag_name` VARCHAR(4)  DEFAULT NULL COMMENT '状态名称',
  `memo`            VARCHAR(200) DEFAULT NULL COMMENT '备注',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`     DATETIME     DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`org_combo_id`),
  UNIQUE KEY `uk_org_combo` (`org_id`, `combo_id`),
  KEY `idx_combo` (`combo_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单位套餐表';

CREATE TABLE IF NOT EXISTS `pe_org_combo_item` (
  `org_combo_item_id` BIGINT UNSIGNED NOT NULL COMMENT '明细ID',
  `org_combo_id`    BIGINT UNSIGNED NOT NULL COMMENT '单位套餐ID',
  `item_type`       TINYINT      NOT NULL DEFAULT 2 COMMENT '1组合项目/2体检项目',
  `ref_id`          VARCHAR(32)  NOT NULL COMMENT '引用ID',
  `ref_code`        VARCHAR(32)  DEFAULT NULL COMMENT '引用编码',
  `ref_name`        VARCHAR(100) DEFAULT NULL COMMENT '引用名称快照',
  `price`           DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '单价',
  `discount`        DECIMAL(5,2) NOT NULL DEFAULT 1.00 COMMENT '折扣',
  `required_flag`   TINYINT      NOT NULL DEFAULT 1 COMMENT '是否必检：1是/0可选加项',
  `sort`            INT          NOT NULL DEFAULT 0 COMMENT '排序',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`org_combo_item_id`),
  KEY `idx_org_combo` (`org_combo_id`, `sort`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单位套餐明细表';

CREATE TABLE IF NOT EXISTS `pe_org_combo_assign` (
  `assign_id`       BIGINT UNSIGNED NOT NULL COMMENT '分配ID',
  `org_id`          VARCHAR(32)  NOT NULL COMMENT '单位ID',
  `org_name`        VARCHAR(100) DEFAULT NULL COMMENT '单位名称',
  `department`      VARCHAR(100) DEFAULT NULL COMMENT '部门（空=全单位）',
  `org_combo_id`    BIGINT UNSIGNED NOT NULL COMMENT '单位套餐ID',
  `combo_name`      VARCHAR(100) DEFAULT NULL COMMENT '套餐名称快照',
  `person_count`    INT          DEFAULT NULL COMMENT '人数（空=不限）',
  `effective_date`  DATE         DEFAULT NULL COMMENT '生效日期',
  `expire_date`     DATE         DEFAULT NULL COMMENT '失效日期',
  `active_flag`     TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用/0停用',
  `memo`            VARCHAR(200) DEFAULT NULL COMMENT '备注',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`assign_id`),
  KEY `idx_org_dept` (`org_id`, `department`),
  KEY `idx_org_combo` (`org_combo_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单位套餐分配表';

CREATE TABLE IF NOT EXISTS `pe_org_settlement` (
  `settlement_id`   BIGINT UNSIGNED NOT NULL COMMENT '结算单ID',
  `settlement_no`   VARCHAR(32)  NOT NULL COMMENT '结算单号，唯一',
  `org_id`          VARCHAR(32)  NOT NULL COMMENT '单位ID',
  `org_name`        VARCHAR(100) DEFAULT NULL COMMENT '单位名称',
  `period_start`    DATE         NOT NULL COMMENT '结算周期起',
  `period_end`      DATE         NOT NULL COMMENT '结算周期止',
  `person_count`    INT          NOT NULL DEFAULT 0 COMMENT '体检人数',
  `total_amount`    DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '应收合计',
  `discount_amount` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '优惠金额',
  `receivable_amount` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '应收净额',
  `received_amount` DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '已收金额',
  `unpaid_amount`   DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '未收金额',
  `settle_status`   TINYINT      NOT NULL DEFAULT 0 COMMENT '0待结算/1部分结算/2已结算/3已作废',
  `settle_status_name` VARCHAR(10) DEFAULT NULL COMMENT '状态名称',
  `settle_method`   TINYINT      DEFAULT NULL COMMENT '1现金/2转账/3挂账',
  `settle_method_name` VARCHAR(10) DEFAULT NULL COMMENT '结算方式名称',
  `settle_time`     DATETIME     DEFAULT NULL COMMENT '结算时间',
  `invoice_no`      VARCHAR(50)  DEFAULT NULL COMMENT '发票号',
  `operator_name`   VARCHAR(50)  DEFAULT NULL COMMENT '经办人',
  `memo`            VARCHAR(200) DEFAULT NULL COMMENT '备注',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`     DATETIME     DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`settlement_id`),
  UNIQUE KEY `uk_settlement_no` (`settlement_no`),
  KEY `idx_org_period` (`org_id`, `period_start`, `period_end`),
  KEY `idx_status` (`settle_status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单位结算单表';

CREATE TABLE IF NOT EXISTS `pe_org_settlement_item` (
  `settlement_item_id` BIGINT UNSIGNED NOT NULL COMMENT '明细ID',
  `settlement_id`   BIGINT UNSIGNED NOT NULL COMMENT '结算单ID',
  `exam_no`         VARCHAR(32)  NOT NULL COMMENT '体检号',
  `person_name`     VARCHAR(50)  DEFAULT NULL COMMENT '姓名',
  `department`      VARCHAR(100) DEFAULT NULL COMMENT '部门',
  `combo_name`      VARCHAR(100) DEFAULT NULL COMMENT '套餐',
  `amount`          DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '应结金额',
  `paid_flag`       TINYINT      NOT NULL DEFAULT 0 COMMENT '是否已结：1是/0否',
  `paid_amount`     DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '已结金额',
  `exam_date`       DATE         DEFAULT NULL COMMENT '体检日期',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`settlement_item_id`),
  UNIQUE KEY `uk_settlement_exam` (`settlement_id`, `exam_no`),
  KEY `idx_exam_no` (`exam_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='单位结算明细表';
