package com.gptvaulthub.app

import org.json.JSONArray
import org.json.JSONObject

object ChatGptDomScripts {
    const val BASE_URL = "https://chatgpt.com"
    const val NEW_CHAT_URL = "https://chatgpt.com/"

    fun identityScript(profile: FingerprintProfile): String {
        val cores = profile.cores.coerceIn(2, 16)
        val memory = profile.memory.coerceIn(1, 8)
        val platform = JSONObject.quote(profile.platform)
        return """
            (function(){
              function set(name, value){
                try { Object.defineProperty(navigator, name, {get: function(){ return value; }, configurable: true}); } catch(e) {}
              }
              set('hardwareConcurrency', $cores);
              set('deviceMemory', $memory);
              set('platform', $platform);
            })();
        """.trimIndent()
    }

    fun storageRestoreScript(localStorageJson: String): String {
        val storage = runCatching { JSONObject(localStorageJson) }.getOrDefault(JSONObject())
        if (storage.length() == 0) return ""
        val safe = jsSafe(storage.toString())
        val stamp = JSONObject.quote("__vault_restored_" + localStorageJson.hashCode())
        return """
            (function(){
              try {
                if (location.hostname !== 'chatgpt.com') return;
                if (sessionStorage.getItem($stamp)) return;
                var data = $safe;
                Object.keys(data).forEach(function(k){
                  try {
                    var v = data[k];
                    localStorage.setItem(k, typeof v === 'string' ? v : JSON.stringify(v));
                  } catch(e) {}
                });
                sessionStorage.setItem($stamp, '1');
              } catch(e) {}
            })();
        """.trimIndent()
    }

    fun hooksScript(): String = """
(function(){
  if (window.__gptVaultHooksInstalled) return;
  if (location.hostname !== 'chatgpt.com') return;
  window.__gptVaultHooksInstalled = true;

  var EDITORS = ['#prompt-textarea', 'div[contenteditable="true"].ProseMirror',
    'div[contenteditable="true"][id="prompt-textarea"]', 'textarea#prompt-textarea', 'textarea'];
  var SENDS = ['button[data-testid="send-button"]', 'button[data-testid="fruitjuice-send-button"]',
    '#composer-submit-button', 'form button[aria-label*="Send"]', 'form button[aria-label*="Kirim"]',
    'button[aria-label*="Send"]', 'button[aria-label*="Kirim"]'];
  var STOPS = 'button[data-testid="stop-button"], button[aria-label*="Stop streaming"], button[aria-label*="Stop generating"], button[aria-label*="Hentikan"], .result-streaming';
  var USER = '[data-message-author-role="user"]';
  var BOT = '[data-message-author-role="assistant"]';

  function all(sel){ return Array.prototype.slice.call(document.querySelectorAll(sel)); }
  function bridge(){ return window.VaultBridge; }
  function textOf(n){ return ((n && (n.innerText || n.textContent)) || '').trim(); }
  function editor(){
    for (var i = 0; i < EDITORS.length; i++) {
      var e = document.querySelector(EDITORS[i]);
      if (e) return e;
    }
    return null;
  }
  function composerText(){
    var e = editor();
    if (!e) return '';
    return (e.tagName === 'TEXTAREA' ? e.value : textOf(e)).trim();
  }
  function sendButton(){
    for (var i = 0; i < SENDS.length; i++) {
      var list = all(SENDS[i]);
      for (var j = 0; j < list.length; j++) {
        var b = list[j];
        var tag = (b.getAttribute('data-testid') || '') + ' ' + (b.getAttribute('aria-label') || '');
        if (/stop|hentikan|feedback|masukan/i.test(tag)) continue;
        if (b.disabled || b.getAttribute('aria-disabled') === 'true') continue;
        return b;
      }
    }
    return null;
  }

  function capture(){
    try { if (bridge()) bridge().captureStorage(JSON.stringify(localStorage)); } catch(e) {}
  }
  capture();
  setInterval(capture, 4000);

  var lastEmail = '';
  function scanEmail(){
    try {
      var re = /[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}/;
      var keyed = /"email"\s*:\s*"([^"]+@[^"]+)"/;
      var found = '';
      ['client-bootstrap', '__NEXT_DATA__'].forEach(function(id){
        var n = document.getElementById(id);
        var m = n && !found ? (n.textContent || '').match(keyed) : null;
        if (m) found = m[1];
      });
      if (!found) {
        all('[data-testid*="profile"], [data-testid*="user-menu"], button[aria-label*="@"]').some(function(n){
          var m = ((n.getAttribute('aria-label') || '') + ' ' + textOf(n)).match(re);
          if (m) found = m[0];
          return !!m;
        });
      }
      for (var i = 0; !found && i < localStorage.length; i++) {
        var m2 = (localStorage.getItem(localStorage.key(i)) || '').match(keyed);
        if (m2) found = m2[1];
      }
      if (found && found !== lastEmail && bridge()) {
        lastEmail = found;
        bridge().detectedEmail(found);
      }
    } catch(e) {}
  }
  scanEmail();
  setInterval(scanEmail, 5000);

  document.addEventListener('click', function(ev){
    if (window.__vaultAllowLogout) return;
    var el = ev.target && ev.target.closest ? ev.target.closest('button, a, [role="menuitem"]') : null;
    if (!el) return;
    var label = textOf(el) || (el.getAttribute('aria-label') || '');
    if (el.getAttribute('data-testid') === 'log-out-menu-item' || /^(log ?out|sign ?out|keluar)$/i.test(label.trim())) {
      ev.preventDefault();
      ev.stopImmediatePropagation();
      window.__vaultLogoutTarget = el;
      if (bridge()) bridge().confirmLogout();
    }
  }, true);

  window.injectGptPrompt = function(text){
    try {
      var e = editor();
      if (!e) return false;
      e.focus();
      if (!text) return true;
      if (e.tagName === 'TEXTAREA') {
        var setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
        setter.call(e, text);
        e.dispatchEvent(new InputEvent('input', {bubbles: true, inputType: 'insertText', data: text}));
        return e.value === text;
      }
      var ok = false;
      try {
        document.execCommand('selectAll', false, null);
        ok = document.execCommand('insertText', false, text);
      } catch(x) {}
      if (!ok || !textOf(e)) {
        while (e.firstChild) e.removeChild(e.firstChild);
        text.split('\n').forEach(function(line){
          var p = document.createElement('p');
          if (line) p.textContent = line; else p.appendChild(document.createElement('br'));
          e.appendChild(p);
        });
        e.dispatchEvent(new InputEvent('input', {bubbles: true, inputType: 'insertText', data: text}));
      }
      return textOf(e).length > 0;
    } catch(err) { return false; }
  };

  window.clickGptSend = function(allowEnterFallback){
    var b = sendButton();
    if (b) { b.click(); return 'sent'; }
    var e = editor();
    if (allowEnterFallback && e) {
      e.focus();
      e.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true}));
      return 'enter';
    }
    return 'wait';
  };

  window.isGptStreaming = function(){
    try { return !!document.querySelector(STOPS); } catch(e) { return false; }
  };

  function cleanText(node){
    var labels = {'copy': 1, 'salin': 1, 'regenerate': 1, 'edit': 1, 'copy code': 1, 'salin kode': 1, 'simpan kode': 1};
    return textOf(node).split('\n').filter(function(line){
      return !labels[line.trim().toLowerCase()];
    }).join('\n').trim();
  }

  function modelLabel(){
    var raw = '';
    var btn = document.querySelector('[data-testid="model-switcher-dropdown-button"]');
    if (btn) raw = textOf(btn) + ' ' + (btn.getAttribute('aria-label') || '');
    var bots = all(BOT);
    if (bots.length) raw = (bots[bots.length - 1].getAttribute('data-message-model-slug') || '') + ' ' + raw;
    var pill = document.querySelector('form [data-testid*="composer"][data-testid*="pill"], form .__composer-pill');
    if (pill) raw = textOf(pill) + ' ' + raw;
    var table = [[/deep.?research/i, 'Deep research'], [/o4[- ]?mini/i, 'o4-mini'], [/\bo3\b/i, 'o3'],
      [/4[.-]5/, 'GPT-4.5'], [/4[.-]1/, 'GPT-4.1'], [/4o/i, 'GPT-4o'], [/gpt[- ]?5|\b5([.-]\d)?\b/i, 'GPT-5'],
      [/mini/i, 'mini'], [/thinking/i, 'Thinking']];
    for (var i = 0; i < table.length; i++) if (table[i][0].test(raw)) return table[i][1];
    return '';
  }

  window.getGptTelemetryJson = function(){
    try {
      var users = all(USER).map(textOf).join('\n');
      var bots = all(BOT).map(cleanText);
      var seconds = 0;
      var thinking = false;
      var turns = all('article, [data-testid^="conversation-turn"]');
      var turn = turns.length ? turns[turns.length - 1] : null;
      if (turn) {
        all('article button, [data-testid^="conversation-turn"] button').forEach(function(b){
          if (!turn.contains(b)) return;
          var t = textOf(b);
          var m = t.match(/(?:Thought for|Berpikir selama)\s+(?:(\d+)\s*(?:m|minutes?|menit)\s*)?(\d+)?\s*(?:s|seconds?|detik)?/i);
          if (m) {
            thinking = true;
            seconds = parseInt(m[1] || '0', 10) * 60 + parseInt(m[2] || '0', 10);
          } else if (/^(thinking|reasoning|berpikir|bernalar)/i.test(t)) {
            thinking = true;
          }
        });
      }
      return JSON.stringify({
        model: modelLabel(),
        effort: thinking ? 'Thinking' : '',
        hasThinking: thinking,
        thinkingSeconds: seconds,
        allUserText: users.slice(-24000),
        allAssistantText: bots.join('\n').slice(-36000),
        lastAssistantText: (bots.length ? bots[bots.length - 1] : '').slice(-16000)
      });
    } catch(e) { return '{}'; }
  };

  window.extractGptConversationJson = function(){
    var out = [];
    all(BOT).forEach(function(n){
      var t = cleanText(n);
      if (t) out.push({role: 'assistant', text: t});
    });
    return JSON.stringify(out);
  };
  window.extractConversationJson = window.extractGptConversationJson;

  var LIMIT = /you['’]ve reached your limit|reached the current usage cap|usage cap|too many requests|batas pesan|try again after|try again at|upgrade to plus to continue/i;
  var lastLimitAt = 0;
  window.__gptVaultLimitText = function(){
    var body = (document.body && document.body.innerText) || '';
    if (!LIMIT.test(body)) return '';
    all(USER + ', ' + BOT + ', nav, #prompt-textarea').forEach(function(n){
      var t = n.innerText || '';
      if (t.trim()) body = body.split(t).join(' ');
    });
    var m = body.match(LIMIT);
    return m ? body.substring(Math.max(0, m.index - 200), m.index + 300) : '';
  };
  setInterval(function(){
    try {
      var sample = window.__gptVaultLimitText();
      if (!sample || !bridge() || Date.now() - lastLimitAt < 60000) return;
      lastLimitAt = Date.now();
      try { bridge().rateLimited(sample); } catch(e) { bridge().rateLimited(); }
    } catch(e) {}
  }, 2500);

  var registry = {};
  var order = [];
  var createUrl = URL.createObjectURL;
  URL.createObjectURL = function(obj){
    var url = createUrl.call(URL, obj);
    if (obj instanceof Blob) {
      registry[url] = obj;
      order.push(url);
      if (order.length > 40) delete registry[order.shift()];
    }
    return url;
  };
  function sendBlob(href, name){
    function push(blob){
      var reader = new FileReader();
      reader.onload = function(){
        var data = String(reader.result || '').split(',')[1];
        if (data && bridge()) bridge().saveBase64Download(name || 'chatgpt-file', blob.type || 'application/octet-stream', data);
      };
      reader.readAsDataURL(blob);
    }
    if (registry[href]) push(registry[href]);
    else fetch(href).then(function(r){ return r.blob(); }).then(push).catch(function(){});
  }
  var anchorClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function(){
    var href = this.href || '';
    if (href.indexOf('blob:') === 0 && this.hasAttribute('download')) {
      sendBlob(href, this.getAttribute('download'));
      return;
    }
    return anchorClick.apply(this, arguments);
  };
  document.addEventListener('click', function(ev){
    var a = ev.target && ev.target.closest ? ev.target.closest('a') : null;
    if (a && (a.href || '').indexOf('blob:') === 0) {
      ev.preventDefault();
      sendBlob(a.href, a.getAttribute('download'));
    }
  }, true);

  var EXT = {kt: 'kt', kotlin: 'kt', py: 'py', python: 'py', js: 'js', javascript: 'js', ts: 'ts', typescript: 'ts',
    html: 'html', css: 'css', json: 'json', xml: 'xml', yml: 'yml', yaml: 'yml', sh: 'sh', bash: 'sh', shell: 'sh',
    sql: 'sql', md: 'md', markdown: 'md', java: 'java', cpp: 'cpp', c: 'c', txt: 'txt', text: 'txt'};
  function enhanceCodeBlocks(){
    all('pre code, pre .cm-content').forEach(function(code){
      var pre = code.closest('pre');
      if (!pre || pre.querySelector('[data-vault-save]')) return;
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.setAttribute('data-vault-save', '1');
      btn.textContent = 'Simpan Kode';
      btn.style.cssText = 'position:absolute;right:8px;bottom:8px;z-index:5;padding:5px 10px;border-radius:12px;border:1px solid #2E8B57;background:#E6F4EA;color:#2E8B57;font-size:11px;font-weight:bold;';
      btn.onclick = function(){
        var src = pre.querySelector('code, .cm-content');
        if (!src || !bridge()) return;
        var lang = ((src.className || '').match(/language-([a-z0-9]+)/i) || [])[1] || '';
        if (!lang) {
          var head = textOf(pre).split('\n')[0].trim().toLowerCase();
          if (EXT[head]) lang = head;
        }
        var raw = src.innerText || src.textContent || '';
        bridge().saveBase64Download('chatgpt-code-' + Date.now() + '.' + (EXT[lang.toLowerCase()] || 'txt'),
          'text/plain', btoa(unescape(encodeURIComponent(raw))));
      };
      pre.style.position = 'relative';
      pre.appendChild(btn);
    });
  }
  setInterval(enhanceCodeBlocks, 2500);

  var lastHistory = '';
  setInterval(function(){
    try {
      var items = [];
      var seen = {};
      all('nav a[href*="/c/"], [data-testid*="history-item"] a, a[data-testid*="history-item"]').forEach(function(a){
        var title = textOf(a);
        var url = a.href || '';
        if (!title || url.indexOf('/c/') < 0 || seen[url]) return;
        seen[url] = 1;
        items.push({title: title, snippet: (a.getAttribute('aria-label') || title).slice(0, 160), url: url});
      });
      var json = JSON.stringify(items);
      if (items.length && json !== lastHistory && bridge()) {
        lastHistory = json;
        bridge().conversationData(json);
      }
    } catch(e) {}
  }, 6000);

  var lastSubmit = 0;
  var pendingUi = 0;
  function report(prompt){
    var now = Date.now();
    if (now - lastSubmit < 1500) return;
    lastSubmit = now;
    try { if (bridge()) bridge().promptSubmitted(prompt, window.getGptTelemetryJson()); } catch(e) {}
  }
  function fromUi(){
    var hasFile = !!document.querySelector('form button[aria-label*="Remove"], form button[aria-label*="Hapus"]');
    var text = composerText();
    if (!text && !hasFile) return;
    pendingUi = Date.now();
    report(text);
  }
  document.addEventListener('click', function(ev){
    var b = ev.target && ev.target.closest ? ev.target.closest(SENDS.join(',')) : null;
    if (b && !b.disabled && b.getAttribute('data-testid') !== 'stop-button') fromUi();
  }, true);
  document.addEventListener('keydown', function(ev){
    var e = editor();
    if (ev.key === 'Enter' && !ev.shiftKey && !ev.isComposing && e && (ev.target === e || e.contains(ev.target))) fromUi();
  }, true);
  if (window.fetch) {
    var originalFetch = window.fetch;
    window.fetch = function(input, init){
      try {
        var url = typeof input === 'string' ? input : ((input && (input.url || input.href)) || '');
        var method = ((init && init.method) || (input && input.method) || 'GET').toUpperCase();
        if (method === 'POST' && /\/backend-api\/(f\/)?conversation(\?|$)/.test(url)) {
          if (pendingUi && Date.now() - pendingUi < 30000) {
            pendingUi = 0;
          } else {
            var prompt = '';
            try { prompt = JSON.parse(init.body).messages[0].content.parts.filter(function(p){ return typeof p === 'string'; }).join('\n'); } catch(x) {}
            report(prompt);
          }
        }
      } catch(e) {}
      return originalFetch.apply(this, arguments);
    };
  }
})();
    """.trimIndent()

    fun probeEditorReadyJs(): String = """
        (function(){
          var href = String(location.href || '');
          if (href.indexOf('/auth/') !== -1 || location.hostname.indexOf('auth.openai.com') !== -1) return 'LOGIN_REQUIRED';
          if (document.readyState === 'loading') return 'WAIT';
          if (document.querySelector('[data-testid="login-button"]')) return 'LOGIN_REQUIRED';
          if (window.__gptVaultLimitText && window.__gptVaultLimitText()) return 'RATE_LIMITED';
          var ed = document.querySelector('#prompt-textarea, div[contenteditable="true"].ProseMirror, textarea');
          return (ed && window.__gptVaultHooksInstalled) ? 'READY' : 'WAIT';
        })();
    """.trimIndent()

    fun injectPromptJs(promptText: String): String {
        val quoted = jsSafe(JSONObject.quote(promptText))
        return "(function(){return window.injectGptPrompt?String(window.injectGptPrompt($quoted)):'false';})();"
    }

    fun clickSendJs(allowEnterFallback: Boolean): String =
        "(function(){return window.clickGptSend?window.clickGptSend($allowEnterFallback):'wait';})();"

    fun checkStreamingJs(): String =
        "(function(){return window.isGptStreaming?String(window.isGptStreaming()):'false';})();"

    fun extractConversationJs(): String =
        "(function(){return window.extractGptConversationJson?window.extractGptConversationJson():'[]';})();"

    fun universalFileUploadJs(filePayloadsJsonArray: JSONArray): String =
        universalFileUploadJs(filePayloadsJsonArray.toString())

    fun universalFileUploadJs(filePayloadsJsonArray: String): String {
        val items = jsSafe(runCatching { JSONArray(filePayloadsJsonArray).toString() }.getOrDefault("[]"))
        return """
            (function(){
              try {
                var items = $items;
                if (!items.length) return 'empty';
                var dt = new DataTransfer();
                var onlyImages = true;
                items.forEach(function(it){
                  var bin = atob(it.b64);
                  var bytes = new Uint8Array(bin.length);
                  for (var j = 0; j < bin.length; j++) bytes[j] = bin.charCodeAt(j);
                  var type = it.mime || 'application/octet-stream';
                  if (type.indexOf('image/') !== 0) onlyImages = false;
                  dt.items.add(new File([bytes], it.name, {type: type, lastModified: Date.now()}));
                });
                var inputs = Array.prototype.slice.call(document.querySelectorAll('input[type="file"]'));
                var target = inputs.filter(function(i){ return !i.accept; })[0]
                  || (onlyImages ? inputs[0] : null);
                if (target) {
                  target.files = dt.files;
                  target.dispatchEvent(new Event('change', {bubbles: true}));
                  return 'input';
                }
                var ed = document.querySelector('#prompt-textarea, div[contenteditable="true"].ProseMirror, textarea');
                if (!ed) return 'no_target';
                ed.focus();
                var zone = ed.closest('form') || ed;
                ['dragenter', 'dragover', 'drop'].forEach(function(name){
                  zone.dispatchEvent(new DragEvent(name, {dataTransfer: dt, bubbles: true, cancelable: true}));
                });
                return 'drop';
              } catch(e) { return 'err:' + e; }
            })();
        """.trimIndent()
    }

    fun verifyAttachmentChipJs(expectedNamesJsonArray: JSONArray): String =
        verifyAttachmentChipJs(expectedNamesJsonArray.toString())

    fun verifyAttachmentChipJs(expectedNamesJsonArray: String): String {
        val names = jsSafe(runCatching { JSONArray(expectedNamesJsonArray).toString() }.getOrDefault("[]"))
        return """
            (function(){
              var names = $names;
              var ed = document.querySelector('#prompt-textarea, div[contenteditable="true"].ProseMirror, textarea');
              var form = ed ? ed.closest('form') : null;
              if (!form) return 'PENDING';
              var hay = form.innerText || '';
              Array.prototype.forEach.call(form.querySelectorAll('[aria-label], img[alt]'), function(n){
                hay += ' ' + (n.getAttribute('aria-label') || '') + ' ' + (n.getAttribute('alt') || '');
              });
              var named = names.every(function(n){ return hay.indexOf(n) !== -1; });
              var removers = form.querySelectorAll('button[aria-label*="Remove"], button[aria-label*="Hapus"]').length;
              if (!named && removers < names.length) return 'PENDING';
              if (form.querySelector('[role="progressbar"], circle[stroke-dashoffset]')) return 'ATTACHED_UPLOADING';
              var send = form.querySelector('[data-testid="send-button"], [data-testid="fruitjuice-send-button"], #composer-submit-button, button[aria-label*="Send"], button[aria-label*="Kirim"]');
              return (send && !send.disabled && send.getAttribute('aria-disabled') !== 'true') ? 'ATTACHED_READY' : 'ATTACHED_UPLOADING';
            })();
        """.trimIndent()
    }

    private fun jsSafe(json: String): String =
        json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
}
