SELECT o.order_id, o.pe_no, o.total_receivable,
       (SELECT IFNULL(SUM(amount),0) FROM pe_payment p WHERE p.order_id=o.order_id AND IFNULL(p.reverse_flag,0)=0) AS paid,
       (SELECT IFNULL(SUM(amount),0) FROM pe_refund r WHERE r.order_id=o.order_id AND r.is_deleted=0 AND r.status='DONE') AS refunded
FROM pe_exam_order o
WHERE (SELECT IFNULL(SUM(amount),0) FROM pe_payment p WHERE p.order_id=o.order_id AND IFNULL(p.reverse_flag,0)=0) > 10
ORDER BY o.order_id DESC LIMIT 5;