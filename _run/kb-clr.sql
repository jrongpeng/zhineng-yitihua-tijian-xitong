DELETE FROM pe_exam_item WHERE item_code='ZZTEST001';
SELECT COUNT(*) AS exam_items FROM pe_exam_item;
SELECT COUNT(*) AS test_rows FROM pe_exam_item WHERE item_code LIKE 'ZZTEST%';