DELETE FROM pe_payment WHERE pay_id IN (1797762742913,1797762742914,1797762742915,1797762742916);
DELETE FROM pe_refund WHERE id IN (1,2);
UPDATE pe_exam_order SET total_paid = 325.00 WHERE order_id = 4000000000000002051;
UPDATE pe_report_dispatch SET report_status='1', grant_time=NULL, operator=NULL WHERE pe_no='TJ202612220007';
DELETE FROM pe_report_log WHERE id = 59;
SELECT pay_id, amount FROM pe_payment WHERE order_id=4000000000000002051;
SELECT COUNT(*) AS refund_left FROM pe_refund;
SELECT order_id, total_receivable, total_paid FROM pe_exam_order WHERE order_id IN (4000000000000003201,4000000000000002051);