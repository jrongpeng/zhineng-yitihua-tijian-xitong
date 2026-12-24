
-- ---------------------------------------------------------------------------
-- v1.1 语音推荐 + 打印留痕（2026-12 在检管理1 左侧抽屉登记）
-- 幂等：重复执行时列已存在会报 1060，由启动脚本捕获跳过。
-- ---------------------------------------------------------------------------
ALTER TABLE pe_exam_order ADD COLUMN source_channel VARCHAR(16) NOT NULL DEFAULT 'ONSITE' COMMENT '登记来源：ONSITE现场/VOICE语音/IMPORT导入';
ALTER TABLE pe_exam_order ADD COLUMN voice_text VARCHAR(1000) DEFAULT NULL COMMENT '语音对话原文（语音辅助登记留痕）';
ALTER TABLE pe_exam_order ADD COLUMN voice_confidence DECIMAL(5,2) DEFAULT NULL COMMENT '语音推荐置信度 0-100';
ALTER TABLE pe_exam_order ADD COLUMN print_count INT NOT NULL DEFAULT 0 COMMENT '导检单打印次数';
ALTER TABLE pe_exam_order ADD COLUMN last_print_time DATETIME DEFAULT NULL COMMENT '最近打印时间';
ALTER TABLE pe_order_item ADD COLUMN add_channel VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT '加项来源：PACKAGE套餐/VOICE语音/MANUAL手工';
