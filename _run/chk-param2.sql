SELECT column_name,column_type,is_nullable,column_default FROM information_schema.columns WHERE table_schema='hms' AND table_name='sys_param' ORDER BY ordinal_position;
SELECT COUNT(*) n FROM sys_param;
