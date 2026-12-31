// 请求编号仅在当前表单有效，切换用途或修改手机号必须重新获取。
(() => {
  const form = document.querySelector('form');
  const fields = form.elements;
  const tabs = document.querySelectorAll('[data-mode]');
  const status = document.querySelector('[role=status]');
  const send = document.querySelector('#send');
  const submit = document.querySelector('#submit');
  let mode = 'password', requestId = '', busy = false;
  function message(text, error = false) {
    status.textContent = text;
    status.dataset.error = String(error);
  }
  function resetCode() {
    requestId = '';
    fields.code.value = '';
  }
  function select(next) {
    mode = next;
    form.reset();
    resetCode();
    message('');
    tabs.forEach(tab => tab.setAttribute('aria-pressed', String(tab.dataset.mode === mode)));
    const visible = {
      username: mode !== 'sms', password: mode !== 'sms', confirm: mode === 'register',
      remember: mode !== 'register', phone: mode !== 'password', code: mode !== 'password'
    };
    for (const [name, show] of Object.entries(visible)) {
      fields[name].closest('label').hidden = !show;
      fields[name].disabled = !show;
    }
    submit.textContent = mode === 'register' ? '注册并返回登录' : '登录';
  }
  function lock(value) {
    busy = value;
    for (const control of [...tabs, ...form.elements]) {
      control.disabled = value || !!control.closest('[hidden]');
    }
  }
  async function api(path, body) {
    const response = await fetch('/api/auth/' + path, {
      credentials:'same-origin', cache:'no-store', signal:AbortSignal.timeout(15000),
      ...(body && {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)})
    });
    if (response.status !== (path === 'sms-code' ? 202 : 204)) {
      const errors = {
        400:'请检查填写格式。', 401:mode === 'password' ? '用户名或密码有误，或尝试过于频繁。' : '验证失败，请检查验证码及用途。新用户请先注册。',
        403:'请通过指定的 HTTPS 地址访问。', 429:'发送过于频繁，请稍后再试。'
      };
      throw new Error(errors[response.status] || '服务暂不可用，请稍后再试。');
    }
    return response;
  }
  async function run(action) {
    if (busy) return;
    lock(true);
    message('正在处理…');
    try { await action(); }
    catch (e) { message(e.constructor === Error ? e.message : '请求未完成，请检查网络后重试。', true); }
    finally { lock(false); }
  }
  form.addEventListener('submit', event => {
    event.preventDefault();
    if (busy || location.protocol !== 'https:') return;
    const {username, password, phone, code, remember} = fields;
    if (mode !== 'sms' && new TextEncoder().encode(password.value).length > 72)
      return message('密码不能超过 72 字节。', true);
    if (mode === 'register' && password.value !== fields.confirm.value)
      return message('两次输入的密码不一致。', true);
    if (mode !== 'password' && !requestId) return message('请先获取验证码。', true);
    run(async () => {
      const account = {username:username.value, password:password.value};
      const sms = {phone:phone.value, code:code.value, requestId};
      password.value = fields.confirm.value = code.value = '';
      if (mode === 'register') {
        await api('register', {...account, ...sms});
        select('password');
        fields.username.value = account.username;
        message('注册成功，请使用新账号登录。');
        return;
      }
      await api(mode + '-login', {...(mode === 'password' ? account : sms), remember:remember.checked});
      await api('session');
      const channel = new BroadcastChannel('invest-session');
      channel.postMessage('changed');
      channel.close();
      location.replace('workbench.html#dashboard');
    });
  });
  select('password');
  if (location.protocol !== 'https:') {
    lock(true);
    return message('登录需要通过已配置的 HTTPS 服务访问。', true);
  }
  if (location.hash === '#expired') message('登录已失效，请重新登录。', true);
  if (location.hash === '#logout') message('已退出登录。');
  if (location.hash === '#unavailable') message('无法确认会话，已隐藏本人数据，请重试。', true);
  tabs.forEach(tab => tab.onclick = () => select(tab.dataset.mode));
  fields.phone.oninput = resetCode;
  send.onclick = () => {
    if (!fields.phone.reportValidity()) return;
    run(async () => {
      const response = await api('sms-code', {phone:fields.phone.value, purpose:mode === 'register' ? 'REGISTER' : 'LOGIN'});
      const result = await response.json();
      requestId = result.requestId;
      fields.code.value = '';
      message(result.status === 'UNKNOWN' ? '发送结果未知，请先等待短信，勿立即重发。' : '验证码已发送，请在有效期内输入。');
    });
  };
  addEventListener('pagehide', () => { form.reset(); resetCode(); });
})();
