-- 单位名单：统一体检号口径 + 状态置「登记」
-- 背景：早期导入用的是「体检类型+yyyMMdd+4位」老格式，且状态停在「待登记」，前端名单也看不到体检号。
-- 规则：体检号统一 TJ+yyyyMMdd+4 位（与现场登记同一套），导入/分配套餐即置 roster_status=1 / 登记。
-- 只处理还没有体检单的名单行；已有体检单的保持原号（现场登记会沿用）。
-- 执行库：hms

SET @day = DATE_FORMAT(CURDATE(), '%Y%m%d');
SET @prefix = CONCAT('TJ', @day);

-- 取一个安全的起始流水：体检单、档案、名单三处的最大流水 + 1
SET @base = GREATEST(
  IFNULL((SELECT MAX(CAST(SUBSTRING(pe_no, 11) AS UNSIGNED)) FROM pe_exam_order WHERE pe_no LIKE CONCAT(@prefix, '%')), 0),
  IFNULL((SELECT MAX(CAST(SUBSTRING(pe_no, 11) AS UNSIGNED)) FROM pe_person WHERE pe_no LIKE CONCAT(@prefix, '%')), 0),
  IFNULL((SELECT MAX(CAST(SUBSTRING(exam_no, 11) AS UNSIGNED)) FROM pe_org_roster WHERE exam_no LIKE CONCAT(@prefix, '%')), 0)
);

-- 给「还没体检单」的名单行重新取号（老格式号或空号），同时置登记
UPDATE pe_org_roster r
JOIN (
  SELECT t.roster_id, ROW_NUMBER() OVER (ORDER BY t.roster_id) AS rn
  FROM pe_org_roster t
  WHERE IFNULL(t.roster_status, 0) NOT IN (-1, 9, 2)
    AND (IFNULL(t.exam_no, '') = '' OR t.exam_no NOT LIKE 'TJ%')
    AND NOT EXISTS (
      SELECT 1 FROM pe_exam_order o
      JOIN pe_person p ON p.person_id = o.person_id
      WHERE p.id_card_no = t.id_card
    )
) x ON x.roster_id = r.roster_id
SET r.exam_no = CONCAT(@prefix, LPAD(CAST(@base + x.rn AS UNSIGNED), 4, '0')),
    r.roster_status = 1,
    r.roster_status_name = '登记',
    r.register_time = COALESCE(r.register_time, NOW());

-- 其余还没体检单的名单行（已有 TJ 号）：只把状态从待登记改为登记
UPDATE pe_org_roster r
SET r.roster_status = 1, r.roster_status_name = '登记',
    r.register_time = COALESCE(r.register_time, NOW())
WHERE IFNULL(r.roster_status, 0) = 0
  AND IFNULL(r.exam_no, '') <> ''
  AND NOT EXISTS (
    SELECT 1 FROM pe_exam_order o
    JOIN pe_person p ON p.person_id = o.person_id
    WHERE p.id_card_no = r.id_card
  );
