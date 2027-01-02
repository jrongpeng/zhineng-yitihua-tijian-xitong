SELECT COUNT(*) AS n FROM pe_reexam_apply;
SELECT column_name,column_type,is_nullable,column_default FROM information_schema.columns WHERE table_schema='hms' AND table_name='pe_reexam_apply' AND is_nullable='NO' ORDER BY ordinal_position;
