SELECT COUNT(*) AS cv_all, SUM(campus_id IS NULL) AS cv_null FROM pe_critical_value WHERE is_deleted=0;
SELECT COUNT(*) AS pn_all, SUM(campus_id IS NULL) AS pn_null FROM pe_positive_notice WHERE is_deleted=0;
SELECT table_name,column_name,column_type FROM information_schema.columns WHERE table_schema='hms' AND column_name IN ('campus_id','institution_id') AND table_name LIKE 'pe_%' ORDER BY table_name;
