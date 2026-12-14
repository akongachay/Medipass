(() => {
  const api = (path, options = {}) => fetch(path, {
    credentials: 'same-origin',
    ...options,
    headers: {
      ...(options.headers || {}),
      ...(options.body && !(options.body instanceof URLSearchParams) ? { 'Content-Type': 'application/json' } : {})
    }
  });
  const csrf = async () => (await (await api('/api/auth/csrf')).json()).token;
  const post = async (path, body) => {
    const token = await csrf();
    return api(path, {
      method: 'POST',
      headers: { 'X-XSRF-TOKEN': token },
      body: body instanceof URLSearchParams ? body : JSON.stringify(body)
    });
  };
  const getJson = async path => {
    const r = await api(path);
    if (!r.ok) throw Error(r.status === 401 ? 'Bạn chưa đăng nhập backend.' : 'API trả về lỗi ' + r.status);
    return r.json();
  };
  const b64decode = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0));
  const b64encode = b => btoa(String.fromCharCode(...new Uint8Array(b))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  const escHtml = s => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  let pendingShareToken = '';
  if (location.pathname === '/s' && location.hash.length > 1) {
    pendingShareToken = decodeURIComponent(location.hash.slice(1)).trim();
    history.replaceState(null, '', '/s');
  }

  const apiDock = document.createElement('div');
  apiDock.id = 'apiDock';
  apiDock.innerHTML = '<button id="apiConnect" class="btn soft small">⛓ Kết nối API</button><span id="apiState">Chưa kết nối</span><button id="apiPasskey" class="btn secondary small" style="display:none">⌑ Đăng ký passkey</button><button id="apiLogout" class="btn secondary small" style="display:none">Đăng xuất</button>';
  document.body.append(apiDock);
  const css = document.createElement('style');
  css.textContent = '#apiDock{position:fixed;z-index:4;right:18px;bottom:18px;display:flex;align-items:center;gap:8px;background:#fff;padding:9px 11px;border-radius:13px;border:1px solid #e8eeeb;box-shadow:0 10px 30px #193d3518}#apiState{font-size:11px;color:#78858b}.apiField{width:100%;padding:10px;margin-top:5px;border:1px solid #e8eeeb;border-radius:9px;font:inherit}.apiHint{background:#f3f7f5;padding:10px;border-radius:9px;font-size:11px;color:#5e706b;margin-top:10px}@media(max-width:600px){#apiDock{right:8px;bottom:72px;gap:5px;padding:7px}#apiState{display:none}#apiDock .btn{padding:7px 9px;font-size:10px}}.realQr{display:block;width:210px;height:210px;margin:18px auto;border:9px solid white;outline:1px solid #e8eeeb;border-radius:8px}';
  document.head.append(css);

  let connected = false;
  let tokenQr = '';
  let selectedRecordIds = [];
  let selectedDocumentIds = [];
  let viewWatcher = null;

  const stopViewWatcher = () => {
    if (viewWatcher) {
      clearInterval(viewWatcher);
      viewWatcher = null;
    }
  };

  const stateLabel = () => {
    document.getElementById('apiState').textContent = connected ? 'Backend: đã đăng nhập' : 'Chưa kết nối';
    document.getElementById('apiConnect').textContent = connected ? '✓ API trực tiếp' : '⛓ Kết nối API';
    document.getElementById('apiPasskey').style.display = connected ? '' : 'none';
    document.getElementById('apiLogout').style.display = connected ? '' : 'none';
    const wrap = document.getElementById('specificShareWrap');
    if (wrap) wrap.style.display = connected ? 'block' : 'none';
  };

  function formatRemaining(iso) {
    if (!iso) return '';
    const secs = Math.floor((Date.parse(iso) - Date.now()) / 1000);
    if (secs <= 0) return 'Đã hết hạn';
    const h = Math.floor(secs / 3600);
    const m = Math.floor((secs % 3600) / 60);
    const s = secs % 60;
    return h > 0 ? `còn ${h}g ${String(m).padStart(2, '0')}p` : `còn ${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  }

  function formatShortTime(iso) {
    if (!iso) return '';
    return new Date(iso).toLocaleTimeString('vi-VN', { hour: '2-digit', minute: '2-digit' }) + ' ' +
      new Date(iso).toLocaleDateString('vi-VN');
  }

  function loginBox() {
    showModal('<div class="eyebrow">SPRING BOOT · TÀI KHOẢN ĐÃ XÁC MINH</div><h2>Đăng nhập MediPass</h2><p>Dùng email đã xác minh và mật khẩu tài khoản của bạn. Tạo tài khoản mới và xác minh OTP trong ứng dụng Android.</p><input id="apiEmail" class="apiField" autocomplete="username" placeholder="Email"><input id="apiPassword" type="password" class="apiField" autocomplete="current-password" placeholder="Mật khẩu"><div class="apiHint">Tài khoản bác sĩ chỉ đăng nhập sau khi quản trị viên duyệt giấy phép hành nghề.</div><div class="modalfoot"><button class="btn secondary" onclick="closeModal()">Đóng</button><button class="btn" id="apiLoginSubmit">Đăng nhập</button><button class="btn soft" id="apiPasskeyLogin">⌑ Dùng passkey</button></div>');
    document.getElementById('apiLoginSubmit').onclick = async () => {
      try {
        const [email, password] = [document.getElementById('apiEmail').value, document.getElementById('apiPassword').value];
        const r = await post('/api/auth/login', new URLSearchParams({ username: email, password }));
        if (!r.ok) throw Error((await r.json()).error || 'Đăng nhập thất bại');
        connected = true;
        closeModal();
        await loadBackend();
        stateLabel();
        toast('Đã kết nối backend Spring Boot');
      } catch (e) {
        toast(e.message);
      }
    };
    document.getElementById('apiPasskeyLogin').onclick = passkeyLogin;
  }

  async function loadBackend() {
    const me = await getJson('/api/auth/me');
    document.getElementById('apiState').textContent = `${me.email} · API`;
    const activeRole = me.roles.includes('ROLE_ADMIN') ? 'admin' : me.roles.includes('ROLE_DOCTOR') ? 'doctor' : 'patient';
    document.getElementById('role').value = activeRole;
    if (!document.getElementById('modalback').classList.contains('open')) {
      const currentVisible = [...document.querySelectorAll('.page')].find(p => p.classList.contains('show'))?.id;
      if (!currentVisible || (activeRole === 'doctor' && currentVisible === 'home')) {
        go(activeRole === 'patient' ? 'home' : activeRole);
      }
    }

    if (me.roles.includes('ROLE_PATIENT')) {
      const rows = await getJson('/api/records');
      state.records = rows.map(r => ({
        id: r.id,
        title: r.title,
        type: r.type,
        date: r.date,
        place: r.place,
        icon: r.type === 'Đơn thuốc' ? '＋' : r.type === 'Xét nghiệm' ? '⚗' : '♡'
      }));
      const ss = await getJson('/api/shares');
      state.shares = ss.map(s => {
        const docLabel = s.doctorName || s.doctor || (s.status === 'PENDING_APPROVAL' ? 'BS. đang chờ duyệt' : 'QR chưa quét');
        const parts = [];
        if (s.status === 'ACTIVE') parts.push(formatRemaining(s.expiresAt));
        if (s.maxViews) parts.push(`lượt ${s.viewCount || 0}/${s.maxViews}`);
        if (s.lookbackMonths) parts.push(`${s.lookbackMonths} tháng`);
        if (s.selectedCount > 0) parts.push(`${s.selectedCount} mục`);
        return {
          id: s.id,
          who: docLabel,
          scope: s.scopes.join(', '),
          ends: Date.parse(s.expiresAt),
          status: s.status || (s.revoked ? 'REVOKED' : 'ACTIVE'),
          requested: s.requested,
          approved: s.approved,
          revoked: s.revoked,
          code: s.verificationCode || '',
          reason: s.decisionReason || '',
          meta: parts.join(' · '),
          accessNote: s.lastAccessedAt ? `${docLabel} đã xem (${s.accessedItemCount || 0} mục) lúc ${formatShortTime(s.lastAccessedAt)}` : '',
          extMins: s.extensionRequestedMinutes || null
        };
      });
      const events = await getJson('/api/activity');
      state.access = events.map(e => ({
        who: e.actor,
        place: e.device || 'MediPass',
        what: `${e.action} · ${e.resource}`,
        when: new Date(e.at).toLocaleString('vi-VN')
      })).reverse();
    }

    if (me.roles.includes('ROLE_DOCTOR')) {
      const ss = await getJson('/api/shares/doctor?includeHistory=true');
      state.shares = ss.map(s => ({
        id: s.id,
        owner: s.owner,
        who: s.owner,
        scope: s.scopes.join(', '),
        ends: Date.parse(s.expiresAt),
        status: s.status || 'ACTIVE',
        approved: s.approved,
        code: s.verificationCode || '',
        reason: s.decisionReason || '',
        extMins: s.extensionRequestedMinutes || null,
        meta: s.status === 'ACTIVE' ? formatRemaining(s.expiresAt) : ''
      }));
    }

    if (me.roles.includes('ROLE_ADMIN')) {
      const result = await getJson('/api/admin/audit');
      if (!result.valid) toast('Cảnh báo: chuỗi HMAC bị đứt tại dòng ' + result.brokenAt);
    }

    renderAll();

    if (me.roles.includes('ROLE_PATIENT')) {
      document.querySelectorAll('#shareList .item').forEach((row, i) => {
        const s = state.shares[i];
        if (!s) return;
        const wrap = document.createElement('div');
        wrap.className = 'actions';
        if (s.status === 'PENDING_APPROVAL') {
          wrap.innerHTML = `<button class="btn small" onclick="mediPassApprove('${escHtml(s.id)}',true)">Duyệt</button><button class="btn danger small" onclick="mediPassApprove('${escHtml(s.id)}',false)">Từ chối</button>`;
        } else if ((s.status === 'AWAITING_SCAN' || s.status === 'EXPIRED') && !s.requested && !s.approved && !s.revoked) {
          wrap.innerHTML = `<button class="btn soft small" onclick="mediPassRegenQr('${escHtml(s.id)}')">Tạo lại mã</button>`;
        }
        if (s.status === 'ACTIVE' && s.extMins) {
          wrap.insertAdjacentHTML('beforeend', `<button class="btn soft small" onclick="mediPassExtension('${escHtml(s.id)}',true)">Duyệt +${s.extMins}p</button><button class="btn secondary small" onclick="mediPassExtension('${escHtml(s.id)}',false)">Từ chối GH</button>`);
        }
        if (wrap.children.length) row.append(wrap);
      });
    }

    if (me.roles.includes('ROLE_DOCTOR')) {
      const box = document.getElementById('doctorSessions');
      box.innerHTML = state.shares.map(s => {
        const stLabel = s.status === 'ACTIVE' ? `Đang hiệu lực · ${s.meta}` :
          s.status === 'PENDING_APPROVAL' ? `Chờ duyệt · Mã đối chiếu: ${s.code}` :
            s.status === 'REVOKED' ? `Đã thu hồi${s.reason ? ' (' + s.reason + ')' : ''}` :
              s.status === 'DENIED' ? `Đã từ chối${s.reason ? ' (' + s.reason + ')' : ''}` : 'Hết hạn';
        return `<div class="item" style="margin-bottom:9px"><div class="avatar">MA</div><div class="itembody"><strong>${escHtml(s.owner)}</strong><small>${escHtml(s.scope)} · ${escHtml(stLabel)}</small></div><div class="actions">${s.status === 'ACTIVE' ? `<button class="btn soft small" onclick="viewShared('${escHtml(s.id)}')">Mở hồ sơ</button>${s.extMins ? `<span class="badge">Chờ +${s.extMins}p</span>` : `<button class="btn secondary small" onclick="mediPassReqExt('${escHtml(s.id)}',15)">+15p</button>`}` : `<span class="badge">${escHtml(s.status)}</span>`}</div></div>`;
      }).join('') || '<div class="empty">Chưa có phiên chia sẻ nào.</div>';

      if (pendingShareToken) {
        const tok = pendingShareToken;
        pendingShareToken = '';
        go('doctor');
        await window.mediPassScanWithToken(tok);
      }
    }
  }

  document.getElementById('apiConnect').onclick = async () => {
    try {
      const me = await getJson('/api/auth/me');
      connected = true;
      await loadBackend();
      stateLabel();
      toast('Đã kết nối với ' + me.email);
    } catch {
      loginBox();
    }
  };
  document.getElementById('apiLogout').onclick = async () => {
    try {
      await post('/api/auth/logout', new URLSearchParams());
      connected = false;
      stateLabel();
      toast('Đã đăng xuất backend');
    } catch (e) {
      toast(e.message);
    }
  };
  document.getElementById('apiPasskey').onclick = async () => {
    try {
      const r = await post('/webauthn/register/options', {});
      if (!r.ok) throw Error('Backend chưa cấp tùy chọn WebAuthn');
      const opts = await r.json();
      opts.challenge = b64decode(opts.challenge);
      opts.user.id = b64decode(opts.user.id);
      opts.excludeCredentials = (opts.excludeCredentials || []).map(c => ({ ...c, id: b64decode(c.id) }));
      const cred = await navigator.credentials.create({ publicKey: opts });
      const payload = {
        publicKey: {
          credential: {
            id: cred.id, rawId: b64encode(cred.rawId), type: cred.type,
            response: {
              attestationObject: b64encode(cred.response.attestationObject),
              clientDataJSON: b64encode(cred.response.clientDataJSON),
              transports: cred.response.getTransports?.() || []
            },
            clientExtensionResults: cred.getClientExtensionResults(),
            authenticatorAttachment: cred.authenticatorAttachment
          },
          label: 'MediPass device'
        }
      };
      const saved = await post('/webauthn/register', payload);
      if (!saved.ok) throw Error('Không lưu được passkey');
      toast('Đã đăng ký passkey cho thiết bị');
    } catch (e) {
      toast(e.message || 'Thiết bị hoặc trình duyệt chưa hỗ trợ passkey');
    }
  };

  async function passkeyLogin() {
    try {
      const r = await post('/webauthn/authenticate/options', {});
      if (!r.ok) throw Error('Chưa có passkey, đăng nhập mật khẩu trước để đăng ký.');
      const opts = await r.json();
      opts.challenge = b64decode(opts.challenge);
      opts.allowCredentials = (opts.allowCredentials || []).map(c => ({ ...c, id: b64decode(c.id) }));
      const cred = await navigator.credentials.get({ publicKey: opts });
      const payload = {
        id: cred.id, rawId: b64encode(cred.rawId), type: cred.type,
        response: {
          authenticatorData: b64encode(cred.response.authenticatorData),
          clientDataJSON: b64encode(cred.response.clientDataJSON),
          signature: b64encode(cred.response.signature),
          userHandle: cred.response.userHandle ? b64encode(cred.response.userHandle) : null
        },
        clientExtensionResults: cred.getClientExtensionResults(),
        authenticatorAttachment: cred.authenticatorAttachment
      };
      const done = await post('/login/webauthn', payload);
      if (!done.ok) throw Error('Passkey chưa được xác minh');
      connected = true;
      closeModal();
      await loadBackend();
      stateLabel();
      toast('Đã xác thực bằng passkey');
    } catch (e) {
      toast(e.message || 'Xác thực passkey thất bại');
    }
  }

  async function syncPost(path, body) {
    const r = await post(path, body);
    if (!r.ok) {
      const txt = await r.text();
      let msg = txt;
      try { msg = JSON.parse(txt).message || JSON.parse(txt).error || txt; } catch { }
      throw Error(msg || 'API error ' + r.status);
    }
    return r.json();
  }

  async function stepUp() {
    if (!connected) return;
    const r = await post('/webauthn/authenticate/options', {});
    if (!r.ok) throw Error('Đăng ký passkey trước khi xác nhận thao tác nhạy cảm.');
    const opts = await r.json();
    opts.challenge = b64decode(opts.challenge);
    opts.allowCredentials = (opts.allowCredentials || []).map(c => ({ ...c, id: b64decode(c.id) }));
    opts.userVerification = 'required';
    const cred = await navigator.credentials.get({ publicKey: opts });
    const body = {
      id: cred.id, rawId: b64encode(cred.rawId), type: cred.type,
      response: {
        authenticatorData: b64encode(cred.response.authenticatorData),
        clientDataJSON: b64encode(cred.response.clientDataJSON),
        signature: b64encode(cred.response.signature),
        userHandle: cred.response.userHandle ? b64encode(cred.response.userHandle) : null
      },
      clientExtensionResults: cred.getClientExtensionResults(),
      authenticatorAttachment: cred.authenticatorAttachment
    };
    const done = await post('/login/webauthn', body);
    if (!done.ok) throw Error('Không xác minh được passkey');
  }

  function showBackendQrModal(s, selectedLabel) {
    tokenQr = s.token;
    const ttlSecs = Math.max(1, Math.floor((Date.parse(s.qrExpiresAt) - Date.now()) / 1000));
    showModal(`<div style="text-align:center"><div class="eyebrow">MÃ CHIA SẺ DÙNG MỘT LẦN</div><h2>QR đã được tạo ở backend</h2><p>Token thô chỉ trả về một lần; backend chỉ lưu SHA-256.</p><div id="qrVisual"><img class="realQr" src="${s.qrDataUrl}" alt="Mã QR chia sẻ hồ sơ"></div><div class="timer" id="qrclock">05:00</div><div class="apiHint" style="word-break:break-all">Liên kết hoặc token cho phiên bác sĩ:<br><b>${escHtml(s.shareUrl || tokenQr)}</b></div><p style="font-size:11px">Hạn QR ${s.qrTtlMinutes || 5} phút · phạm vi ${escHtml(selectedLabel)}</p><div class="modalfoot" style="justify-content:center"><button class="btn secondary" onclick="closeModal()">Đóng</button><button class="btn soft" id="qrRegenBtn" style="display:none" onclick="mediPassRegenQr('${escHtml(s.id)}')">Tạo lại mã</button><button class="btn" onclick="navigator.clipboard.writeText('${escHtml(tokenQr)}').then(()=>toast('Đã sao chép token QR'))">Sao chép token</button></div></div>`);
    startQrCountdown(ttlSecs);
  }

  window.pickWebSpecificRecords = async () => {
    if (!connected) return;
    try {
      const chosenScopes = [...document.querySelectorAll('#sharechecks input:checked')].map(x => x.nextElementSibling.textContent);
      if (!chosenScopes.length) return toast('Chọn phạm vi hồ sơ trước.');
      const [recs, docs] = await Promise.all([getJson('/api/records'), getJson('/api/documents')]);
      const matchRecs = recs.filter(r => chosenScopes.includes(r.type));
      const matchDocs = docs.filter(d => chosenScopes.includes(d.type));
      const recChecks = matchRecs.map(r => `<label class="check"><input type="checkbox" data-kind="rec" value="${escHtml(r.id)}" ${selectedRecordIds.includes(r.id) ? 'checked' : ''}><span>[Hồ sơ] ${escHtml(r.title)} (${escHtml(r.type)})</span></label>`).join('');
      const docChecks = matchDocs.map(d => `<label class="check"><input type="checkbox" data-kind="doc" value="${escHtml(d.id)}" ${selectedDocumentIds.includes(d.id) ? 'checked' : ''}><span>[Tài liệu] ${escHtml(d.title)} (${escHtml(d.type)})</span></label>`).join('');
      showModal(`<div class="eyebrow">CHỌN BẢN GHI CỤ THỂ</div><h2>Chọn tối đa 50 mục</h2><p>Để trống tất cả nếu muốn chia sẻ toàn bộ theo phạm vi đã chọn.</p><div id="webPickList" style="max-height:280px;overflow:auto;display:grid;gap:7px">${recChecks}${docChecks || ''}</div>${(!recChecks && !docChecks) ? '<p>Không có bản ghi phù hợp phạm vi.</p>' : ''}<div class="modalfoot"><button class="btn secondary" onclick="selectedRecordIds=[];selectedDocumentIds=[];document.getElementById(\'specificShareCount\').textContent=\'Toàn bộ theo phạm vi\';closeModal()">Bỏ chọn</button><button class="btn" id="saveWebPick">Xong</button></div>`);
      document.getElementById('saveWebPick').onclick = () => {
        const checked = [...document.querySelectorAll('#webPickList input:checked')];
        if (checked.length > 50) return toast('Chỉ được chọn tối đa 50 bản ghi.');
        selectedRecordIds = checked.filter(x => x.dataset.kind === 'rec').map(x => x.value);
        selectedDocumentIds = checked.filter(x => x.dataset.kind === 'doc').map(x => x.value);
        const total = selectedRecordIds.length + selectedDocumentIds.length;
        document.getElementById('specificShareCount').textContent = total ? `Đã chọn ${total} mục cụ thể` : 'Toàn bộ theo phạm vi';
        closeModal();
      };
    } catch (e) {
      toast(e.message);
    }
  };

  const oldAdd = window.saveRecord;
  window.saveRecord = async () => {
    if (!connected) return oldAdd();
    try {
      const title = document.getElementById('newtitle').value.trim();
      const type = document.getElementById('newtype').value;
      if (!title) return toast('Nhập tên hồ sơ');
      await syncPost('/api/records', { title, type, date: new Date().toLocaleDateString('vi-VN'), place: 'Hồ sơ cá nhân' });
      await loadBackend();
      closeModal();
      toast('Đã lưu hồ sơ đã mã hóa ở backend');
    } catch (e) {
      toast(e.message);
    }
  };

  const oldMakeQR = window.makeQR;
  window.makeQR = async (mins, selected) => {
    if (!connected) return oldMakeQR(mins, selected);
    try {
      await stepUp();
      const allowDoctorNotes = document.getElementById('permission')?.value === 'true';
      const qrTtlMinutes = +document.getElementById('qrTtl')?.value || 5;
      const maxViewsRaw = document.getElementById('maxViews')?.value;
      const lookbackRaw = document.getElementById('lookback')?.value;
      const s = await syncPost('/api/shares', {
        scopes: selected,
        durationMinutes: mins,
        allowDoctorNotes,
        qrTtlMinutes,
        maxViews: maxViewsRaw ? +maxViewsRaw : null,
        lookbackMonths: lookbackRaw ? +lookbackRaw : null,
        selectedRecordIds: selectedRecordIds.length ? selectedRecordIds : null,
        selectedDocumentIds: selectedDocumentIds.length ? selectedDocumentIds : null
      });
      await loadBackend();
      showBackendQrModal(s, selected.join(', '));
    } catch (e) {
      toast(e.message);
    }
  };

  window.mediPassRegenQr = async id => {
    try {
      await stepUp();
      const s = await syncPost(`/api/shares/${id}/regenerate-qr`, {});
      await loadBackend();
      showBackendQrModal(s, (s.scopes || []).join(', '));
      toast('Đã tạo mã QR mới');
    } catch (e) {
      toast(e.message);
    }
  };

  window.mediPassScanWithToken = async token => {
    try {
      await stepUp();
      const result = await syncPost('/api/shares/scan', { token });
      showModal(`<div class="eyebrow">YÊU CẦU ĐÃ GỬI</div><h2>Đang chờ bệnh nhân xác nhận</h2><p>Phiên <b>${escHtml(result.id)}</b> đã gắn với tài khoản bác sĩ. Yêu cầu tự hết hạn sau 10 phút.</p><div class="apiHint" style="text-align:center;font-size:15px">Mã đối chiếu với bệnh nhân: <b>${escHtml(result.verificationCode)}</b></div><div class="modalfoot"><button class="btn" onclick="closeModal()">Đã hiểu</button></div>`);
      await loadBackend();
      toast('Yêu cầu quét QR đã chuyển đến bệnh nhân');
    } catch (e) {
      toast(e.message);
    }
  };

  window.mediPassApprove = async (id, allow) => {
    try {
      if (allow) {
        await stepUp();
        await syncPost(`/api/shares/${id}/approve`, {});
      } else {
        const reason = prompt('Lý do từ chối (không bắt buộc):') || '';
        await syncPost(`/api/shares/${id}/deny`, reason.trim() ? { reason: reason.trim() } : {});
      }
      await loadBackend();
      toast(allow ? 'Đã duyệt phiên chia sẻ' : 'Đã từ chối yêu cầu xem');
    } catch (e) {
      toast(e.message);
    }
  };

  window.mediPassReqExt = async (id, minutes) => {
    try {
      await syncPost(`/api/shares/${id}/extension-request`, { minutes });
      await loadBackend();
      toast(`Đã gửi yêu cầu gia hạn +${minutes} phút`);
    } catch (e) {
      toast(e.message);
    }
  };

  window.mediPassExtension = async (id, allow) => {
    try {
      await syncPost(`/api/shares/${id}/extension/${allow ? 'approve' : 'deny'}`, {});
      await loadBackend();
      toast(allow ? 'Đã duyệt gia hạn phiên' : 'Đã từ chối gia hạn');
    } catch (e) {
      toast(e.message);
    }
  };

  const oldScan = window.scanQR;
  window.scanQR = () => {
    if (!connected) return oldScan();
    showModal('<div class="eyebrow">CỔNG BÁC SĨ</div><h2>Nhập token hoặc liên kết QR</h2><p>Trong bản web demo, dán token hoặc URL /s#... từ màn hình bệnh nhân. App Android dùng camera quét QR.</p><input id="scanToken" class="apiField" placeholder="Dán token hoặc liên kết QR"><div class="modalfoot"><button class="btn secondary" onclick="closeModal()">Hủy</button><button class="btn" onclick="mediPassScanWithToken(document.getElementById(\'scanToken\').value)">Gửi yêu cầu xác nhận</button></div>');
  };

  const oldRevoke = window.revoke;
  window.revoke = async id => {
    if (!connected) return oldRevoke(id);
    try {
      await stepUp();
      const reason = prompt('Lý do thu hồi (không bắt buộc):') || '';
      await syncPost(`/api/shares/${id}/revoke`, reason.trim() ? { reason: reason.trim() } : {});
      await loadBackend();
      toast('Backend đã thu hồi quyền');
    } catch (e) {
      toast(e.message);
    }
  };

  const oldRevokeAll = window.revokeAllShares;
  window.revokeAllShares = async () => {
    if (!connected) return oldRevokeAll();
    try {
      await stepUp();
      const res = await syncPost('/api/shares/revoke-all', {});
      await loadBackend();
      toast(`Đã thu hồi ${res.revokedCount || 0} phiên chia sẻ`);
    } catch (e) {
      toast(e.message);
    }
  };

  const oldCloseModal = window.closeModal;
  window.closeModal = () => {
    stopViewWatcher();
    oldCloseModal();
  };

  const oldView = window.viewShared;
  window.viewShared = async id => {
    if (!connected) return oldView(id);
    try {
      const bundle = await getJson(`/api/shares/${id}/bundle`);
      const rows = bundle.records || [];
      const docs = bundle.documents || [];
      const prof = bundle.profile;
      const profHtml = prof ? `<div class="apiHint"><b>Hồ sơ tóm tắt:</b> Nhóm máu ${escHtml(prof.bloodType)} · Dị ứng: ${escHtml(prof.allergies)} · Bệnh nền: ${escHtml(prof.chronicConditions)}</div>` : '';
      const docsHtml = docs.map(d => `<div class="record"><div class="recicon">▤</div><div><strong>${escHtml(d.title)}</strong><small>Tài liệu · ${escHtml(d.type)} · ${escHtml(d.visitDate || '')}</small></div></div>`).join('');
      const rowsHtml = rows.map(r => `<div class="record"><div class="recicon">▤</div><div><strong>${escHtml(r.title)}</strong><small>${escHtml(r.type)} · ${escHtml(r.date || '')}</small></div></div>`).join('');
      showModal(`<div class="eyebrow">ĐỌC HỒ SƠ ĐƯỢC CẤP QUYỀN</div><h2>Hồ sơ của ${escHtml(bundle.share.owner)}</h2><p id="sharedRemainLabel">Thời gian còn lại: ${escHtml(formatRemaining(bundle.share.expiresAt))}</p>${profHtml}${rowsHtml}${docsHtml}${(!rowsHtml && !docsHtml && !profHtml) ? '<p>Không có hồ sơ thuộc phạm vi được cấp.</p>' : ''}<div class="modalfoot"><button class="btn secondary" onclick="closeModal()">Đóng</button></div>`);
      stopViewWatcher();
      viewWatcher = setInterval(async () => {
        try {
          const st = await getJson(`/api/shares/${id}/status`);
          const lbl = document.getElementById('sharedRemainLabel');
          if (st.status !== 'ACTIVE') {
            closeModal();
            toast(st.status === 'REVOKED' ? 'Bệnh nhân đã thu hồi quyền truy cập!' : 'Phiên chia sẻ đã hết hạn.');
            await loadBackend();
          } else if (lbl) {
            lbl.textContent = `Thời gian còn lại: ${formatRemaining(st.expiresAt)}`;
          }
        } catch { }
      }, 5000);
    } catch (e) {
      toast(e.message);
    }
  };

  stateLabel();
  if (pendingShareToken) {
    (async () => {
      try {
        await getJson('/api/auth/me');
        connected = true;
        await loadBackend();
        stateLabel();
      } catch {
        loginBox();
      }
    })();
  }
  setInterval(() => { if (connected) loadBackend().catch(() => { }); }, 7000);
})();
