// 生成 iframe 嵌入版面板：隐藏原型自带的示意系统外壳，面板铺满容器
const fs = require('fs');
const SRC = 'D:/DownLoad/hms-parent/assistant-bot-prototype.html';
const DST = 'D:/DownLoad/hms-frontend/hms-admin-web/public/prototypes/assistant-bot-panel.html';

let html = fs.readFileSync(SRC, 'utf8');
const before = html.length;

const PANEL_CSS = `
/* ===== 嵌入模式：iframe 内使用（5173 系统悬浮球抽屉） ===== */
html.panel-mode, html.panel-mode body{height:100%;background:#f7fafb;overflow:hidden}
html.panel-mode .app{display:none!important}
html.panel-mode .fab{display:none!important}
html.panel-mode .bot{
  position:fixed;left:0;top:0;right:0;bottom:0;width:auto;height:auto;max-height:none;max-width:none;
  border-radius:0;box-shadow:none;z-index:1;transform:none;opacity:1;pointer-events:auto
}
html.panel-mode .bot.on{transform:none}
/* 抽屉头部已由系统提供标题与关闭按钮，这里去掉重复的头部 */
html.panel-mode .bot-hd{display:none!important}
html.panel-mode .chat{padding:14px 12px 8px}
/* 嵌入时禁用页面级滚动，避免出现双滚动条 */
html.panel-mode ::-webkit-scrollbar{width:8px;height:8px}
html.panel-mode ::-webkit-scrollbar-thumb{background:#d9e5df;border-radius:4px}
`;

// 1) 注入 panel CSS
const i = html.indexOf('</style>');
if (i < 0) { console.error('NO_STYLE'); process.exit(1); }
html = html.slice(0, i) + PANEL_CSS + html.slice(i);

// 2) html 标签加 panel-mode 类
html = html.replace(/<html([^>]*)>/, '<html$1 class="panel-mode">');

// 3) 支持 ?tab=guide|doctor|report|rec|quiz
html = html.replace(
  "const h = location.hash.replace('#','');",
  "const qs = new URLSearchParams(location.search);\n  const h = (qs.get('tab') || location.hash.replace('#','') || '').trim();"
);
if (!html.includes('new URLSearchParams(location.search)')) { console.error('NO_TAB_PATCH'); process.exit(1); }

fs.writeFileSync(DST, html, 'utf8');
console.log('src=' + before + ' dst=' + html.length + ' -> ' + DST);
