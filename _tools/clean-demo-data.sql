-- 体检系统演示数据清理脚本（对应《体检系统二期方案》第 8 节 / 决策 4）
-- 分三档，A 现在执行，B/C 交付前执行。执行前务必备份：
--   & 'D:\Program\mysql8\bin\mysqldump.exe' --host=127.0.0.1 --user=hms --password='Hms@123456' `
--       --databases hms --default-character-set=utf8mb4 --single-transaction `
--       --result-file="D:\DownLoad\hms-parent\_run\backup\hms-before-clean-<时间>.sql"
-- 执行 A 档：
--   & 'D:\Program\mysql8\bin\mysql.exe' --host=127.0.0.1 --user=hms --password='Hms@123456' `
--       --database=hms --default-character-set=utf8mb4 --execute="source D:\DownLoad\hms-parent\_tools\clean-demo-data.sql"
--
-- 永不清理：sys_user / sys_role / sys_role_menu / sys_menu / sys_param / sys_dict* /
--           sys_slip_template / sys_import_mapping / sys_cert_* / sys_message_* /
--           md_* 主数据 / pe_combo* / pe_exam_item / pe_package* / pe_dept_combo* /
--           kb_* / ins_* 目录 / jimu_report* 报表模板 / pe_*_rule 规则
-- 保留不动的备份表（用于回滚）：*_bak_YYYYMMDD、bak_zs_*

-- ============ [A] 演示与测试数据（现在执行，不影响业务演示基线） ============
-- A1 演示/测试/遗留表
TRUNCATE TABLE demo;
TRUNCATE TABLE rep_demo_dxtj;
TRUNCATE TABLE rep_demo_employee;
TRUNCATE TABLE rep_demo_gongsi;
TRUNCATE TABLE rep_demo_jianpiao;
TRUNCATE TABLE rep_demo_xiaoshou;
TRUNCATE TABLE test_customer;
TRUNCATE TABLE test_resume;
TRUNCATE TABLE huiyuan_wxtlshuliang;
TRUNCATE TABLE huiyuan_age;
TRUNCATE TABLE huiyuan_fengongsi;
TRUNCATE TABLE huiyuan_huoyuedu;
TRUNCATE TABLE huiyuan_xueli;
TRUNCATE TABLE huiyuan_work;
TRUNCATE TABLE huiyuan_sex;
TRUNCATE TABLE huiyuan_wxtl;
TRUNCATE TABLE tmp_report_data_1;
TRUNCATE TABLE tmp_report_data_income;
TRUNCATE TABLE t_norm_import;
TRUNCATE TABLE jimu_report_map_copy1;

-- A2 演示配置（估算值 / 演示计划 / 演示上报件 / 演示告警）
TRUNCATE TABLE biz_cost_rate;        -- 14 行估算成本率，真实数据到位后由成本模型维护页录入
TRUNCATE TABLE ai_schedule_plan;     -- 84 段 AI 排班演示数据
TRUNCATE TABLE ai_interpret_task;    -- AI 解读演示任务
TRUNCATE TABLE ai_ocr_task;          -- OCR 演示任务
TRUNCATE TABLE occ_report;           -- 演示职业病上报件
TRUNCATE TABLE occ_report_batch;
TRUNCATE TABLE pe_asset_alert;       -- 演示设备告警
TRUNCATE TABLE ent_renewal_alert;    -- 演示合同续约提醒

-- ============ [B] 业务流水（交付前执行，保留人员主档与合同） ============
-- 登记 / 收费 / 检查 / 报告 / 追溯
-- TRUNCATE TABLE pe_exam_order;
-- TRUNCATE TABLE pe_order_item;
-- TRUNCATE TABLE pe_order_item_sub;
-- TRUNCATE TABLE pe_payment;
-- TRUNCATE TABLE pe_refund;
-- TRUNCATE TABLE pe_cashier_shift;
-- TRUNCATE TABLE exam_settlement;
-- TRUNCATE TABLE pe_his_settlement;
-- TRUNCATE TABLE pe_org_settlement;
-- TRUNCATE TABLE visit_register;
-- TRUNCATE TABLE pe_check_sheet;
-- TRUNCATE TABLE pe_check_sheet_detail;
-- TRUNCATE TABLE pe_sample;
-- TRUNCATE TABLE dept_result_record;
-- TRUNCATE TABLE dept_result_summary;
-- TRUNCATE TABLE general_check_record;
-- TRUNCATE TABLE general_check_diagnosis;
-- TRUNCATE TABLE general_report;
-- TRUNCATE TABLE exam_report;
-- TRUNCATE TABLE pe_print_task;
-- TRUNCATE TABLE pe_print_task_item;
-- TRUNCATE TABLE pe_report_dispatch;
-- TRUNCATE TABLE pe_report_log;
-- TRUNCATE TABLE pe_critical_value;
-- TRUNCATE TABLE pe_reexam_apply;
-- TRUNCATE TABLE pe_reexam_notice;
-- TRUNCATE TABLE pe_reexam_batch;
-- TRUNCATE TABLE self_service_log;
-- TRUNCATE TABLE sys_audit_log;
-- TRUNCATE TABLE sys_log;
-- TRUNCATE TABLE sys_oper_log;
-- TRUNCATE TABLE pe_reg_price_log;
-- TRUNCATE TABLE chat2bi_message;
-- TRUNCATE TABLE chat2bi_conversation;

-- ============ [C] 全库重置（交付客户前一次性；只留主数据、字典、权限、模板） ============
-- 也清人员主档与合同、名册、单位
-- TRUNCATE TABLE pe_person;
-- TRUNCATE TABLE grp_contract;
-- TRUNCATE TABLE grp_contract_package;
-- TRUNCATE TABLE pe_org_roster_batch;
-- TRUNCATE TABLE pe_org_combo_assign;
-- TRUNCATE TABLE pe_org_combo;
-- TRUNCATE TABLE pe_org_combo_item;
-- TRUNCATE TABLE organization_archives;
-- TRUNCATE TABLE cust_archive;
-- TRUNCATE TABLE pe_invoice_info;
-- 完成后重置自增：ALTER TABLE xxx AUTO_INCREMENT = 1;
-- 全库级重置建议改用「按保留白名单逐表 TRUNCATE」的生成方式（见 _tools\gen-reset-empty.sql.ps1）
