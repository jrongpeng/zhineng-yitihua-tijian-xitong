SELECT report_status, COUNT(*) c FROM pe_report_dispatch GROUP BY report_status;
SELECT id, visit_no, report_status, grant_time FROM pe_report_dispatch ORDER BY id DESC LIMIT 10;
SELECT COUNT(*) refund_rows FROM pe_refund;