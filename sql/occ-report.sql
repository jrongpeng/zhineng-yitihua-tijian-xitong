-- ============================================================
-- P2-4 职业健康直报：疑似职业病 / 职业禁忌证台账 + 上报批次
-- 全部 CREATE TABLE IF NOT EXISTS，可重复执行；
-- 后端启动时 OccReportController.bootstrap() 也会按同样结构自建。
-- 判定依据来自既有数据：pe_person（体检号/危害因素/阶段）、
-- general_check_diagnosis（总检诊断）、pe_occ_factor_disease（因素→疑似/禁忌病名映射）、
-- pe_occ_disease（GBZ 职业病目录与职业禁忌证目录）。
-- ============================================================

CREATE TABLE IF NOT EXISTS occ_report (
  report_id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  report_no          VARCHAR(32)  NOT NULL COMMENT '上报卡编号 YY0001',
  pe_no              VARCHAR(20)  NOT NULL COMMENT '体检号',
  name               VARCHAR(50)  NOT NULL COMMENT '姓名',
  sex_flag           VARCHAR(2)   NULL     COMMENT '性别 1男2女',
  sex_name           VARCHAR(8)   NULL,
  age                INT          NULL     COMMENT '年龄',
  id_card_no         VARCHAR(30)  NULL     COMMENT '身份证号',
  phone              VARCHAR(20)  NULL,
  unit_id            VARCHAR(64)  NULL     COMMENT '单位标识 pe_person.unit_id',
  unit_name          VARCHAR(200) NULL     COMMENT '单位名称',
  dept_name          VARCHAR(100) NULL     COMMENT '车间/部门',
  job_name           VARCHAR(100) NULL     COMMENT '工种',
  exposure_years     DECIMAL(5,1) NULL     COMMENT '接触工龄（年）',
  factor_names       VARCHAR(500) NULL     COMMENT '危害因素（规范名，顿号分隔）',
  exam_stage         VARCHAR(16)  NULL     COMMENT '体检类别 上岗前/在岗期间/离岗时/应急',
  exam_date          DATE         NULL     COMMENT '体检日期',
  conclusion_type    TINYINT      NOT NULL DEFAULT 1 COMMENT '1 疑似职业病 2 职业禁忌证',
  disease_name       VARCHAR(200) NULL     COMMENT '疑似职业病名称 / 禁忌证名称',
  disease_code       VARCHAR(30)  NULL,
  hit_diag           VARCHAR(300) NULL     COMMENT '命中的总检诊断',
  hit_factor         VARCHAR(200) NULL     COMMENT '命中的危害因素',
  evidence           TEXT         NULL     COMMENT '判定依据（GBZ 条款/标准原文摘要）',
  conclusion_text    VARCHAR(1000) NULL    COMMENT '体检结论原文',
  suggestion         VARCHAR(1000) NULL    COMMENT '处理建议（调离/复查/职业病诊断）',
  source_type        TINYINT      NOT NULL DEFAULT 1 COMMENT '1 系统扫描 2 人工登记',
  report_state       TINYINT      NOT NULL DEFAULT 0 COMMENT '0 待上报 1 已上报 2 已退回 9 已作废',
  batch_no           VARCHAR(32)  NULL     COMMENT '最近一次上报批次号',
  report_by          VARCHAR(64)  NULL     COMMENT '上报人',
  report_time        DATETIME     NULL     COMMENT '上报时间',
  export_count       INT          NOT NULL DEFAULT 0 COMMENT '导出次数',
  last_export_at     DATETIME     NULL,
  operator           VARCHAR(64)  NULL     COMMENT '登记/最后操作人',
  remark             VARCHAR(500) NULL,
  created_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (report_id),
  UNIQUE KEY uk_occ_report (pe_no, conclusion_type, disease_name),
  KEY idx_occ_report_state (report_state, conclusion_type),
  KEY idx_occ_report_unit (unit_id),
  KEY idx_occ_report_batch (batch_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='职业健康直报台账（疑似职业病/职业禁忌证）';

CREATE TABLE IF NOT EXISTS occ_report_batch (
  batch_id       BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  batch_no       VARCHAR(32)  NOT NULL COMMENT '批次号 OCB + yyMMdd + 3 位',
  batch_date     DATE         NOT NULL COMMENT '上报日期',
  scope_type     VARCHAR(16)  NOT NULL DEFAULT 'ALL' COMMENT 'ALL 全部待上报 / UNIT 按单位 / SELECTED 勾选',
  scope_desc     VARCHAR(200) NULL     COMMENT '范围说明',
  unit_id        VARCHAR(64)  NULL,
  unit_name      VARCHAR(200) NULL,
  person_count   INT          NOT NULL DEFAULT 0 COMMENT '人数',
  report_count   INT          NOT NULL DEFAULT 0 COMMENT '条目数',
  suspected_count INT         NOT NULL DEFAULT 0 COMMENT '疑似职业病条数',
  contra_count   INT          NOT NULL DEFAULT 0 COMMENT '职业禁忌证条数',
  file_name      VARCHAR(200) NULL     COMMENT '上报包文件名',
  file_size      INT          NOT NULL DEFAULT 0 COMMENT '文件字节数',
  file_path      VARCHAR(300) NULL     COMMENT '服务端留档路径（容器内临时目录）',
  status         TINYINT      NOT NULL DEFAULT 1 COMMENT '1 已生成 2 已下载 9 已作废',
  operator       VARCHAR(64)  NULL,
  remark         VARCHAR(500) NULL,
  created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (batch_id),
  UNIQUE KEY uk_occ_batch (batch_no),
  KEY idx_occ_batch_date (batch_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='职业健康直报上报批次（每次导出生成一个上报包）';
