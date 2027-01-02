-- N1 室内质控（IQC）：质控品 + 质控点 + Westgard 规则判读
-- 幂等建表；数据按 campus_id 参与 S2-P1-4 数据权限过滤
CREATE TABLE IF NOT EXISTS qc_material (
  id            BIGINT        NOT NULL COMMENT '主键（时间戳*100000+随机）',
  campus_id     BIGINT        DEFAULT NULL COMMENT '院区',
  dept_name     VARCHAR(64)   DEFAULT '' COMMENT '专业组/科室：生化/免疫/血常规…',
  item_code     VARCHAR(32)   DEFAULT '' COMMENT '项目编码',
  item_name     VARCHAR(128)  NOT NULL COMMENT '项目名称',
  batch_no      VARCHAR(64)   DEFAULT '' COMMENT '质控品批号',
  level         VARCHAR(8)    DEFAULT '2' COMMENT '水平：1 低 / 2 中 / 3 高',
  target_value  DECIMAL(14,4) NOT NULL COMMENT '靶值',
  sd_value      DECIMAL(14,4) NOT NULL COMMENT '标准差',
  unit          VARCHAR(24)   DEFAULT '',
  expire_date   DATE          DEFAULT NULL COMMENT '质控品效期',
  enable_flag   TINYINT       DEFAULT 1,
  is_deleted    TINYINT       DEFAULT 0,
  create_time   DATETIME      DEFAULT CURRENT_TIMESTAMP,
  update_time   DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_item (item_code),
  KEY idx_campus (campus_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='室内质控品（靶值/标准差）';

CREATE TABLE IF NOT EXISTS qc_point (
  id             BIGINT        NOT NULL,
  campus_id      BIGINT        DEFAULT NULL,
  material_id    BIGINT        NOT NULL COMMENT 'qc_material.id',
  point_date     DATE          NOT NULL COMMENT '质控日期',
  point_value    DECIMAL(14,4) NOT NULL COMMENT '实测值',
  z_score        DECIMAL(8,3)  DEFAULT NULL COMMENT 'Z =（值-靶值）/SD',
  status         VARCHAR(16)   DEFAULT 'IN_CONTROL' COMMENT 'IN_CONTROL 在控 / WARNING 警告 / OUT_OF_CONTROL 失控',
  hit_rules      VARCHAR(64)   DEFAULT '' COMMENT '命中规则：1-2s/1-3s/2-2s/R-4s/4-1s/10x',
  operator       VARCHAR(64)   DEFAULT '',
  remark         VARCHAR(255)  DEFAULT '',
  handle_status  VARCHAR(16)   DEFAULT '' COMMENT '失控处理：空=未处理 / HANDLED 已处理',
  handle_action  VARCHAR(500)  DEFAULT '',
  handle_by      VARCHAR(64)   DEFAULT '',
  handle_time    DATETIME      DEFAULT NULL,
  is_deleted     TINYINT       DEFAULT 0,
  create_time    DATETIME      DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_material_date (material_id, point_date),
  KEY idx_campus (campus_id),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='室内质控点（含规则判读与失控处理）';
