-- ============================================================================
-- 线上体检系统(v7.29)字段对齐脚本
-- 来源：http://my.fanjinkj.cn:9886 真实接口返回字段
-- 范围：核心体检流程 - 体检项目 / 组合项目 / 套餐
-- 特性：幂等（列不存在才添加），可重复执行
-- ============================================================================

DELIMITER $$

DROP PROCEDURE IF EXISTS hms_add_col $$
CREATE PROCEDURE hms_add_col(IN p_table VARCHAR(64), IN p_col VARCHAR(64), IN p_def TEXT)
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND COLUMN_NAME = p_col
    ) THEN
        SET @sql = CONCAT('ALTER TABLE `', p_table, '` ADD COLUMN `', p_col, '` ', p_def);
        PREPARE stmt FROM @sql;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END $$

DELIMITER ;

-- ---------------------------------------------------------------------------
-- 1. 体检项目 pe_exam_item  ←  线上 examination_item 接口字段
-- ---------------------------------------------------------------------------
CALL hms_add_col('pe_exam_item', 'data_type_name',        "varchar(20) COMMENT '数据类型名称(线上dataTypeName)'");
CALL hms_add_col('pe_exam_item', 'mutual_confirm_code',   "varchar(64) COMMENT '互认编码(线上mutualConfirmCode)'");
CALL hms_add_col('pe_exam_item', 'mutual_confirm_name',   "varchar(128) COMMENT '互认名称(线上mutualConfirmName)'");
CALL hms_add_col('pe_exam_item', 'need_result_flag',      "tinyint DEFAULT NULL COMMENT '是否需要结果 1是0否(线上needResultFlag)'");
CALL hms_add_col('pe_exam_item', 'dept_summary_flag',     "tinyint DEFAULT NULL COMMENT '是否科室小结(线上departmentSummaryFlag)'");
CALL hms_add_col('pe_exam_item', 'specific_category_value', "varchar(200) COMMENT '特定分类值(线上specificCategoryValue)'");
CALL hms_add_col('pe_exam_item', 'abnormal_tip_value',    "varchar(200) COMMENT '异常提示值(线上abnormalTipValue)'");
CALL hms_add_col('pe_exam_item', 'reference_value',       "varchar(200) COMMENT '参考值(线上referenceValue)'");
CALL hms_add_col('pe_exam_item', 'wechat_show_flag',      "tinyint DEFAULT NULL COMMENT '是否微信展示(线上wechatShow)'");
CALL hms_add_col('pe_exam_item', 'default_positive_sign', "varchar(20) COMMENT '默认阳性符号(线上defaultPositiveSign)'");

-- ---------------------------------------------------------------------------
-- 2. 组合项目 pe_combo  ←  线上 composite_item 接口字段
-- ---------------------------------------------------------------------------
CALL hms_add_col('pe_combo', 'check_type',              "varchar(2) COMMENT '检查类型 1临床2检验(线上checkType)'");
CALL hms_add_col('pe_combo', 'check_type_name',         "varchar(20) COMMENT '检查类型名称(线上checkTypeName)'");
CALL hms_add_col('pe_combo', 'mutual_confirm_code',     "varchar(64) COMMENT '互认编码(线上mutualConfirmCode)'");
CALL hms_add_col('pe_combo', 'print_flag',              "tinyint DEFAULT 0 COMMENT '是否打印(线上printFlag)'");
CALL hms_add_col('pe_combo', 'need_picture_flag',       "tinyint DEFAULT 0 COMMENT '是否需要图片(线上needPictureFlag)'");
CALL hms_add_col('pe_combo', 'meal_method',             "varchar(2) COMMENT '餐前餐后 1餐前2餐后(线上mealMethod)'");
CALL hms_add_col('pe_combo', 'composite_item_category',  "varchar(64) COMMENT '组合项目分类(线上compositeItemCategory)'");

-- ---------------------------------------------------------------------------
-- 3. 套餐 pe_package  ←  线上 combo 接口字段
-- ---------------------------------------------------------------------------
CALL hms_add_col('pe_package', 'alphabet',               "varchar(64) COMMENT '拼音码(线上alphabet)'");
CALL hms_add_col('pe_package', 'examination_type',       "varchar(4) COMMENT '体检类型(线上examinationType)'");
CALL hms_add_col('pe_package', 'examination_type_name',  "varchar(50) COMMENT '体检类型名称(线上examinationTypeName)'");
CALL hms_add_col('pe_package', 'examination_category',   "varchar(32) COMMENT '体检类别编码(线上examinationCategory)'");
CALL hms_add_col('pe_package', 'combo_exclusive_id',     "varchar(32) COMMENT '套餐专属ID(线上comboExclusiveId)'");
CALL hms_add_col('pe_package', 'combo_exclusive_name',   "varchar(100) COMMENT '套餐专属名称(线上comboExclusiveName)'");
CALL hms_add_col('pe_package', 'min_age_month',          "int DEFAULT NULL COMMENT '最小月龄(线上minAgeMonth)'");
CALL hms_add_col('pe_package', 'max_age_month',          "int DEFAULT NULL COMMENT '最大月龄(线上maxAgeMonth)'");
CALL hms_add_col('pe_package', 'unmarried_reminder_flag',"tinyint DEFAULT 0 COMMENT '未婚提醒标志(线上unmarriedReminderFlag)'");
CALL hms_add_col('pe_package', 'price_change_flag',      "tinyint DEFAULT 0 COMMENT '是否可变价(线上priceChangeFlag)'");

DROP PROCEDURE IF EXISTS hms_add_col;
