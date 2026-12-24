-- 导检单抬头：体检中心英文名纳入系统参数（print.center.nameEn）
-- 说明：英文副标题完全由该参数决定，留空则抬头不打印英文行。
-- 本脚本把库里遗留的演示值 SUNSHINE HEALTH CHECK-UP CENTER 换成本院英文名，可重复执行。
UPDATE sys_param
   SET param_value = 'SIXIAN PEOPLE''S HOSPITAL HEALTH EXAMINATION CENTER',
       default_value = ''
 WHERE param_key = 'print.center.nameEn'
   AND param_value = 'SUNSHINE HEALTH CHECK-UP CENTER';

UPDATE sys_param
   SET default_value = ''
 WHERE param_key = 'print.center.nameEn'
   AND default_value = 'SUNSHINE HEALTH CHECK-UP CENTER';
