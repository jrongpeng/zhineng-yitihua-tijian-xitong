# -*- coding: utf-8 -*-
"""
把四份基础数据清单（xlsx）导入 HMS 数据库。

产物（全部可重复执行 / 幂等）：
  catalog-upgrade.sql : 建新表 + 给已有表补缺失字段（按当前库 information_schema 差异生成）
  catalog-import.sql  : 数据 INSERT ... ON DUPLICATE KEY UPDATE（按 Excel 主键 ID 幂等）
  catalog-meta.json   : 列定义元数据（prop/label/type），供后端接口与前端动态列参考

用法：
  python gen_catalog_sql.py            # 只生成 SQL
  python gen_catalog_sql.py --apply    # 生成并直接用 mysql 客户端执行
"""
import json
import os
import subprocess
import sys
from collections import OrderedDict

from xlsx_util import read_workbook, normalized_rows

BASE = os.path.dirname(os.path.abspath(__file__))
ROOT = 'D:/DownLoad'
MYSQL = r'D:/Program/mysql8/bin/mysql.exe'
DB = dict(host='127.0.0.1', port='3306', user='hms', password=os.environ.get('HMS_DB_PASSWORD', 'CHANGE_ME'), db='hms')

# ---------------------------------------------------------------- 字段定义
# 每项: (Excel 表头, 数据库列名, SQL 类型, 中文标签, 转换器, 是否检索列)
# 转换器: text / int / status / flag / json / id / decimal
T = 'text'
I = 'int'
S = 'status'
F = 'flag'
J = 'json'
D = 'decimal'

CATALOGS = OrderedDict([
    ('department', {
        'file': '科室管理清单.xlsx', 'table': 'exam_department', 'title': '科室管理',
        'new_table': True, 'id_header': '科室ID',
        'columns': [
            ('科室编码', 'dept_code', 'VARCHAR(64)', '科室编码', T, True),
            ('科室名称', 'dept_name', 'VARCHAR(128)', '科室名称', T, True),
            ('全科体检标记', 'general_flag', 'VARCHAR(16)', '全科体检标记', T, False),
            ('排序号', 'sort_no', 'INT', '排序号', I, False),
            ('备注', 'remark', 'VARCHAR(255)', '备注', T, False),
            ('状态', 'status', 'TINYINT', '状态', S, False),
            ('字母索引', 'letter_index', 'VARCHAR(64)', '字母索引', T, False),
            ('科室ID', 'id', 'BIGINT', '科室ID', 'id', False),
        ]
    }),
    ('diagnosis', {
        'file': '诊断管理清单.xlsx', 'table': 'kb_diagnosis', 'title': '诊断管理',
        'new_table': True, 'id_header': '诊断ID',
        'columns': [
            ('诊断编码', 'diag_code', 'VARCHAR(64)', '诊断编码', T, True),
            ('诊断星级', 'star_level', 'VARCHAR(16)', '诊断星级', T, False),
            ('诊断结果', 'diag_result', 'VARCHAR(255)', '诊断结果', T, True),
            ('排序号', 'sort_no', 'INT', '排序号', I, False),
            ('状态', 'status', 'TINYINT', '状态', S, False),
            ('诊断建议', 'suggestion', 'TEXT', '诊断建议', T, False),
            ('所属科室', 'dept_name', 'VARCHAR(512)', '所属科室', T, True),
            ('专家提示', 'expert_tip', 'TEXT', '专家提示', T, False),
            ('医学解释', 'medical_explain', 'TEXT', '医学解释', T, False),
            ('录入人', 'creator', 'VARCHAR(64)', '录入人', T, False),
            ('录入日期', 'created_at_input', 'VARCHAR(32)', '录入日期', T, False),
            ('被引用', 'ref_count', 'VARCHAR(32)', '被引用', T, False),
            ('科室ID集合', 'dept_ids', 'JSON', '科室ID集合', J, False),
            ('诊断ID', 'id', 'BIGINT', '诊断ID', 'id', False),
        ]
    }),
    ('exam-item', {
        'file': '体检项目清单.xlsx', 'table': 'kb_exam_item', 'title': '体检项目',
        'new_table': False, 'id_header': '项目ID',
        'columns': [
            ('项目编码', 'item_code', 'VARCHAR(64)', '项目编码', T, True),
            ('体检项目名称', 'item_name', 'VARCHAR(128)', '项目名称', T, True),
            ('科室', 'dept_name', 'VARCHAR(128)', '科室', T, True),
            ('科室小结', 'dept_summary', 'VARCHAR(16)', '科室小结', T, False),
            ('需要结果', 'need_result', 'VARCHAR(16)', '需要结果', T, False),
            ('数据类型', 'result_type_name', 'VARCHAR(32)', '数据类型', T, False),
            ('常规参考值', 'ref_value_text', 'VARCHAR(255)', '常规参考值', T, False),
            ('排序号', 'sort_no', 'INT', '排序号', I, False),
            ('正常结果', 'normal_result', 'VARCHAR(255)', '正常结果', T, False),
            ('单位', 'unit', 'VARCHAR(32)', '单位', T, False),
            ('状态', 'status', 'TINYINT', '状态', S, False),
            ('字母索引', 'letter_index', 'VARCHAR(64)', '字母索引', T, False),
            ('数据类型编码', 'result_type_code', 'VARCHAR(32)', '数据类型编码', T, False),
            ('科室ID', 'dept_id', 'BIGINT', '科室ID', T, False),
            ('默认阳性符号', 'positive_symbol', 'VARCHAR(16)', '默认阳性符号', T, False),
            ('微信展示', 'wechat_show', 'VARCHAR(16)', '微信展示', T, False),
            ('互认编码', 'mutual_code', 'VARCHAR(64)', '互认编码', T, False),
            ('互认名称', 'mutual_name', 'VARCHAR(128)', '互认名称', T, False),
            ('精度', 'precision_num', 'VARCHAR(16)', '精度', T, False),
            ('最大值', 'max_value', 'VARCHAR(64)', '最大值', T, False),
            ('最小值', 'min_value', 'VARCHAR(64)', '最小值', T, False),
            ('特殊分类', 'special_category', 'VARCHAR(64)', '特殊分类', T, False),
            ('异常提示', 'abnormal_tip', 'VARCHAR(255)', '异常提示', T, False),
            ('项目ID', 'id', 'BIGINT', '项目ID', 'id', False),
        ]
    }),
    ('combo-item', {
        'file': '组合项目清单.xlsx', 'table': 'kb_combo_item', 'title': '组合项目',
        'new_table': False, 'id_header': '组合项目ID',
        'columns': [
            ('组合项目编码', 'combo_code', 'VARCHAR(64)', '组合项目编码', T, True),
            ('组合项目名称', 'combo_name', 'VARCHAR(128)', '组合项目名称', T, True),
            ('所属科室', 'dept_name', 'VARCHAR(128)', '所属科室', T, True),
            ('项目类别', 'item_category', 'VARCHAR(64)', '项目类别', T, False),
            ('检查类型', 'check_type_name', 'VARCHAR(32)', '检查类型', T, False),
            ('性别', 'gender_limit', 'VARCHAR(16)', '性别', T, False),
            ('婚姻', 'marital_status', 'VARCHAR(16)', '婚姻', T, False),
            ('是否打印', 'print_flag', 'TINYINT', '是否打印', F, False),
            ('需要图片', 'need_image', 'VARCHAR(16)', '需要图片', T, False),
            ('餐前餐后', 'meal_timing', 'VARCHAR(16)', '餐前餐后', T, False),
            ('排序号', 'sort_no', 'INT', '排序号', I, False),
            ('状态', 'status', 'TINYINT', '状态', S, False),
            ('备注', 'remark', 'VARCHAR(255)', '备注', T, False),
            ('字母索引', 'letter_index', 'VARCHAR(64)', '字母索引', T, False),
            ('检查类型编码', 'check_type_code', 'VARCHAR(16)', '检查类型编码', T, False),
            ('性别编码', 'gender_code', 'VARCHAR(16)', '性别编码', T, False),
            ('婚姻编码', 'marital_code', 'VARCHAR(16)', '婚姻编码', T, False),
            ('互认编码', 'mutual_code', 'VARCHAR(64)', '互认编码', T, False),
            ('组合项目ID', 'id', 'BIGINT', '组合项目ID', 'id', False),
        ]
    }),
])

# 已有表在 V2 中定义的列，导入时给默认值（Excel 无对应列）
LEGACY_DEFAULTS = {
    'kb_exam_item': {'institution_id': '0', 'campus_id': 'NULL', 'exam_type': 'NULL',
                     'share_scope': '2', 'price': '0.00', 'is_deleted': '0'},
    'kb_combo_item': {'institution_id': '0', 'campus_id': 'NULL', 'item_codes': 'NULL',
                      'share_scope': '2', 'is_deleted': '0'},
}

AUDIT_COLS = [
    ('institution_id', 'BIGINT NOT NULL DEFAULT 0'),
    ('created_at', 'DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP'),
    ('updated_at', 'DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP'),
    ('is_deleted', 'TINYINT NOT NULL DEFAULT 0'),
]


def mysql(sql, db=True):
    cmd = [MYSQL, '-h' + DB['host'], '-P' + DB['port'], '-u' + DB['user'],
           '-p' + DB['password'], '--default-character-set=utf8mb4', '-N', '-B']
    if db:
        cmd.append(DB['db'])
    cmd += ['-e', sql]
    r = subprocess.run(cmd, capture_output=True, text=True, encoding='utf-8', errors='replace')
    if r.returncode:
        raise RuntimeError('mysql error: ' + (r.stderr or '')[:500])
    return r.stdout


def existing_columns(table):
    out = mysql("SELECT COLUMN_NAME FROM information_schema.COLUMNS "
                "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='%s'" % table)
    return {x.strip() for x in out.splitlines() if x.strip()}


def existing_tables():
    out = mysql("SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE()")
    return {x.strip() for x in out.splitlines() if x.strip()}


def sql_str(v):
    """MySQL 字符串字面量（单引号转义 + 反斜杠转义），不使用双引号以兼容 sql_mode。"""
    s = str(v).replace('\\', '\\\\').replace("'", "''")
    return "'" + s + "'"


def bigint_str(v):
    """19 位雪花 ID 必须精确转换，避免 float 丢精度。"""
    v = v.strip()
    if 'e' in v.lower() or '.' in v:
        try:
            return str(int(float(v)))
        except ValueError:
            return 'NULL'
    try:
        return str(int(v))
    except ValueError:
        return 'NULL'


def sql_val(raw, converter, sqltype):
    if raw is None or str(raw).strip() == '':
        return 'NULL'
    v = str(raw).strip()
    if converter == 'id':
        return bigint_str(v)
    if converter == 'int':
        try:
            return str(int(float(v)))
        except ValueError:
            return 'NULL'
    if converter == 'status':
        if v in ('启用', '正常', '有效', '1', '是'):
            return '1'
        if v in ('停用', '禁用', '作废', '0', '否'):
            return '0'
        try:
            return str(int(float(v)))
        except ValueError:
            return '1'
    if converter == 'flag':
        return '1' if v in ('1', '是', 'Y', 'true', 'True') else '0'
    if converter == 'json':
        try:
            json.loads(v)
            return sql_str(v)
        except (ValueError, TypeError):
            return 'NULL'
    if sqltype.startswith('BIGINT') or sqltype.startswith('INT') or sqltype.startswith('TINYINT'):
        return bigint_str(v)
    if sqltype.startswith('DECIMAL'):
        try:
            return str(float(v))
        except ValueError:
            return 'NULL'
    return sql_str(v)


def col_decl(col, sqltype):
    if col == 'id':
        return 'id BIGINT NOT NULL'
    if sqltype == 'JSON':
        return '%s JSON DEFAULT NULL' % col
    if sqltype == 'TEXT':
        return '%s TEXT' % col
    return '%s %s DEFAULT NULL' % (col, sqltype)


def add_column_if_missing(table, col, decl):
    """生成幂等 ALTER：列不存在才添加，不依赖当前库状态，可重复执行。"""
    cond = ("SELECT COUNT(*) FROM information_schema.COLUMNS "
            "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='%s' AND COLUMN_NAME='%s'" % (table, col))
    stmt = 'ALTER TABLE %s ADD COLUMN %s' % (table, decl)
    return ("SET @sql = IF((%s)=0, '%s', 'SELECT 1');\n"
            "PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;" % (cond, stmt))


def build_upgrade():
    """自包含的完整增量 DDL：空库可建表，已有库补缺失列，全程可重复执行。"""
    lines = ['-- HMS 基础数据清单：增量 DDL（自包含、幂等，空库与已有库均可执行）',
             '-- 中文含义见 catalog-meta.json；DDL 内不写 COMMENT 以兼容 sql_mode',
             'SET NAMES utf8mb4;', '']
    for key, cfg in CATALOGS.items():
        table = cfg['table']
        cols = cfg['columns']
        lines.append('-- ==== %s -> %s ====' % (cfg['title'], table))
        audit = AUDIT_COLS if cfg['new_table'] else []
        ensure = [(c[1], col_decl(c[1], c[2])) for c in cols] + [(a[0], a[0] + ' ' + a[1]) for a in audit]
        if cfg['new_table']:
            defs = ['  ' + d for _, d in ensure]
            defs.append('  PRIMARY KEY (id)')
            defs.append('  UNIQUE KEY uk_%s_code (%s)' % (table, cols[0][1]))
            lines.append('CREATE TABLE IF NOT EXISTS %s (' % table)
            lines.append(',\n'.join(defs))
            lines.append(') ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;')
        # 每一列都按 information_schema 判断后再 ADD，重复执行不会报 Duplicate column
        for col, decl in ensure:
            if col == 'id':
                continue
            lines.append(add_column_if_missing(table, col, decl))
        # 诊断清单「所属科室」为多科室拼接（最长 251 字符），幂等放宽列宽
        if key == 'diagnosis':
            lines.append('ALTER TABLE kb_diagnosis MODIFY COLUMN dept_name VARCHAR(512) DEFAULT NULL;')
        lines.append('')
    return '\n'.join(lines) + '\n'


def read_rows(cfg):
    path = os.path.join(ROOT, cfg['file'])
    sheets = read_workbook(path)
    head, rows = normalized_rows(sheets[0]['rows'])
    idx = {name: i for i, name in enumerate(head)}
    for header, *_ in cfg['columns']:
        if header not in idx:
            raise RuntimeError('%s 缺少表头列：%s（实际表头 %s）' % (cfg['file'], header, head))
    out = []
    for r in rows:
        rec = {}
        for header, col, sqltype, label, conv, search in cfg['columns']:
            pos = idx[header]
            rec[col] = r[pos] if pos < len(r) else ''
        out.append(rec)
    return out


def build_import():
    lines = ['-- HMS 基础数据清单：数据导入（按 Excel 主键幂等，可重复执行）',
             'SET NAMES utf8mb4;', '']
    stats = {}
    # 清理 V2 初始化演示数据，使导入结果与清单严格一致
    lines.append("DELETE FROM kb_exam_item WHERE item_code LIKE 'ITEM-%';")
    lines.append("DELETE FROM kb_combo_item WHERE combo_code LIKE 'COMBO-%';")
    lines.append('')
    for key, cfg in CATALOGS.items():
        table = cfg['table']
        cols = cfg['columns']
        rows = read_rows(cfg)
        ids = [r['id'] for r in rows]
        dup = len(ids) - len(set(ids))
        bad = sum(1 for x in ids if not str(x).strip().isdigit())
        stats[key] = {'file': cfg['file'], 'table': table, 'rows': len(rows),
                      'duplicate_ids': dup, 'invalid_ids': bad}
        lines.append('-- ==== %s：%d 行 -> %s ====' % (cfg['title'], len(rows), table))
        all_cols = [c[1] for c in cols]
        defaults = LEGACY_DEFAULTS.get(table, {})
        if defaults:
            all_cols = list(defaults.keys()) + all_cols
        for r in rows:
            vals = []
            for c in all_cols:
                if c in defaults:
                    vals.append(defaults[c])
                else:
                    spec = next(x for x in cols if x[1] == c)
                    vals.append(sql_val(r.get(c), spec[4], spec[2]))
            updates = ', '.join('%s = VALUES(%s)' % (c, c) for c in all_cols if c != 'id')
            lines.append('INSERT INTO %s (%s) VALUES (%s) ON DUPLICATE KEY UPDATE %s;'
                         % (table, ', '.join(all_cols), ', '.join(vals), updates))
        lines.append('')
    return '\n'.join(lines), stats


def main():
    apply = '--apply' in sys.argv
    up = build_upgrade()
    imp, stats = build_import()
    meta = {}
    for key, cfg in CATALOGS.items():
        meta[key] = {
            'table': cfg['table'], 'title': cfg['title'], 'file': cfg['file'],
            'columns': [{'prop': c[1], 'label': c[3], 'sqlType': c[2],
                         'search': bool(c[5]), 'editable': c[1] != 'id'} for c in cfg['columns']]
        }
    with open(os.path.join(BASE, 'catalog-upgrade.sql'), 'w', encoding='utf-8') as f:
        f.write(up)
    with open(os.path.join(BASE, 'catalog-import.sql'), 'w', encoding='utf-8') as f:
        f.write(imp)
    with open(os.path.join(BASE, 'catalog-meta.json'), 'w', encoding='utf-8') as f:
        json.dump(meta, f, ensure_ascii=False, indent=2)
    print('generated: catalog-upgrade.sql / catalog-import.sql / catalog-meta.json')
    print(json.dumps(stats, ensure_ascii=False, indent=2))
    if apply:
        for fname in ('catalog-upgrade.sql', 'catalog-import.sql'):
            path = os.path.join(BASE, fname)
            cmd = [MYSQL, '-h' + DB['host'], '-P' + DB['port'], '-u' + DB['user'],
                   '-p' + DB['password'], '--default-character-set=utf8mb4', DB['db']]
            with open(path, 'rb') as fh:
                r = subprocess.run(cmd, stdin=fh, capture_output=True, text=True,
                                   encoding='utf-8', errors='replace')
            if r.returncode:
                print('FAILED %s: %s' % (fname, (r.stderr or '')[:800]))
                sys.exit(1)
            print('applied:', fname, (r.stderr or '').strip()[:200])
        print('\n=== 入库校验 ===')
        for key, cfg in CATALOGS.items():
            n = mysql("SELECT COUNT(*) FROM %s" % cfg['table']).strip().splitlines()[0]
            print('%-12s %-18s rows=%s (expect %s)' % (key, cfg['table'], n, stats[key]['rows']))


if __name__ == '__main__':
    main()
