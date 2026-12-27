// 把原型里已核对过的 GUIDE / TROUBLE 同步进后端知识库，避免两套口径
const fs = require('fs');

const HTML = 'D:/DownLoad/hms-parent/assistant-bot-prototype.html';
const KB = 'D:/DownLoad/hms-parent/hms-admin-api/src/main/resources/assistant/knowledge.json';

const html = fs.readFileSync(HTML, 'utf8');
const guideLit = html.match(/const GUIDE = (\[[\s\S]*?\n\]);/);
const troubleLit = html.match(/const TROUBLE = (\[[\s\S]*?\n\]);/);
if (!guideLit || !troubleLit) { console.error('EXTRACT_FAIL'); process.exit(1); }

const GUIDE = eval(guideLit[1]);
const TROUBLE = eval(troubleLit[1]);

const kb = JSON.parse(fs.readFileSync(KB, 'utf8'));

kb.guide = GUIDE.map((g, i) => ({
  id: 'mod-' + (i + 1),
  title: g.k,
  kw: g.kw || [],
  route: (g.steps && g.steps[0] ? g.steps[0] : '').slice(0, 60),
  steps: g.steps || [],
  tips: g.tips || []
}));

kb.trouble = TROUBLE.map((t, i) => ({
  id: 'tr-' + (i + 1),
  q: t.q,
  kw: t.kw || [],
  cause: t.cause || [],
  check: t.check || [],
  fix: t.fix || []
}));

fs.writeFileSync(KB, JSON.stringify(kb, null, 2), 'utf8');
console.log('guide=' + kb.guide.length + ' trouble=' + kb.trouble.length + ' doctor=' + kb.doctor.length);
console.log('titles=' + kb.guide.map(g => g.title).join(','));
