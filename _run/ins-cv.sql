DELETE FROM pe_critical_value WHERE critical_no LIKE 'CVTEST%';
INSERT INTO pe_critical_value (critical_no,visit_no,person_name,item_name,result_value,critical_level,found_at,deadline_at,status,institution_id,campus_id)
VALUES ('CVTEST-A','TJTEST001','自测甲','血糖','22.1','A',NOW(),DATE_ADD(NOW(),INTERVAL 30 MINUTE),'WAIT_NOTIFY',1,1000000000000000002),
       ('CVTEST-B','TJTEST002','自测乙','血钾','7.3','A',NOW(),DATE_ADD(NOW(),INTERVAL 30 MINUTE),'WAIT_NOTIFY',1,1000000000000000077);
SELECT ROW_COUNT() AS inserted;
SELECT critical_no,visit_no,campus_id FROM pe_critical_value;
