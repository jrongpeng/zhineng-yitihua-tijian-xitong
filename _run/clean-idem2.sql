DELETE FROM pe_payment WHERE order_id=4000000000000003201 AND cashier='并发自测2';
UPDATE pe_exam_order SET total_receivable=520.00, total_paid=20.00 WHERE order_id=4000000000000003201;
SELECT order_id, total_receivable, total_paid FROM pe_exam_order WHERE order_id=4000000000000003201;
SELECT pay_id, amount, cashier FROM pe_payment WHERE order_id=4000000000000003201 ORDER BY pay_id DESC LIMIT 5;
SELECT COUNT(*) AS refund_left FROM pe_refund;
SELECT COUNT(*) AS testpay_left FROM pe_payment WHERE IFNULL(cashier,'') LIKE '%自测%';