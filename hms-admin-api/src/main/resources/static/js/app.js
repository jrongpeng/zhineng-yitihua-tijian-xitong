(function (global) {
  'use strict';

  // 菜单结构：与 sys_menu 权限编码保持一致
  var MENUS = [
    { code: 'dashboard', name: '控制台', desc: '运行总览', icon: 'i-grid', url: '/pages/dashboard.html' },
    { code: 'exam:register', name: '登记管理', desc: '接待与建档', icon: 'i-user-plus', children: [
      { code: 'exam:register:list', name: '体检列表', url: '/pages/register.html' },
      { code: 'exam:register:add', name: '到检登记', url: '/pages/checkin.html' }
    ]},
    { code: 'exam:result', name: '结果管理', desc: '录入与复核', icon: 'i-doc', children: [
      { code: 'exam:result:input', name: '结果录入', url: '/pages/result.html' }
    ]},
    { code: 'exam:chief', name: '总检管理', desc: '预总检 / 总审', icon: 'i-shield', children: [
      { code: 'exam:chief:pre', name: '预总检', url: '/pages/chief.html' },
      { code: 'exam:chief:audit', name: '总审', url: '/pages/chief.html?mode=audit' }
    ]},
    { code: 'exam:report', name: '报告管理', desc: '报告发放与归档', icon: 'i-doc', children: [
      { code: 'exam:report:dispatch1', name: '发放报告1', url: '/pages/report1.html' }
    ]},
    { code: 'checkSheet:list', name: '检查单设置', desc: '模板与项目', icon: 'i-sliders', url: '/pages/checkSheet.html' },
    { code: 'sys:config', name: '系统配置', desc: '消息与参数', icon: 'i-gear', children: [
      { code: 'sys:config:message', name: '消息管理', url: '/pages/message.html' }
    ]}
  ];

  // 侧栏分组：仅用于展示，不影响权限判断
  var GROUPS = [
    { name: '工作台', codes: ['dashboard'] },
    { name: '体检业务', codes: ['exam:register', 'exam:result', 'exam:chief', 'exam:report', 'checkSheet:list'] },
    { name: '系统', codes: ['sys:config'] }
  ];

  var COLLAPSE_KEY = 'hms_sidebar_collapsed';

  // 待办卡示例数据：接口就绪后由 loadTodoStat() 覆盖
  var TODO_STAT = { total: 12, overdue: 3, percent: 64 };

  function svgIcon(id) {
    return '<svg class="icon" aria-hidden="true"><use href="#' + id + '"></use></svg>';
  }

  function findMenu(code) {
    var i, j;
    for (i = 0; i < MENUS.length; i++) {
      if (MENUS[i].code === code) return MENUS[i];
      var cs = MENUS[i].children || [];
      for (j = 0; j < cs.length; j++) {
        if (cs[j].code === code) return { parent: MENUS[i], child: cs[j] };
      }
    }
    return null;
  }

  function nameOf(code) {
    var m = findMenu(code);
    if (!m) return '';
    if (m.child) return m.child.name;
    return m.name;
  }

  var App = {
    tabs: [],
    activeTab: null,
    expanded: {},

    init: function () {
      var token = Common.getToken();
      if (!token) {
        window.location.href = '/login.html';
        return;
      }
      if (localStorage.getItem(COLLAPSE_KEY) === '1') {
        document.getElementById('app').classList.add('is-collapsed');
      }
      App.renderUser();
      App.renderMenu();
      App.renderTodo();
      App.openTab('dashboard', '控制台', '/pages/dashboard.html');
      App.bindEvents();

      // 校验 token 有效性（失败时 Common.request 内部会跳登录页）
      Common.get('/admin/auth/me').then(function (user) {
        localStorage.setItem('hms_user', JSON.stringify(user));
        App.renderUser();
        App.renderMenu();
        App.syncActive();
      }).catch(function () { /* 已由 Common 处理 */ });
    },

    renderUser: function () {
      var user = Common.getUser();
      var name = user.realName || user.username || '用户';
      var perms = user.permissions || [];
      document.getElementById('userName').textContent = name;
      document.getElementById('userAvatar').textContent = name.charAt(0);
      document.getElementById('userRole').textContent =
        perms.length ? '体检中心 · 管理员' : '体检中心 · 客户账号';
      document.getElementById('userInfoLine').textContent =
        (user.username || '-') + ' · ' + (perms.length ? perms.length + ' 项权限' : '客户账号');
    },

    renderTodo: function () {
      var total = document.getElementById('todoTotal');
      if (!total) return;
      total.textContent = TODO_STAT.total;
      document.getElementById('todoBar').style.width = TODO_STAT.percent + '%';
      document.getElementById('todoOverdue').textContent = TODO_STAT.overdue;
    },

    renderMenu: function () {
      var user = Common.getUser();
      var perms = user.permissions || [];
      var isAdmin = perms.length > 0;

      function visible(m) {
        if (isAdmin) return true;
        if (Common.hasPerm(m.code)) return true;
        return (m.children || []).some(function (c) { return Common.hasPerm(c.code); });
      }

      var html = '';
      GROUPS.forEach(function (g) {
        var items = [];
        g.codes.forEach(function (code) {
          MENUS.forEach(function (m) {
            if (m.code === code && visible(m)) items.push(m);
          });
        });
        if (!items.length) return;

        html += '<div class="group"><div class="group-label">' + g.name + '</div><ul class="list">';
        items.forEach(function (m) {
          var hasKids = m.children && m.children.length;
          if (hasKids) {
            html += '<li class="item has-children" data-code="' + m.code + '">' +
              '<button class="row" type="button" data-act="parent" data-code="' + m.code + '" aria-expanded="false" aria-label="' + m.name + '">' +
                '<span class="ico">' + svgIcon(m.icon) + '</span>' +
                '<span class="txt"><span class="t">' + m.name + '</span><span class="s">' + m.desc + '</span></span>' +
                '<svg class="icon chev" aria-hidden="true"><use href="#i-chevron"></use></svg>' +
              '</button>' +
              '<div class="sub"><div class="sub-inner">';

            m.children.forEach(function (c) {
              if (!isAdmin && !Common.hasPerm(c.code)) return;
              html += '<button class="row subrow" type="button" data-act="open" data-code="' + c.code +
                '" data-name="' + c.name + '" data-url="' + c.url + '"><span class="label">' + c.name + '</span></button>';
            });

            html += '</div></div><div class="flyout"><div class="flyout-title">' + m.name + '</div>';
            m.children.forEach(function (c) {
              if (!isAdmin && !Common.hasPerm(c.code)) return;
              html += '<button class="flyout-row" type="button" data-act="open" data-code="' + c.code +
                '" data-name="' + c.name + '" data-url="' + c.url + '">' + c.name + '</button>';
            });
            html += '</div></li>';
          } else {
            html += '<li class="item" data-code="' + m.code + '">' +
              '<button class="row" type="button" data-act="open" data-code="' + m.code +
                '" data-name="' + m.name + '" data-url="' + m.url + '" aria-label="' + m.name + '">' +
                '<span class="ico">' + svgIcon(m.icon) + '</span>' +
                '<span class="txt"><span class="t">' + m.name + '</span><span class="s">' + m.desc + '</span></span>' +
              '</button><span class="tip">' + m.name + '</span></li>';
          }
        });
        html += '</ul></div>';
      });

      document.getElementById('menu').innerHTML = html;
      App.restoreExpanded();
    },

    restoreExpanded: function () {
      Object.keys(App.expanded).forEach(function (code) {
        if (!App.expanded[code]) return;
        var li = document.querySelector('#menu .item[data-code="' + code + '"]');
        if (li) {
          li.classList.add('open');
          var btn = li.querySelector('.row');
          if (btn) btn.setAttribute('aria-expanded', 'true');
        }
      });
    },

    syncActive: function () {
      document.querySelectorAll('#menu .row[data-code]').forEach(function (el) {
        el.classList.toggle('is-active', el.dataset.code === App.activeTab && el.dataset.act === 'open');
      });
      document.querySelectorAll('#menu .item').forEach(function (li) {
        li.classList.remove('has-active');
      });
      document.querySelectorAll('#menu .flyout-row').forEach(function (el) {
        el.classList.toggle('is-active', el.dataset.code === App.activeTab);
      });

      var found = findMenu(App.activeTab);
      if (found && found.parent) {
        var li = document.querySelector('#menu .item[data-code="' + found.parent.code + '"]');
        if (li) {
          li.classList.add('has-active', 'open');
          App.expanded[found.parent.code] = true;
          var btn = li.querySelector('.row');
          if (btn) btn.setAttribute('aria-expanded', 'true');
        }
      }
    },

    toggleGroup: function (code) {
      var li = document.querySelector('#menu .item[data-code="' + code + '"]');
      if (!li) return;
      var open = li.classList.toggle('open');
      App.expanded[code] = open;
      var btn = li.querySelector('.row');
      if (btn) btn.setAttribute('aria-expanded', open ? 'true' : 'false');
    },

    openTab: function (code, name, url) {
      if (code === 'profile') {
        Common.toast('个人设置功能待实现');
        return;
      }
      void name;
      var existing = App.tabs.find(function (t) { return t.code === code; });
      if (!existing) {
        existing = { code: code, name: name, url: url };
        App.tabs.push(existing);
      }
      App.activeTab = code;
      App.renderTabs();
      document.getElementById('mainFrame').src = url;
      document.getElementById('breadcrumb').textContent = name;
    },

    closeTab: function (code, event) {
      if (event) event.stopPropagation();
      App.tabs = App.tabs.filter(function (t) { return t.code !== code; });
      if (App.activeTab === code) {
        var last = App.tabs[App.tabs.length - 1];
        if (last) {
          App.activeTab = last.code;
          document.getElementById('mainFrame').src = last.url;
          document.getElementById('breadcrumb').textContent = last.name;
        }
      }
      App.renderTabs();
    },

    renderTabs: function () {
      var html = App.tabs.map(function (t) {
        var active = t.code === App.activeTab ? ' active' : '';
        return '<div class="tab' + active + '" data-code="' + t.code + '">' +
          '<span>' + t.name + '</span>' +
          (t.code === 'dashboard' ? '' : '<span class="tab-close" data-close="' + t.code + '">×</span>') +
          '</div>';
      }).join('');
      var tabsEl = document.getElementById('tabs');
      tabsEl.innerHTML = html;
      tabsEl.querySelectorAll('.tab').forEach(function (el) {
        el.onclick = function (e) {
          var close = e.target.getAttribute('data-close');
          if (close) { App.closeTab(close, e); return; }
          var tab = App.tabs.find(function (t) { return t.code === el.dataset.code; });
          if (tab) {
            App.activeTab = tab.code;
            document.getElementById('mainFrame').src = tab.url;
            document.getElementById('breadcrumb').textContent = tab.name;
            App.renderTabs();
          }
        };
      });
      App.syncActive();
    },

    setCollapsed: function (v) {
      document.getElementById('app').classList.toggle('is-collapsed', v);
      localStorage.setItem(COLLAPSE_KEY, v ? '1' : '0');
    },

    bindEvents: function () {
      var appEl = document.getElementById('app');
      var trigger = document.getElementById('userTrigger');
      var userMenu = document.getElementById('userMenu');

      document.getElementById('collapseBtn').onclick = function () {
        App.setCollapsed(!appEl.classList.contains('is-collapsed'));
      };

      document.getElementById('cmdBtn').onclick = function () {
        Common.toast('命令面板待接入');
      };

      // 菜单事件（委托，重渲染后依然有效）
      document.getElementById('menu').addEventListener('click', function (e) {
        var btn = e.target.closest('[data-act]');
        if (!btn) return;
        var code = btn.dataset.code;
        if (btn.dataset.act === 'parent') {
          if (appEl.classList.contains('is-collapsed')) {
            App.setCollapsed(false);
            var li = document.querySelector('#menu .item[data-code="' + code + '"]');
            if (li) { li.classList.add('open'); App.expanded[code] = true; }
            return;
          }
          App.toggleGroup(code);
          return;
        }
        if (appEl.classList.contains('is-collapsed')) App.setCollapsed(false);
        App.openTab(code, btn.dataset.name || nameOf(code), btn.dataset.url);
      });

      trigger.onclick = function (e) {
        e.stopPropagation();
        userMenu.classList.toggle('show');
      };
      document.addEventListener('click', function () { userMenu.classList.remove('show'); });

      document.addEventListener('keydown', function (e) {
        if ((e.metaKey || e.ctrlKey) && String(e.key).toLowerCase() === 'b') {
          e.preventDefault();
          App.setCollapsed(!appEl.classList.contains('is-collapsed'));
        }
      });
    },

    logout: function () {
      var token = Common.getToken();
      if (token) {
        fetch('/admin/auth/logout', {
          method: 'POST',
          headers: { 'Authorization': 'Bearer ' + token }
        }).finally(function () { Common.logout(); });
      } else {
        Common.logout();
      }
    }
  };

  global.App = App;
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', App.init);
  } else {
    App.init();
  }
})(window);
