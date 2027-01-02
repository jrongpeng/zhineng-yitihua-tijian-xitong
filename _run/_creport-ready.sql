INSERT INTO pe_report_dispatch (id, person_id, pe_no, person_name, report_status, source_flag, operator, campus_id)
VALUES (1797960199900001, (SELECT person_id FROM pe_person WHERE pe_no='TJ202612290010' LIMIT 1), 'TJ202612290010', '郑丹', '2', 2, 'autotest', 1000000000000000002);
