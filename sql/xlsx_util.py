# -*- coding: utf-8 -*-
"""
标准库实现的 xlsx 读取工具（无需 openpyxl / pandas）。

用法：
    from xlsx_util import read_workbook
    for sheet in read_workbook(path):
        print(sheet['name'], sheet['rows'])

返回：list[{'name': str, 'rows': list[list[str]]}]，空单元格补 ''。
"""
import re
import zipfile
import xml.etree.ElementTree as ET

NS_MAIN = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
NS_REL = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships'
NS_PKG = 'http://schemas.openxmlformats.org/package/2006/relationships'
Q = lambda tag: '{%s}%s' % (NS_MAIN, tag)


def _col_index(ref):
    """'AB12' -> 27 (0-based)"""
    letters = re.match(r'([A-Z]+)', ref or '')
    if not letters:
        return 0
    n = 0
    for ch in letters.group(1):
        n = n * 26 + (ord(ch) - 64)
    return n - 1


def _read_shared_strings(z):
    if 'xl/sharedStrings.xml' not in z.namelist():
        return []
    root = ET.fromstring(z.read('xl/sharedStrings.xml'))
    out = []
    for si in root.findall(Q('si')):
        # 兼容富文本 <r><t>..</t></r>
        out.append(''.join(t.text or '' for t in si.iter(Q('t'))))
    return out


def _sheet_paths(z):
    wb = ET.fromstring(z.read('xl/workbook.xml'))
    rels = {}
    if 'xl/_rels/workbook.xml.rels' in z.namelist():
        rr = ET.fromstring(z.read('xl/_rels/workbook.xml.rels'))
        for r in rr.findall('{%s}Relationship' % NS_PKG):
            rels[r.get('Id')] = r.get('Target')
    out = []
    for sh in wb.find(Q('sheets')).findall(Q('sheet')):
        rid = sh.get('{%s}id' % NS_REL)
        target = (rels.get(rid, 'worksheets/sheet1.xml') or 'worksheets/sheet1.xml').lstrip('/')
        # rels 里可能是绝对 "/xl/worksheets/sheet1.xml" 或相对 "worksheets/sheet1.xml"
        if not target.startswith('xl/'):
            target = 'xl/' + target
        out.append((sh.get('name'), target))
    return out


def _cell_value(c, shared):
    t = c.get('t')
    if t == 'inlineStr':
        is_el = c.find(Q('is'))
        return ''.join(x.text or '' for x in is_el.iter(Q('t'))) if is_el is not None else ''
    v = c.find(Q('v'))
    raw = (v.text or '') if v is not None else ''
    if t == 's':
        try:
            return shared[int(raw)]
        except (ValueError, IndexError):
            return ''
    if t == 'b':
        return '1' if raw == '1' else '0'
    return raw


def read_workbook(path):
    """读取 xlsx，返回 [{name, rows}]。"""
    result = []
    with zipfile.ZipFile(path) as z:
        shared = _read_shared_strings(z)
        for name, target in _sheet_paths(z):
            if target not in z.namelist():
                continue
            root = ET.fromstring(z.read(target))
            data = root.find(Q('sheetData'))
            rows = []
            if data is None:
                result.append({'name': name, 'rows': rows})
                continue
            for row_el in data.findall(Q('row')):
                cells = {}
                max_idx = -1
                for c in row_el.findall(Q('c')):
                    idx = _col_index(c.get('r'))
                    cells[idx] = _cell_value(c, shared)
                    if idx > max_idx:
                        max_idx = idx
                rows.append([cells.get(i, '') for i in range(max_idx + 1)])
            result.append({'name': name, 'rows': rows})
    return result


def normalized_rows(rows):
    """去掉全空行/尾部空列，返回 (表头, 数据行)。"""
    cleaned = []
    for r in rows:
        r = [str(x).strip() if x is not None else '' for x in r]
        while r and r[-1] == '':
            r.pop()
        if any(r):
            cleaned.append(r)
    if not cleaned:
        return [], []
    return cleaned[0], cleaned[1:]


if __name__ == '__main__':
    import sys
    for p in sys.argv[1:]:
        print('=== FILE:', p)
        for sh in read_workbook(p):
            head, body = normalized_rows(sh['rows'])
            print('  sheet:', sh['name'], '| rows:', len(body), '| cols:', len(head))
            print('  header:', head)
            for r in body[:3]:
                print('  sample:', r)
