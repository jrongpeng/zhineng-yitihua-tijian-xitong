SELECT id, code, name, status, del_flag, type, LENGTH(json_str) AS json_len FROM jimu_report WHERE code='HMS_GUIDE_SLIP' OR id='hms-guide-slip-000000000000001';
SELECT id, jimu_report_id, db_code, db_ch_name, db_type, java_type, java_value, is_list, is_page FROM jimu_report_db WHERE jimu_report_id='hms-guide-slip-000000000000001' ORDER BY db_code;
SELECT id, jimu_report_id, report_id, sheet_name, LENGTH(json_str) AS json_len FROM jimu_report_sheet WHERE report_id='hms-guide-slip-000000000000001';
