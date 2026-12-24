(function (global) {
  'use strict';

  // 菜单结构：与 sys_menu 权限编码保持一致
  var MENUS = [
    {
      code: 'dashboard', name: '控制台', icon: '⌂', url: '/pages/dashboard.html'
    },
    {
      code: 'exam:register', name: '登记管理', icon: '☥', children: [
        { code: 'exam:register:list', name: '体检列表', url: '/pages/register.html' },
        { code: 'exam:register:add', name: '到检登记', url: '/pages/checkin.html' }
      ]
    },
    {
      code: 'exam:result', name: '结果管理', icon: '⚕', children: [
        { code: 'exam:result:input', name: '结果录入', url: '/pages/result.html' }
      ]
    },
    {
      code: 'exam:chief', name: '总检管理', icon: '✓', children: [
        { code: 'exam:chief:pre', name: '预总检', url: '/pages/chief.html' },
        { code: 'exam:chief:audit', name: '总审', url: '/pages/chief.html?mode=audit' }
      ]
    },
    {
      code: 'checkSheet:list', name: '检查单设置', icon: '▤', url: '/pages/checkSheet.html'
    },
    {
      code: 'sys:config', name: '系统配置', icon: '⚙', children: [
        { code: 'sys:config:message', name: '消息管理', url: '/pages/message.html' }
      ]
    }
  ];

  var App = {
    tabs: [],
    activeTab: null,

    init: function () {
      var token = Common.getToken();
      if (!token) {
        window.location.href = '/login.html';
        return;
      }
      App.renderUser();
      App.renderMenu();
      App.openTab('dashboard', '控制台', '/pages/dashboard.html');
      App.bindEvents();

      // 校验 token 有效性（失败时 Common.request 内部会跳登录页）
      Common.get('/admin/auth/me').then(function (user) {
        localStorage.setItem('hms_user', JSON.stringify(user));
        App.renderUser();
        App.renderMenu();
      }).catch(function () { /* 已由 Common 处理 */ });
    },

    renderUser: function () {
      var user = Common.getUser();
      var name = user.realName || user.username || '用户';
      document.getElementById('userName').textContent = name;
      document.getElementById('userAvatar').textContent = name.charAt(0);
      var perms = user.permissions || [];
      document.getElementById('userInfoLine').textContent =
        (user.username || '-') + ' · ' + (perms.length ? perms.length + ' 项权限' : '客户账号');
    },

    renderMenu: function () {
      var user = Common.getUser();
      var perms = user.permissions || [];
      var isAdmin = perms.length > 0;
      var html = '';
      MENUS.forEach(function (m) {
        // 管理员显示全部菜单；非管理员只显示自己有权限的菜单
        var visible = isAdmin || Common.hasPerm(m.code) ||
          (m.children || []).some(function (c) { return Common.hasPerm(c.code); });
        if (!visible) return;
        if (!m.children) {
          html += '<div class="menu-item" data-code="' + m.code + '" data-url="' + m.url + '" data-name="' + m.name + '">' +
            '<span class="menu-icon">' + m.icon + '</span><span class="menu-text">' + m.name + '</span></div>';
        } else {
          html += '<div class="menu-group"><div class="menu-item menu-parent" data-parent="' + m.code + '">' +
            '<span class="menu-icon">' + m.icon + '</span><span class="menu-text">' + m.name + '</span>' +
            '<span class="menu-arrow" style="margin-left:auto;font-size:10px">▾</span></div><div class="menu-children">';
          m.children.forEach(function (c) {
            if (isAdmin || Common.hasPerm(c.code)) {
              html += '<div class="menu-item" data-code="' + c.code + '" data-url="' + c.url + '" data-name="' + c.name + '">' +
                '<span class="menu-text">' + c.name + '</span></div>';
            }
          });
          html += '</div></div>';
        }
      });
      document.getElementById('menu').innerHTML = html;

      document.querySelectorAll('#menu .menu-item[data-url]').forEach(function (el) {
        el.onclick = function () {
          App.openTab(el.dataset.code, el.dataset.name, el.dataset.url);
        };
      });
      document.querySelectorAll('#menu .menu-parent').forEach(function (el) {
        el.onclick = function () {
          var children = el.nextElementSibling;
          if (children) {
            children.style.display = children.style.display === 'none' ? 'block' : 'none';
          }
        };
      });
    },

    openTab: function (code, name, url) {
      if (code === 'profile') {
        Common.toast('个人设置功能待实现');
        return;
      }
      var existing = App.tabs.find(function (t) { return t.code === code; });
      if (!existing) {
        existing = { code: code, name: name, url: url };
        App.tabs.push(existing);
      }
      App.activeTab = code;
      App.renderTabs();
      document.getElementById('mainFrame').src = url;
      document.getElementById('breadcrumb').textContent = '首页 / ' + name;
    },

    closeTab: function (code, event) {
      event.stopPropagation();
      App.tabs = App.tabs.filter(function (t) { return t.code !== code; });
      if (App.activeTab === code) {
        var last = App.tabs[App.tabs.length - 1];
        if (last) {
          App.activeTab = last.code;
          document.getElementById('mainFrame').src = last.url;
          document.getElementById('breadcrumb').textContent = '首页 / ' + last.name;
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
            document.getElementById('breadcrumb').textContent = '首页 / ' + tab.name;
            App.renderTabs();
          }
        };
      });
      document.querySelectorAll('#menu .menu-item[data-url]').forEach(function (el) {
        el.classList.toggle('active', el.dataset.code === App.activeTab);
      });
    },

    bindEvents: function () {
      document.getElementById('collapseBtn').onclick = function () {
        document.getElementById('sidebar').classList.toggle('collapsed');
      };
      var trigger = document.getElementById('userTrigger');
      var menu = document.getElementById('userMenu');
      trigger.onclick = function (e) {
        e.stopPropagation();
        menu.classList.toggle('show');
      };
      document.addEventListener('click', function () { menu.classList.remove('show'); });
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
