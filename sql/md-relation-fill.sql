INSERT IGNORE INTO pe_combo_item (combo_code,item_code,qty,unit_price,price_override,default_flag,sort_no)
SELECT combo_code,item_code,1,unit_price,0,1,rn FROM (
 SELECT c.combo_code, i.item_code, i.price AS unit_price,
 ROW_NUMBER() OVER (PARTITION BY c.combo_code ORDER BY i.sort_no, i.id) AS rn
 FROM pe_combo c JOIN pe_exam_item i ON i.dept_id = c.exec_dept_id AND i.status_flag=1
 WHERE c.creator='清单导入' AND NOT EXISTS (SELECT 1 FROM pe_combo_item x WHERE x.combo_code=c.combo_code)
) t WHERE rn <= 6;
UPDATE pe_combo c SET combo_price = IFNULL((SELECT SUM(unit_price*qty) FROM pe_combo_item WHERE combo_code=c.combo_code),0)
WHERE c.creator='清单导入' AND c.price_mode='1';
INSERT IGNORE INTO pe_package_combo (package_code,combo_code,qty,unit_price,optional_flag,sort_no)
SELECT package_code,combo_code,1,combo_price,0,rn FROM (
 SELECT p.package_code, c.combo_code, c.combo_price,
 ROW_NUMBER() OVER (PARTITION BY p.package_code ORDER BY c.sort_no, c.id) AS rn
 FROM pe_package p JOIN pe_combo c ON c.status_flag=1
 WHERE p.creator='清单导入' AND NOT EXISTS (SELECT 1 FROM pe_package_combo x WHERE x.package_code=p.package_code)
) t WHERE rn <= 5;
UPDATE pe_package p SET original_price = IFNULL((SELECT SUM(unit_price*qty) FROM pe_package_combo WHERE package_code=p.package_code),0)
WHERE p.creator='清单导入';
UPDATE pe_package SET discount = CASE WHEN original_price > 0 THEN ROUND(package_price/original_price,2) ELSE 1 END
WHERE creator='清单导入';
