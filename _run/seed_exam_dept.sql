INSERT INTO sys_exam_dept (dept_code,dept_name,sort_no,remark,general_flag,disease_history,family_history,surgery_history,status,is_deleted)
SELECT 'KS900001','一般检查',1,'身高体重血压等基础检查','否','无','无','无',1,0 FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sys_exam_dept WHERE dept_name='一般检查');
INSERT INTO sys_exam_dept (dept_code,dept_name,sort_no,remark,general_flag,disease_history,family_history,surgery_history,status,is_deleted)
SELECT 'KS900002','内科',2,'内科常规查体','否','有','有','有',1,0 FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sys_exam_dept WHERE dept_name='内科');
INSERT INTO sys_exam_dept (dept_code,dept_name,sort_no,remark,general_flag,disease_history,family_history,surgery_history,status,is_deleted)
SELECT 'KS900003','外科',3,'外科常规查体','否','有','无','有',1,0 FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sys_exam_dept WHERE dept_name='外科');
INSERT INTO sys_exam_dept (dept_code,dept_name,sort_no,remark,general_flag,disease_history,family_history,surgery_history,status,is_deleted)
SELECT 'KS900004','检验科',4,'采血与生化检验','是','无','无','无',1,0 FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sys_exam_dept WHERE dept_name='检验科');
INSERT INTO sys_exam_dept (dept_code,dept_name,sort_no,remark,general_flag,disease_history,family_history,surgery_history,status,is_deleted)
SELECT 'KS900005','影像科',5,'DR / CT / 超声','是','无','无','无',1,0 FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM sys_exam_dept WHERE dept_name='影像科');
SELECT id,dept_code,dept_name,sort_no FROM sys_exam_dept ORDER BY sort_no;