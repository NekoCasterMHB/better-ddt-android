(function () {
  'use strict';

  var cfg = window.__DDT_CFG || {};
  var DEBUG = false;
  var LOG_KEY = '__ddt_logs';

  function log(msg) {
    if (!DEBUG) return;
    try {
      var arr = window[LOG_KEY] || (window[LOG_KEY] = []);
      arr.push(String(msg));
      if (arr.length > 300) arr.shift();
      console.log('[DDT] ' + msg);
    } catch (e) {}
  }

  // ---- 输入法防打扰 ----
  // 进入新场景时 SWF 会把焦点设到聊天输入框，Ruffle 随之 focus 影子里隐藏的
  // <input id="virtual-keyboard">，Android WebView 一看到可编辑元素获得焦点就弹输入法，
  // 挡住画面。这里把「聚焦」限制为用户刚有触摸/点击时才允许：
  //   - 场景切换 / autofocus / 页面脚本自动 focus → 拒绝，系统不弹输入法
  //   - 用户真的去点聊天框 → Ruffle core 的 set_by_mouse 会重新 open_virtual_keyboard，
  //     此刻存在最近手势，聚焦被放行，照常弹出输入法可以打字
  // cfg.blockAutoKeyboard=false 可整体关闭该保护。
  //
  // 语音输入模式下由原生层设置 window.__ddtBlockIme=true：连「点聊天框」也不再聚焦
  // 隐藏输入框，键盘完全不弹；Flash 内部的输入框焦点不受影响，识别文字仍可注入。
  var GESTURE_WINDOW_MS = 1200;
  var lastGestureAt = 0;

  function isEditable(el) {
    if (!el || el.nodeType !== 1) return false;
    var tag = el.tagName;
    if (tag === 'TEXTAREA') return true;
    if (tag === 'INPUT') {
      var type = String(el.getAttribute('type') || 'text').toLowerCase();
      return type === 'text' || type === 'search' || type === 'password' ||
        type === 'email' || type === 'number' || type === 'tel' || type === 'url';
    }
    return el.isContentEditable === true;
  }

  function gesturesAllowed() {
    return Date.now() - lastGestureAt <= GESTURE_WINDOW_MS;
  }

  /** 原生层通过 evaluateJavascript 设置的强制屏蔽开关（语音输入模式） */
  function imeBlocked() {
    return window.__ddtBlockIme === true;
  }

  function installImeGuard() {
    if (cfg.blockAutoKeyboard === false) return;

    ['pointerdown', 'touchstart', 'mousedown', 'keydown'].forEach(function (name) {
      window.addEventListener(name, function () { lastGestureAt = Date.now(); }, true);
    });

    // 主防线：拦在 focus() 上 —— 元素拿不到焦点，WebView 就不会建输入连接
    var rawFocus = HTMLElement.prototype.focus;
    HTMLElement.prototype.focus = function () {
      try {
        if (isEditable(this) && (imeBlocked() || !gesturesAllowed())) {
          log('ime-guard: block focus <' + this.tagName.toLowerCase() + '>');
          return;
        }
      } catch (e) {}
      return rawFocus.apply(this, arguments);
    };

    // 兜底：autofocus 这类原生聚焦不经过 focus()；focusin 里发现是自动聚焦
    // 就直接 blur（shadow DOM 的事件要用 composedPath 取真实目标）。
    document.addEventListener('focusin', function (e) {
      try {
        var t = e.composedPath ? e.composedPath()[0] : e.target;
        if (isEditable(t) && (imeBlocked() || !gesturesAllowed())) {
          log('ime-guard: blur auto-focused <' + t.tagName.toLowerCase() + '>');
          t.blur();
        }
      } catch (err) {}
    }, true);
  }

  function stripAutofocus() {
    var list = document.querySelectorAll('[autofocus]');
    for (var i = 0; i < list.length; i++) {
      try { list[i].removeAttribute('autofocus'); } catch (e) {}
    }
  }

  // 脚本在 <head> 里、页面脚本之前执行，所以立刻装钩子（不能等 DOMContentLoaded）
  installImeGuard();

  // 原生后台低频 tick：非当前标签不跑 rAF，由 Java 每 100ms 调用一次保持游戏同步
  window.__ddtBgTick = function (ts) {
    try {
      var p = document.querySelector('ruffle-player');
      if (!p) return 'no-player';
      if (typeof p.ddtTickForBackground === 'function') {
        p.ddtTickForBackground(ts || performance.now());
        return 'ok';
      }
      var inst = p && p.instance;
      if (!inst || !inst.tick_for_background) return 'no-player';
      inst.tick_for_background(ts || performance.now());
      return 'ok';
    } catch (e) {
      return 'err ' + e;
    }
  };

  // ---- 渲染预算（参考 DDTMobile 的 render-budget 做法）----
  // Ruffle 用 WebView 的 devicePixelRatio 决定 canvas 后备缓冲尺寸。
  // 我们的 canvas CSS 固定 1000x600、再被外层 transform 放大到约 1800x1080，
  // WebView dpr 却可能是 2.75~3，等于在 4.5MP 上渲染再缩小，纯浪费。
  // 这里钳制到「显示尺寸对应的 dpr」（不超过 2 / 不超过像素预算）。
  (function () {
    var MAX_DPR = 2;
    var MAX_PIXELS = 1500000;
    function budgetDpr(value) {
      if (!Number.isFinite(value) || value <= 0) return value;
      var nativeDpr = value;
      var cssW = 1000, cssH = 600;
      var scale = 1;
      var stage = document.getElementById('ddt-stage');
      if (stage) {
        var r = stage.getBoundingClientRect();
        if (r.width > 0) scale = r.width / cssW;
      }
      // 目标：canvas 后备缓冲 ≈ 屏幕上的物理像素（scale * dpr），不做超采样
      var displayDpr = scale * nativeDpr;
      var cap = Math.sqrt(MAX_PIXELS / (cssW * cssH));
      return Math.min(nativeDpr, MAX_DPR, cap, displayDpr > 0 ? displayDpr : MAX_DPR);
    }
    function wrapImports(imports) {
      if (!imports || typeof imports !== 'object') return imports;
      var result = imports;
      for (var module in imports) {
        var values = imports[module];
        if (!values || typeof values !== 'object') continue;
        var copy = values;
        for (var name in values) {
          var original = values[name];
          if (!/^__wbg_devicePixelRatio_[a-z0-9]+$/.test(name)) continue;
          if (typeof original !== 'function') continue;
          if (result === imports) result = Object.assign({}, imports);
          if (copy === values) copy = Object.assign({}, values);
          copy[name] = (function (fn) {
            return function () {
              return budgetDpr(Reflect.apply(fn, this, arguments));
            };
          })(original);
          result[module] = copy;
        }
      }
      return result;
    }
    if (typeof WebAssembly === 'undefined') return;
    ['instantiate', 'instantiateStreaming'].forEach(function (key) {
      var original = WebAssembly[key];
      if (typeof original !== 'function') return;
      WebAssembly[key] = function () {
        var args = arguments;
        if (args[1]) args[1] = wrapImports(args[1]);
        return Reflect.apply(original, this, args);
      };
    });
  })();

  // 音频生命周期：非当前标签挂起 AudioContext，省掉无谓的混音/解码
  window.__ddtAudioSet = function (on) {
    try {
      var p = document.querySelector('ruffle-player');
      if (p && typeof p.ddtAudioSet === 'function') {
        return p.ddtAudioSet(!!on) ? 'ok' : 'no-audio';
      }
      var inst = p && p.instance;
      var ctx = inst && inst.audio_context && inst.audio_context();
      if (!ctx) return 'no-audio';
      if (on) ctx.resume(); else ctx.suspend();
      return 'ok';
    } catch (e) {
      return 'err ' + e;
    }
  };

  // ---- 上下滑动 = 鼠标滚轮（战斗界面以外）----
  // 拦截手势后向 Ruffle canvas 派发 WheelEvent；轻点仍合成一次点击。
  function ddtCanvas() {
    var p = document.querySelector('ruffle-player');
    return p && p.shadowRoot && p.shadowRoot.querySelector('canvas');
  }
  function ddtFireWheel(deltaY) {
    var cv = ddtCanvas();
    if (!cv) return;
    try {
      cv.dispatchEvent(new WheelEvent('wheel', {
        deltaY: deltaY, deltaMode: 0, bubbles: true, cancelable: true, composed: true
      }));
      window.__ddtWheelCount = (window.__ddtWheelCount || 0) + 1;
      if (window.__ddtWheelCount <= 30) console.log('[DDT] wheel dy=' + deltaY);
    } catch (e) {}
  }
  // Ruffle 是否已启动并开始播放（供原生 loading 遮罩与 holder 显隐判断）
  window.__ddtRuffleReady = function () {
    try {
      var p = document.querySelector('ruffle-player');
      if (!p) return false;
      if (p.isPlaying === true) return true;
      var inst = p.instance;
      if (inst && inst.is_playing && inst.is_playing()) return true;
    } catch (e) {}
    return false;
  };

  function installWheelGesture() {
    var pointerId = null, startX = 0, startY = 0, lastY = 0;
    var wheelMode = false, longTimer = null;

    function clearTimer() {
      if (longTimer !== null) {
        clearTimeout(longTimer);
        longTimer = null;
      }
    }
    function reset() {
      clearTimer();
      pointerId = null;
      wheelMode = false;
      window.__ddtWheelMode = false;
    }

    window.addEventListener('pointerdown', function (e) {
      if (window.__ddtBattleMode) return;
      if (e.isPrimary === false) return;
      pointerId = e.pointerId;
      startX = e.clientX; startY = e.clientY; lastY = e.clientY;
      wheelMode = false;
      clearTimer();
      // 长按 1 秒进入滚轮模式（期间移动则视为普通拖拽，取消长按）
      longTimer = setTimeout(function () {
        if (pointerId === null) return;
        wheelMode = true;
        window.__ddtWheelMode = true;
        if (navigator.vibrate) { try { navigator.vibrate(20); } catch (err) {} }
        console.log('[DDT] wheel mode on');
      }, 1000);
    }, { capture: true, passive: true });

    window.addEventListener('pointermove', function (e) {
      if (pointerId === null || e.pointerId !== pointerId) return;
      if (!wheelMode) {
        // 长按未完成就移动：取消长按，完全交还给游戏
        if (Math.abs(e.clientX - startX) > 10 || Math.abs(e.clientY - startY) > 10) clearTimer();
        return;
      }
      e.preventDefault();
      e.stopPropagation();
      var moved = e.clientY - lastY;
      if (Math.abs(moved) >= 24) {
        // 长按后：下滑 → 滚轮向上（deltaY 为负），上滑 → 滚轮向下
        ddtFireWheel(-moved);
        lastY = e.clientY;
      }
    }, { capture: true, passive: false });

    window.addEventListener('pointerup', function (e) {
      if (pointerId !== null && e.pointerId !== pointerId) return;
      reset();
    }, { capture: true, passive: true });
    window.addEventListener('pointercancel', function (e) {
      if (pointerId !== null && e.pointerId !== pointerId) return;
      reset();
    }, true);
  }
  installWheelGesture();

  // 聊天输入框是否已聚焦（Flash edit text 焦点，由 Ruffle 暴露）
  window.__ddtChatInputActive = function () {
    try {
      var p = document.querySelector('ruffle-player');
      if (!p) return false;
      if (typeof p.ddtEditFocus === 'boolean') return p.ddtEditFocus;
      var inst = p.instance;
      if (inst && inst.has_edit_focus) return !!inst.has_edit_focus();
    } catch (e) {}
    return false;
  };

  // 调试：报告 canvas 后备缓冲尺寸 / dpr / 渲染器
  window.__ddtRenderInfo = function () {
    try {
      var p = document.querySelector('ruffle-player');
      var list = [];
      var root = p && p.shadowRoot;
      if (root && root.querySelectorAll) {
        var cs = root.querySelectorAll('canvas');
        for (var i = 0; i < cs.length; i++) {
          list.push({
            w: cs[i].width,
            h: cs[i].height,
            cw: cs[i].clientWidth,
            ch: cs[i].clientHeight,
            cls: cs[i].className || ''
          });
        }
      }
      var stage = document.getElementById('ddt-stage');
      var rect = stage ? stage.getBoundingClientRect() : null;
      var inst = p && p.instance;
      return JSON.stringify({
        dpr: window.devicePixelRatio,
        stageW: rect ? Math.round(rect.width) : 0,
        playerW: p ? p.clientWidth : 0,
        canvases: list,
        hasInstance: p ? (typeof p.ddtEditFocus === 'boolean') : false,
        edit: p && typeof p.ddtEditFocus === 'boolean'
          ? p.ddtEditFocus
          : (inst && inst.has_edit_focus ? inst.has_edit_focus() : 'no-method'),
        renderer: inst && inst.renderer_name ? inst.renderer_name() : ''
      });
    } catch (e) {
      return 'err ' + e;
    }
  };

  // ---- 游戏状态小浮层（调试用，可在设置里关） ----
  function ensureOverlay() {
    if (document.getElementById('ddt-log')) return;
    var box = document.createElement('pre');
    box.id = 'ddt-log';
    box.style.cssText = [
      'position:fixed', 'left:8px', 'bottom:8px', 'z-index:2147483647',
      'max-width:46vw', 'max-height:34vh', 'overflow:hidden',
      'margin:0', 'padding:6px 8px', 'border-radius:6px',
      'background:rgba(8,12,18,.72)', 'color:#9fe0b0',
      'font:11px/1.35 monospace', 'white-space:pre-wrap',
      'pointer-events:none', 'opacity:.9'
    ].join(';');
    (document.body || document.documentElement).appendChild(box);
    setInterval(function () {
      var arr = window[LOG_KEY] || [];
      box.textContent = arr.slice(-14).join('\n');
    }, 500);
  }

  function setRuffleConfig() {
    var R = window.RufflePlayer;
    if (!R) return false;
    // 通配代理：任意 host/port 都走本地网关（网关会收到 ?host=&port= 并转发 TCP）
    var sockets = [{ host: '*', port: 0, proxyUrl: cfg.wsUrl }];
    R.config = Object.assign({}, R.config || {}, {
      publicPath: cfg.publicPath || '/__ruffle/',
      autoplay: 'on',
      unmuteOverlay: 'hidden',
      contextMenu: 'off',
      splashScreen: false,
      letterbox: 'on',
      allowScriptAccess: true,
      favorFlash: false,
      polyfills: false,
      logLevel: 'error',
      quality: 'low',
      frameRate: 30,
      maxExecutionDuration: 60,
      forceScale: true,
      scale: 'showAll',
      socketProxy: sockets,
      deviceFontRenderer: 'embedded',
      fontSources: ['/__fonts/notosanscjksc-regular.otf'],
      defaultFonts: {
        sans: ['Noto Sans CJK SC'],
        serif: ['Noto Sans CJK SC'],
        typewriter: ['Noto Sans CJK SC'],
        _sans: ['Noto Sans CJK SC'],
        _serif: ['Noto Sans CJK SC'],
        _typewriter: ['Noto Sans CJK SC']
      },
      // SWF 内部绝对 URL → 本地网关（Ruffle 要求 [pattern, replacement] 二元组）
      urlRewriteRules: [
        [/^https?:\/\/(?!127\.0\.0\.1)([a-z0-9.\-]+(?::\d+)?)\//i, '/p/http/$1/']
      ]
    });
    log('ruffle config ok, sockets=' + sockets.length);
    return true;
  }

  function flashUrl(node) {
    return node.getAttribute('data') || node.getAttribute('src') ||
      paramValue(node, 'movie') || '';
  }

  function paramValue(node, name) {
    var params = node.querySelectorAll ? node.querySelectorAll('param') : [];
    var wanted = String(name || '').toLowerCase();
    for (var i = 0; i < params.length; i++) {
      if (String(params[i].getAttribute('name') || '').toLowerCase() === wanted) {
        return params[i].getAttribute('value') || '';
      }
    }
    return '';
  }

  function parseFlashVars(text) {
    var out = {};
    String(text || '').split('&').forEach(function (seg) {
      if (!seg) return;
      var i = seg.indexOf('=');
      var k = i >= 0 ? seg.slice(0, i) : seg;
      var v = i >= 0 ? seg.slice(i + 1) : '';
      try {
        k = decodeURIComponent(k.replace(/\+/g, ' '));
        v = decodeURIComponent(v.replace(/\+/g, ' '));
      } catch (e) {}
      if (k) out[k] = v;
    });
    return out;
  }

  function takeOver(node) {
    if (!node || node.dataset && node.dataset.ddtTaken === '1') return false;
    var url = flashUrl(node);
    if (!url || !/\.swf(?:$|[?#])/i.test(url)) return false;

    // 已经接管过：页面又重新插入了 <object>，直接移除，避免遮挡输入
    if (document.getElementById('ddt-stage')) {
      log('rescan: removing duplicate ' + node.tagName + '#' + (node.id || '?'));
      try { node.remove(); } catch (e) {}
      return false;
    }

    var R = window.RufflePlayer;
    if (!R || !R.newest) { log('ruffle source missing'); return false; }
    node.dataset.ddtTaken = '1';

    var player = R.newest().createPlayer();
    player.id = node.id || 'ddt-ruffle-player';
    player.setAttribute('tabindex', '0');
    var w = parseInt(node.getAttribute('width') || '1000', 10) || 1000;
    var h = parseInt(node.getAttribute('height') || '600', 10) || 600;
    // 关键：canvas 的 CSS 尺寸必须等于 stage 尺寸，缩放交给外层 transform，
    // 否则 Ruffle 的 offset*dpr 坐标换算会错位（点击全部不生效）。
    player.style.cssText = 'display:block;width:' + w + 'px;height:' + h + 'px;background:#000';

    var holder = document.createElement('div');
    holder.id = 'ddt-stage';
    holder.style.cssText = 'position:fixed;left:50%;top:50%;width:' + w + 'px;height:' + h + 'px;' +
      'overflow:hidden;background:#000;visibility:hidden;' +
      'transform-origin:center center;transform:translate(-50%,-50%);z-index:2147483000;';
    holder.appendChild(player);

    var fitMode = 'cover';
    try { fitMode = localStorage.getItem('ddtFitMode') || 'cover'; } catch (e) {}
    function fit() {
      var vw = window.innerWidth;
      var vh = window.innerHeight;
      var sx = vw / w;
      var sy = vh / h;
      var s;
      if (fitMode === 'cover') s = Math.max(sx, sy);
      else if (fitMode === 'stretch') s = null;
      else s = Math.min(sx, sy);
      if (s !== null) sx = sy = s;
      holder.style.transform = 'translate(-50%,-50%) scale(' + sx + ',' + sy + ')';
    }
    window.__ddtSetFit = function (mode) {
      fitMode = (mode === 'cover' || mode === 'stretch') ? mode : 'contain';
      try { localStorage.setItem('ddtFitMode', fitMode); } catch (e) {}
      fit();
      return fitMode;
    };
    // 悬浮小窗切换后强制按当前视口重算缩放（避免沿用全屏比例被窗口裁切）
    window.__ddtFitNow = function () {
      fit();
      return window.innerWidth + 'x' + window.innerHeight;
    };
    fit();
    // 等 WebView 视口尺寸稳定后再显示，避免启动瞬间“超出屏幕再纠正”的闪动
    (function () {
      var stableW = -1, stableCount = 0, startedAt = Date.now();
      var t = setInterval(function () {
        var cw = window.innerWidth;
        if (cw > 0 && cw === stableW) stableCount++;
        else { stableW = cw; stableCount = 0; }
        fit();
        var ready = window.__ddtRuffleReady && window.__ddtRuffleReady();
        // 等 Ruffle 真正开始播放再显示，避免先闪一下启动画面；12s 兜底
        if ((stableCount >= 3 && ready) || Date.now() - startedAt > 12000) {
          clearInterval(t);
          holder.style.visibility = 'visible';
          console.log('[DDT] ruffle visible ready=' + ready);
        }
      }, 100);
    })();
    window.addEventListener('resize', fit);
    window.addEventListener('orientationchange', function () { setTimeout(fit, 200); });

    // 挂到 body 顶层，并把原始 <object>/<embed> 从 DOM 移除（页面脚本会重建，靠持续扫描再清理）
    try { node.remove(); } catch (e) {}
    (document.body || document.documentElement).appendChild(holder);

    // 页面自身的容器/链接会截胡触摸：只让 Ruffle 接收输入
    try {
      document.documentElement.style.overflow = 'hidden';
      document.body.style.margin = '0';
      document.body.style.overflow = 'hidden';
      Array.prototype.slice.call(document.body.children).forEach(function (el) {
        if (el.id === 'ddt-stage' || el.id === 'ddt-log') return;
        el.style.pointerEvents = 'none';
      });
    } catch (e) {}

    var parameters = parseFlashVars(node.getAttribute('flashvars') || paramValue(node, 'FlashVars'));
    log('takeover swf=' + url.slice(0, 120));
    player.load({
      url: url,
      parameters: parameters,
      allowScriptAccess: true,
      autoplay: 'on',
      unmuteOverlay: 'hidden'
    }).then(function () {
      log('ruffle loaded ok');
      try {
        var sr = player.shadowRoot;
        var cv = sr && sr.querySelector('canvas');
        log('canvas probe: ' + (cv ? 'yes' : 'no'));
        if (cv) {
          ['pointerdown', 'pointerup', 'mousedown'].forEach(function (n) {
            cv.addEventListener(n, function (ev) {
              log('canvas ' + n + ' @' + (ev.offsetX | 0) + ',' + (ev.offsetY | 0));
            }, true);
          });
        }
      } catch (e) { log('probe err ' + e); }
      try { player.focus(); } catch (e) {}
    }).catch(function (err) {
      log('ruffle load failed: ' + (err && err.message ? err.message : err));
    });
    return true;
  }

  function scan() {
    var nodes = Array.prototype.slice.call(document.querySelectorAll('object,embed'));
    var n = 0;
    nodes.forEach(function (node) {
      if (node.tagName === 'EMBED' && node.closest && node.closest('object')) return;
      if (takeOver(node)) n++;
    });
    return n;
  }

  function installTitleWatcher() {
    var last = '';
    setInterval(function () {
      var t = document.title || '';
      if (t === last) return;
      last = t;
      try { if (window.DDTNative && DDTNative.onTitle) DDTNative.onTitle(t); } catch (e) {}
      if (/轮到你|出手了|手了/.test(t) || t.trim() === '了') {
        try { if (window.DDTNative && DDTNative.onTurn) DDTNative.onTurn(); } catch (e) {}
      }
    }, 500);
  }

  function installInputDiag() {
    ['pointerdown', 'touchstart', 'mousedown'].forEach(function (name) {
      document.addEventListener(name, function (e) {
        var t = e.target || {};
        var desc = (t.tagName || '?') + '#' + (t.id || '-') +
          ' z=' + (getComputedStyle(t).zIndex || '-') +
          ' pe=' + (getComputedStyle(t).pointerEvents || '-');
        log(name + ' @' + (e.clientX | 0) + ',' + (e.clientY | 0) + ' -> ' + desc);
      }, true);
    });
  }

  function start() {
    ensureOverlay();
    installInputDiag();
    installTitleWatcher();
    stripAutofocus();
    if (!setRuffleConfig()) {
      log('waiting for ruffle.js…');
      var tries = 0;
      var timer = setInterval(function () {
        tries++;
        if (setRuffleConfig() || tries > 100) clearInterval(timer);
      }, 100);
    }
    setInterval(function () {
      var n = document.querySelectorAll('object,embed').length;
      var stage = document.getElementById('ddt-stage');
      if (n > 0) log('scan: objs=' + n + ' stage=' + (stage ? 'yes' : 'no') + ' topEl=' +
        ((document.elementFromPoint(innerWidth/2, innerHeight/2) || {}).id || '?'));
      scan();
      stripAutofocus();
    }, 800);
    document.addEventListener('DOMContentLoaded', function () { setTimeout(scan, 50); });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', start);
  } else {
    start();
  }
})();
