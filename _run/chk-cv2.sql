SELECT COUNT(*) AS n FROM pe_critical_value WHERE is_deleted=0 AND (visit_no LIKE '%TJTEST%' OR person_name LIKE '%TJTEST%' OR item_name LIKE '%TJTEST%');
SELECT COUNT(*) AS n2 FROM pe_critical_value WHERE is_deleted=0;
SELECT critical_no,is_deleted,status FROM pe_critical_value;
