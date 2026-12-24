(function (global) {
  'use strict';

  var Common = {};

  Common.getToken = function () {
    return localStorage.getItem('hms_token');
  };

  Common.getUser = function () {
    try {
      return JSON.parse(localStorage.getItem('hms_user') || '{}');
    } catch (e) {
      return {};
    }
  };

  Common.hasPerm = function (code) {
    var user = Common.getUser();
    var perms = user.permissions || [];
    return perms.indexOf(code) >= 0;
  };

  /**
   * 统一 API 请求，自动携带 Bearer token，统一处理业务码与登录失效。
   */
  Common.request = function (url, options) {
    options = options || {};
    var headers = options.headers || {};
    headers['Content-Type'] = 'application/json';
    var token = Common.getToken();
    if (token) {
      headers['Authorization'] = 'Bearer ' + token;
    }
    return fetch(url, {
      method: options.method || 'GET',
      headers: headers,
      body: options.body ? JSON.stringify(options.body) : undefined
    }).then(function (resp) {
      return resp.json().catch(function () {
        throw new Error('服务返回格式异常（HTTP ' + resp.status + '）');
      });
    }).then(function (res) {
      var code = res.code;
      if (code === '0' || code === 0 || code === 200) {
        return res.data;
      }
      if (code === '30000' || code === 30000) {
        Common.logout();
        throw new Error('登录已失效，请重新登录');
      }
      var err = new Error(res.message || '请求失败');
      err.code = code;
      throw err;
    });
  };

  Common.get = function (url) { return Common.request(url, { method: 'GET' }); };
  Common.post = function (url, body) { return Common.request(url, { method: 'POST', body: body }); };
  Common.put = function (url, body) { return Common.request(url, { method: 'PUT', body: body }); };
  Common.del = function (url) { return Common.request(url, { method: 'DELETE' }); };

  Common.logout = function () {
    localStorage.removeItem('hms_token');
    localStorage.removeItem('hms_refresh_token');
    localStorage.removeItem('hms_user');
    if (window.top !== window) {
      window.top.location.href = '/login.html';
    } else {
      window.location.href = '/login.html';
    }
  };

  Common.formatDate = function (value) {
    if (!value) return '-';
    var d = new Date(value);
    if (isNaN(d.getTime())) return value;
    var p = function (n) { return n < 10 ? '0' + n : '' + n; };
    return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) +
      ' ' + p(d.getHours()) + ':' + p(d.getMinutes());
  };

  Common.escapeHtml = function (value) {
    if (value == null) return '';
    return String(value).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  };

  Common.toast = function (message, isError) {
    var parent = window.top !== window ? window.top.document : document;
    var toast = parent.getElementById('globalToast');
    if (!toast) {
      toast = parent.createElement('div');
      toast.id = 'globalToast';
      toast.className = 'toast';
      parent.body.appendChild(toast);
    }
    toast.textContent = message;
    toast.style.background = isError ? '#d14b4b' : '#323c48';
    toast.classList.add('show');
    clearTimeout(toast._timer);
    toast._timer = setTimeout(function () { toast.classList.remove('show'); }, 2500);
  };

  global.Common = Common;
})(window);
