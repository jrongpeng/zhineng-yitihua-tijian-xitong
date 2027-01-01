-- ============================================================
-- 电测听（纯音听阈）前后端功能升级脚本
-- 1) bsr_age_correction        年龄修正值（GB/T 7582，按性别 + 年龄段 + 频率）
-- 2) pe_audiometry             电测听原始数据 + 计算结果 + 自动结论
-- 数据来源：老系统 tj.cf_bsr_age_correction_config（长沙院区 BSR_HOSPITAL_CONFIG=2 口径）
-- 执行：mysql -h127.0.0.1 -uhms -p hms < audiometry-upgrade.sql
-- ============================================================

CREATE TABLE IF NOT EXISTS hms.bsr_age_correction (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    sex_limit     TINYINT      NOT NULL COMMENT '性别：1男 2女',
    min_age       INT          NOT NULL COMMENT '年龄段起始（含）',
    max_age       INT          NOT NULL COMMENT '年龄段结束（含）',
    corr_500      INT          NOT NULL DEFAULT 0 COMMENT '500Hz年龄修正值',
    corr_1000     INT          NOT NULL DEFAULT 0 COMMENT '1000Hz年龄修正值',
    corr_2000     INT          NOT NULL DEFAULT 0 COMMENT '2000Hz年龄修正值',
    corr_3000     INT          NOT NULL DEFAULT 0 COMMENT '3000Hz年龄修正值',
    corr_4000     INT          NOT NULL DEFAULT 0 COMMENT '4000Hz年龄修正值',
    corr_6000     INT          NOT NULL DEFAULT 0 COMMENT '6000Hz年龄修正值',
    remark        VARCHAR(200) NULL COMMENT '备注',
    created_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sex_age (sex_limit, min_age)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '电测听年龄修正值（GB/T 7582）';

INSERT INTO hms.bsr_age_correction
(sex_limit, min_age, max_age, corr_500, corr_1000, corr_2000, corr_3000, corr_4000, corr_6000, remark)
VALUES
-- 男
(1,  10,  19,  0,  0,  0,  0,  0,  0, 'GB/T 7582 男 10-19'),
(1,  20,  29,  0,  0,  0,  0,  0,  0, 'GB/T 7582 男 20-29'),
(1,  30,  39,  1,  1,  1,  2,  2,  3, 'GB/T 7582 男 30-39'),
(1,  40,  49,  2,  2,  3,  6,  8,  9, 'GB/T 7582 男 40-49'),
(1,  50,  59,  4,  4,  7, 12, 16, 18, 'GB/T 7582 男 50-59'),
(1,  60,  69,  6,  7, 12, 20, 28, 32, 'GB/T 7582 男 60-69'),
(1,  70, 200,  9, 11, 19, 31, 43, 49, 'GB/T 7582 男 70+'),
-- 女
(2,  10,  19,  0,  0,  0,  0,  0,  0, 'GB/T 7582 女 10-19'),
(2,  20,  29,  0,  0,  0,  0,  0,  0, 'GB/T 7582 女 20-29'),
(2,  30,  39,  1,  1,  1,  1,  1,  2, 'GB/T 7582 女 30-39'),
(2,  40,  49,  2,  2,  3,  4,  4,  6, 'GB/T 7582 女 40-49'),
(2,  50,  59,  4,  4,  6,  8,  9, 12, 'GB/T 7582 女 50-59'),
(2,  60,  69,  6,  7, 11, 13, 16, 21, 'GB/T 7582 女 60-69')
ON DUPLICATE KEY UPDATE
    max_age = VALUES(max_age),
    corr_500 = VALUES(corr_500),
    corr_1000 = VALUES(corr_1000),
    corr_2000 = VALUES(corr_2000),
    corr_3000 = VALUES(corr_3000),
    corr_4000 = VALUES(corr_4000),
    corr_6000 = VALUES(corr_6000),
    remark = VALUES(remark);

CREATE TABLE IF NOT EXISTS hms.pe_audiometry (
    audiometry_id  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    pe_no          VARCHAR(32)  NOT NULL COMMENT '体检号',
    person_id      BIGINT       NULL COMMENT '人员ID',
    order_id       BIGINT       NULL COMMENT '登记单ID',
    item_id        BIGINT       NOT NULL DEFAULT 0 COMMENT '项目ID（0=未关联具体项目）',
    item_name      VARCHAR(128) NULL COMMENT '项目名称',
    exam_date      DATE         NULL COMMENT '体检日期',
    age            INT          NULL COMMENT '年龄（计算时的快照）',
    sex_flag       VARCHAR(2)   NULL COMMENT '1男 2女',
    sex_name       VARCHAR(8)   NULL COMMENT '性别名称',
    noise_years    DECIMAL(4,1) NULL COMMENT '接噪工龄（年）',
    conductive     VARCHAR(4)   NOT NULL DEFAULT '否' COMMENT '中度以上传导性耳聋：是/否',
    exam_type      VARCHAR(16)  NOT NULL DEFAULT '普通' COMMENT '结论口径：普通/岗前/在岗/离岗',
    -- 气导（左）
    air_l_125 SMALLINT NULL, air_l_250 SMALLINT NULL, air_l_500 SMALLINT NULL,
    air_l_1000 SMALLINT NULL, air_l_2000 SMALLINT NULL, air_l_3000 SMALLINT NULL,
    air_l_4000 SMALLINT NULL, air_l_6000 SMALLINT NULL, air_l_8000 SMALLINT NULL,
    -- 气导（右）
    air_r_125 SMALLINT NULL, air_r_250 SMALLINT NULL, air_r_500 SMALLINT NULL,
    air_r_1000 SMALLINT NULL, air_r_2000 SMALLINT NULL, air_r_3000 SMALLINT NULL,
    air_r_4000 SMALLINT NULL, air_r_6000 SMALLINT NULL, air_r_8000 SMALLINT NULL,
    -- 骨导（左）
    bone_l_125 SMALLINT NULL, bone_l_250 SMALLINT NULL, bone_l_500 SMALLINT NULL,
    bone_l_1000 SMALLINT NULL, bone_l_2000 SMALLINT NULL, bone_l_3000 SMALLINT NULL,
    bone_l_4000 SMALLINT NULL, bone_l_6000 SMALLINT NULL, bone_l_8000 SMALLINT NULL,
    -- 骨导（右）
    bone_r_125 SMALLINT NULL, bone_r_250 SMALLINT NULL, bone_r_500 SMALLINT NULL,
    bone_r_1000 SMALLINT NULL, bone_r_2000 SMALLINT NULL, bone_r_3000 SMALLINT NULL,
    bone_r_4000 SMALLINT NULL, bone_r_6000 SMALLINT NULL, bone_r_8000 SMALLINT NULL,
    -- 年龄修正值快照
    corr_500 SMALLINT NULL, corr_1000 SMALLINT NULL, corr_2000 SMALLINT NULL,
    corr_3000 SMALLINT NULL, corr_4000 SMALLINT NULL, corr_6000 SMALLINT NULL,
    calc_json      MEDIUMTEXT   NULL COMMENT '全部计算值快照（json）',
    air_result     VARCHAR(600) NULL COMMENT '气导结论（自动生成文本）',
    bone_result    VARCHAR(600) NULL COMMENT '骨导结论（自动生成文本）',
    conclusion_level VARCHAR(16) NULL COMMENT '听力分级：正常/轻度/中度/中重度/重度/极重度',
    abnormal       VARCHAR(4)   NOT NULL DEFAULT '否' COMMENT '是否异常：是/否',
    opinion        VARCHAR(600) NULL COMMENT '医师结论（可手改）',
    operator       VARCHAR(64)  NULL COMMENT '录入人',
    created_time   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    modified_time  DATETIME     NULL ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (audiometry_id),
    UNIQUE KEY uk_pe_item (pe_no, item_id),
    KEY idx_person (person_id),
    KEY idx_order (order_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '电测听原始数据与计算结果';
