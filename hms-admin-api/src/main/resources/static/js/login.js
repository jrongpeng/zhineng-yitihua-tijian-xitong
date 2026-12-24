(function () {
  'use strict';

  var form = document.getElementById('loginForm');
  var btn = document.getElementById('loginBtn');
  var errorMsg = document.getElementById('errorMsg');
  var remember = document.getElementById('remember');

  // 记住账号
  var saved = localStorage.getItem('hms_saved_username');
  if (saved) {
    document.getElementById('username').value = saved;
    remember.checked = true;
  }

  document.getElementById('forgotPwd').onclick = function () {
    alert('请联系系统管理员重置密码');
  };

  form.onsubmit = function (e) {
    e.preventDefault();
    errorMsg.textContent = '';
    var username = document.getElementById('username').value.trim();
    var password = document.getElementById('password').value;
    if (!username || !password) {
      errorMsg.textContent = '请输入用户名和密码';
      return;
    }
    if (remember.checked) {
      localStorage.setItem('hms_saved_username', username);
    } else {
      localStorage.removeItem('hms_saved_username');
    }

    btn.disabled = true;
    btn.textContent = '登录中...';

    fetch('/admin/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        // 雪花ID超过 JS 安全整数范围，必须用字符串传递，否则精度丢失导致查不到用户
        institutionId: '1000000000000000001',
        username: username,
        password: password,
        userType: 1
      })
    })
      .then(function (r) { return r.json(); })
      .then(function (res) {
        if (res.code !== '0' && res.code !== 0) {
          errorMsg.textContent = res.message || '登录失败';
          btn.disabled = false;
          btn.textContent = '登 录';
          return;
        }
        var data = res.data;
        localStorage.setItem('hms_token', data.accessToken);
        localStorage.setItem('hms_refresh_token', data.refreshToken);
        localStorage.setItem('hms_user', JSON.stringify(data.userInfo));
        window.location.href = '/index.html';
      })
      .catch(function (err) {
        errorMsg.textContent = '网络异常，请检查服务是否已启动';
        btn.disabled = false;
        btn.textContent = '登 录';
        console.error(err);
      });
  };
})();
