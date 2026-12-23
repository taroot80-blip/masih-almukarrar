/* ماسح المكرر — الواجهة المشتركة لكل الأنظمة.
   العقد مع المحرك الأصلي (أندرويد/أبل) موثّق في README. */
(function () {
'use strict';
var $ = function (s) { return document.querySelector(s); };
var nf = new Intl.NumberFormat('ar-u-nu-latn');
function fmtSize(b) {
  var u = ['بايت', 'ك.ب', 'م.ب', 'ج.ب'], i = 0;
  while (b >= 1024 && i < 3) { b /= 1024; i++; }
  return (i ? b.toFixed(b < 10 ? 2 : 1) : String(b)) + ' ' + u[i];
}
function esc(s) { return String(s).replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); }
function plural(n) { return n === 1 ? 'مكرر واحد' : n === 2 ? 'مكرران' : nf.format(n) + (n <= 10 ? ' مكررات' : ' مكررًا'); }

var ICON = {
  image: '<svg viewBox="0 0 24 24"><rect x="3.5" y="4.5" width="17" height="15" rx="3"/><circle cx="9" cy="10" r="1.6"/><path d="M4 17l5-4.5 3.5 3 3-2.5 4.5 4"/></svg>',
  video: '<svg viewBox="0 0 24 24"><rect x="3.5" y="5.5" width="12" height="13" rx="3"/><path d="M15.5 10.5l5-3v9l-5-3"/></svg>',
  audio: '<svg viewBox="0 0 24 24"><path d="M9 17.5V6l10-2v11.5"/><circle cx="6.5" cy="17.5" r="2.5"/><circle cx="16.5" cy="15.5" r="2.5"/></svg>',
  other: '<svg viewBox="0 0 24 24"><path d="M7 3.5h7l4 4V19a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 19V5a1.5 1.5 0 0 1 1-1.5z"/><path d="M14 3.5V8h4M9 12.5h6M9 16h6"/></svg>',
  folder: '<svg viewBox="0 0 24 24"><path d="M3.5 7A1.5 1.5 0 0 1 5 5.5h4l2 2.5h8A1.5 1.5 0 0 1 20.500 9.500v8A1.500 1.500 0 0 1 19 19H5a1.500 1.500 0 0 1-1.500-1.500z"/></svg>'
};
var CHECK = '<svg viewBox="0 0 24 24"><path d="M5 12.500l4.500 4.500L19 7.500"/></svg>';
var NAME = { image: 'الصور', video: 'الفيديو', audio: 'الصوت', other: 'ملفات أخرى', folder: 'مجلد تختاره' };

var S = {
  caps: { platform: 'web', types: ['image', 'video', 'audio', 'other'], move: 'folder', granted: true, sd: false },
  groups: [], tab: 'all', list: [], shown: 0, view: 'home', armed: 0,
  set: load('set', { hidden: false, sound: true }),
  stats: load('stats', { files: 0, bytes: 0 })
};
function load(k, d) { try { return Object.assign(d, JSON.parse(localStorage.getItem('mk_' + k) || '{}')); } catch (e) { return d; } }
function save(k, v) { try { localStorage.setItem('mk_' + k, JSON.stringify(v)); } catch (e) {} }

/* ---------- الجسر ---------- */
var Bridge = window.Bridge = {
  on: {},
  emit: function (e, d) { var f = this.on[e]; if (f) f(d || {}); },
  post: function (o) {
    var s = JSON.stringify(o);
    if (window.AndroidBridge) window.AndroidBridge.post(s);
    else if (window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.bridge) window.webkit.messageHandlers.bridge.postMessage(s);
    else if (window.Mock) window.Mock.post(o);
  },
  back: function () { return back(); }
};

/* ---------- أصوات خفيفة مولّدة ---------- */
var actx;
function tone(f, d, t) {
  if (!S.set.sound) return;
  try {
    actx = actx || new (window.AudioContext || window.webkitAudioContext)();
    var o = actx.createOscillator(), g = actx.createGain();
    o.type = t || 'sine'; o.frequency.value = f;
    g.gain.setValueAtTime(.07, actx.currentTime);
    g.gain.exponentialRampToValueAtTime(.0001, actx.currentTime + d);
    o.connect(g); g.connect(actx.destination); o.start(); o.stop(actx.currentTime + d);
  } catch (e) {}
}
function tap() { tone(520, .06); if (navigator.vibrate) navigator.vibrate(8); }
function chime() { tone(660, .12); setTimeout(function () { tone(880, .2); }, 110); }

/* ---------- التنقل ---------- */
function show(v) {
  S.view = v;
  ['home', 'scan', 'res'].forEach(function (id) { $('#' + id).classList.toggle('on', id === v); });
  window.scrollTo(0, 0);
}
function back() {
  if (!$('#veil').hidden) { if (!S.busy) closeSheet(); return true; }
  if (S.view === 'res') { show('home'); paintStats(); return true; }
  if (S.view === 'scan') { Bridge.post({ cmd: 'cancel' }); show('home'); return true; }
  return false;
}
var toastT;
function toast(m) {
  var t = $('#toast'); t.textContent = m; t.classList.add('on');
  clearTimeout(toastT); toastT = setTimeout(function () { t.classList.remove('on'); }, 2600);
}
function sheet(html) { $('#toast').classList.remove('on'); $('#sheet').innerHTML = html; $('#veil').hidden = false; }
function closeSheet() { $('#veil').hidden = true; S.busy = false; }
$('#veil').addEventListener('click', function (e) { if (e.target === this && !S.busy) closeSheet(); });

/* ---------- الرئيسية ---------- */
function paintHome() {
  var c = S.caps;
  $('#grant').hidden = c.granted;
  $('#scope').textContent = c.platform === 'ios'
    ? 'مكتبة الصور والفيديو'
    : (c.sd ? 'الذاكرة الداخلية وبطاقة الذاكرة · كل الأنواع' : 'الذاكرة الداخلية كلها · كل الأنواع');
  $('#tiles').innerHTML = c.types.map(function (t, i) {
    return '<button class="tile pop ' + t + '" style="--n:' + (i + 2) + '" data-t="' + t + '">' + ICON[t] + '<span>' + NAME[t] + '</span></button>';
  }).join('');
  $('#moveT').textContent = c.move === 'album' ? 'اجمعه في ألبوم «المكررات»' : 'انقله إلى مجلد «المكررات»';
  paintStats();
}
function countUp(el, to, fmt) {
  var from = el._v || 0, t0 = performance.now();
  el._v = to;
  (function step(now) {
    var p = Math.min(1, (now - t0) / 700), e = 1 - Math.pow(1 - p, 3);
    el.textContent = fmt(Math.round(from + (to - from) * e));
    if (p < 1) requestAnimationFrame(step);
  })(t0);
}
function paintStats() {
  countUp($('#stFiles'), S.stats.files, function (n) { return nf.format(n); });
  countUp($('#stBytes'), S.stats.bytes, fmtSize);
}
function startScan(types) {
  tap();
  if (!S.caps.granted && types[0] !== 'folder') { Bridge.post({ cmd: 'permission' }); return; }
  $('#scanT').textContent = 'أجمع الملفات';
  $('#scanS').textContent = '0';
  $('#scanBar').parentNode.classList.add('wait');
  show('scan');
  Bridge.post({ cmd: 'scan', types: types, hidden: S.set.hidden });
}
$('#scanAll').addEventListener('click', function () {
  startScan(S.caps.types.filter(function (t) { return t !== 'folder'; }));
});
$('#tiles').addEventListener('click', function (e) {
  var b = e.target.closest('.tile'); if (b) startScan([b.dataset.t]);
});
$('#btnGrant').addEventListener('click', function () { tap(); Bridge.post({ cmd: 'permission' }); });
$('#btnCancel').addEventListener('click', function () { tap(); back(); });
$('#btnBack').addEventListener('click', function () { tap(); back(); });

Bridge.on.caps = function (d) { Object.assign(S.caps, d); paintHome(); };
Bridge.on.progress = function (d) {
  if (S.view !== 'scan') return;
  var bar = $('#scanBar');
  if (d.phase === 'list') {
    $('#scanT').textContent = 'أجمع الملفات';
    $('#scanS').textContent = nf.format(d.done);
  } else {
    bar.parentNode.classList.remove('wait');
    $('#scanT').textContent = 'أقارن المتطابق';
    $('#scanS').textContent = nf.format(d.done) + ' / ' + nf.format(d.total);
    bar.style.transform = 'scaleX(' + (d.total ? d.done / d.total : 0) + ')';
  }
};
Bridge.on.cancelled = function () { if (S.view === 'scan') show('home'); };
Bridge.on.error = function (d) {
  show('home');
  sheet('<h2>تعذّر المسح</h2><p>' + esc(d.msg || 'حدث خطأ غير متوقع. جرّب مرة أخرى.') + '</p><button class="btn mint" data-x>حسنًا</button>');
};
Bridge.on.result = function (d) {
  if (S.view !== 'scan') return;
  var use = function (groups) {
    groups.forEach(function (g) { g.files.forEach(function (f, i) { f.sel = i > 0; }); });
    S.groups = groups;
    if (!groups.length) {
      show('home'); chime();
      sheet('<div class="center"><div class="burst">' + CHECK + '</div><h2>جهازك نظيف</h2><p>لم أجد ملفًا مكررًا.</p></div><button class="btn mint" data-x>حسنًا</button>');
      return;
    }
    S.tab = 'all'; show('res'); paintTabs(); paintList(); chime();
  };
  if (d.groups) use(d.groups);
  else fetch('api/result').then(function (r) { return r.json(); }).then(function (j) { use(j.groups || []); })
    .catch(function () { Bridge.on.error({ msg: 'لم أستطع قراءة النتيجة. أعد المسح.' }); });
};

/* ---------- النتائج ---------- */
function paintTabs() {
  var seen = {}, order = ['all'];
  S.groups.forEach(function (g) { if (!seen[g.type]) { seen[g.type] = 1; order.push(g.type); } });
  var el = $('#tabs');
  el.innerHTML = '<i class="ind" id="ind"></i>' + (order.length > 2 ? order.map(function (t) {
    return '<button class="tab' + (t === S.tab ? ' on' : '') + '" data-t="' + t + '">' + (t === 'all' ? 'الكل' : NAME[t]) + '</button>';
  }).join('') : '');
  el.style.display = order.length > 2 ? '' : 'none';
  moveInd();
}
function moveInd() {
  var on = $('.tab.on'), ind = $('#ind');
  if (!on || !ind) return;
  ind.style.width = on.offsetWidth + 'px';
  ind.style.transform = 'translateX(' + on.offsetLeft + 'px)';
}
$('#tabs').addEventListener('click', function (e) {
  var b = e.target.closest('.tab'); if (!b) return;
  tap(); S.tab = b.dataset.t;
  [].forEach.call(this.querySelectorAll('.tab'), function (x) { x.classList.toggle('on', x === b); });
  moveInd(); paintList();
});
function fileHtml(g, gi, f, fi) {
  var th = (g.type === 'image' || g.type === 'video')
    ? '<img loading="lazy" alt="" src="' + esc(f.thumb || ('api/thumb?id=' + encodeURIComponent(f.id))) + '" onerror="this.remove()">' : '';
  return '<button class="f' + (fi === 0 ? ' orig' : f.sel ? ' sel' : '') + '" data-g="' + gi + '" data-f="' + fi + '">' +
    '<span class="th">' + ICON[g.type === 'folder' ? 'other' : g.type] + th + '</span>' +
    (fi === 0 ? '<span class="tag">الأصل</span>' : '<span class="ck">' + CHECK + '</span>') +
    '<span class="nm">' + esc(f.name) + '</span></button>';
}
function groupHtml(gi, n) {
  var g = S.groups[gi];
  return '<section class="g" style="--n:' + n + '"><h3><b>' + nf.format(g.files.length) + ' نسخ متطابقة</b><span>' + fmtSize(g.size) + ' للنسخة</span></h3><div class="fs">' +
    g.files.map(function (f, fi) { return fileHtml(g, gi, f, fi); }).join('') + '</div></section>';
}
function paintList() {
  S.list = [];
  S.groups.forEach(function (g, i) { if (S.tab === 'all' || g.type === S.tab) S.list.push(i); });
  S.shown = 0; $('#groups').innerHTML = '';
  moreGroups(); paintSum();
}
function moreGroups() {
  var end = Math.min(S.list.length, S.shown + 24), h = '';
  for (var i = S.shown, n = 0; i < end; i++, n++) h += groupHtml(S.list[i], Math.min(n, 8));
  $('#groups').insertAdjacentHTML('beforeend', h);
  S.shown = end;
}
new IntersectionObserver(function (es) {
  if (es[0].isIntersecting && S.view === 'res' && S.shown < S.list.length) moreGroups();
}, { rootMargin: '600px' }).observe($('#more'));

function selected() {
  var ids = [], bytes = 0, dups = 0;
  S.list.forEach(function (gi) {
    var g = S.groups[gi];
    g.files.forEach(function (f, i) { if (i) { dups++; if (f.sel) { ids.push(f.id); bytes += g.size; } } });
  });
  return { ids: ids, bytes: bytes, dups: dups };
}
function paintSum() {
  var s = selected();
  disarm();
  $('#resSum').textContent = 'المكررات: ' + nf.format(s.dups) + ' في ' + nf.format(S.list.length) + ' مجموعة · المؤشَّر: ' + nf.format(s.ids.length) + ' (' + fmtSize(s.bytes) + ')';
  $('#delT').textContent = s.ids.length ? 'احذف المؤشَّر: ' + nf.format(s.ids.length) + ' ملفًا · ' + fmtSize(s.bytes) : 'لا شيء مؤشَّر';
  $('#btnDel').disabled = $('#btnMove').disabled = !s.ids.length;
  $('#btnAll').textContent = s.ids.length === s.dups ? 'أزل التأشير' : 'أشِّر على الكل ✓';
}
$('#btnAll').addEventListener('click', function () {
  tap();
  var s = selected(), on = s.ids.length !== s.dups;
  S.list.forEach(function (gi) { S.groups[gi].files.forEach(function (f, i) { if (i) f.sel = on; }); });
  [].forEach.call(document.querySelectorAll('#groups .f:not(.orig)'), function (el) { el.classList.toggle('sel', on); });
  paintSum();
});

/* ضغطة = تأشير، ضغطة مطوّلة = معاينة */
var holdT, held;
var G = $('#groups');
G.addEventListener('pointerdown', function (e) {
  var b = e.target.closest('.f'); if (!b) return;
  held = false;
  holdT = setTimeout(function () { held = true; preview(+b.dataset.g, +b.dataset.f); }, 480);
});
['pointerup', 'pointercancel', 'pointermove'].forEach(function (ev) {
  G.addEventListener(ev, function (e) { if (ev !== 'pointermove' || Math.abs(e.movementY) > 2) clearTimeout(holdT); });
});
G.addEventListener('contextmenu', function (e) { e.preventDefault(); });
G.addEventListener('click', function (e) {
  var b = e.target.closest('.f'); if (!b || held) return;
  var f = S.groups[+b.dataset.g].files[+b.dataset.f];
  if (b.classList.contains('orig')) { toast('هذا هو الأصل ويبقى. اضغط مطولًا على نسخة أخرى لتجعلها الأصل.'); return; }
  f.sel = !f.sel; b.classList.toggle('sel', f.sel); tap(); paintSum();
});
function preview(gi, fi) {
  var g = S.groups[gi], f = g.files[fi];
  if (navigator.vibrate) navigator.vibrate(12);
  var img = (g.type === 'image' || g.type === 'video')
    ? '<img class="pv" alt="" src="' + esc(f.thumb || ('api/thumb?s=900&id=' + encodeURIComponent(f.id))) + '" onerror="this.remove()">' : '';
  sheet(img + '<h2>' + (fi === 0 ? 'الأصل' : 'نسخة مكررة') + '</h2><p class="path">' + esc((f.dir || '') + f.name) + '</p>' +
    '<p>' + fmtSize(g.size) + (f.date ? ' · ' + new Date(f.date).toLocaleDateString('ar-u-nu-latn') : '') + '</p>' +
    (fi ? '<button class="btn gold" id="mkOrig">اجعل هذه هي الأصل</button>' : '') +
    '<button class="btn mint" data-x>أغلق</button>');
  var mk = $('#mkOrig');
  if (mk) mk.onclick = function () {
    g.files.splice(fi, 1); g.files.unshift(f);
    g.files.forEach(function (x, i) { x.sel = i > 0; });
    closeSheet(); tap();
    var el = G.querySelector('.f[data-g="' + gi + '"]');
    if (el) el.closest('.g').outerHTML = groupHtml(gi, 0);
    paintSum();
  };
}
$('#sheet').addEventListener('click', function (e) { if (e.target.closest('[data-x]')) { tap(); closeSheet(); } });

/* الحذف بضغطتين */
function disarm() { clearTimeout(S.armed); S.armed = 0; $('#btnDel').classList.remove('arm'); }
$('#btnDel').addEventListener('click', function () {
  var s = selected(); if (!s.ids.length) return;
  if (!S.armed) {
    tone(300, .12, 'triangle'); if (navigator.vibrate) navigator.vibrate(20);
    this.classList.add('arm');
    $('#delT').textContent = 'اضغط ثانيةً لتأكيد حذف ' + nf.format(s.ids.length) + ' ملفًا';
    S.armed = setTimeout(paintSum, 6000);
    return;
  }
  disarm(); run('delete', s);
});
$('#btnMove').addEventListener('click', function () {
  var s = selected(); if (!s.ids.length) return;
  tap(); run('move', s);
});
function run(op, s) {
  if (S.plan && !S.plan.unlocked) { paywall(true); return; }
  S.busy = true; S.op = { op: op, ids: s.ids, bytes: s.bytes };
  sheet('<div class="center"><div class="fold sm"><span></span><span></span><span></span><i></i></div><h2>' +
    (op === 'delete' ? 'أحذف المكررات' : 'أنقل المكررات') + '</h2><p class="num" id="opS">0 / ' + nf.format(s.ids.length) + '</p></div>');
  Bridge.post({ cmd: op, ids: s.ids });
}
Bridge.on.opprogress = function (d) {
  var el = $('#opS'); if (el) el.textContent = nf.format(d.done) + ' / ' + nf.format(d.total);
};
Bridge.on.done = function (d) {
  var op = S.op; if (!op) return;
  S.op = null; S.busy = false;
  if (d.cancelled) { closeSheet(); toast('لم يُحذف شيء.'); return; }
  var failed = {}, nFail = (d.failed || []).length;
  (d.failed || []).forEach(function (id) { failed[id] = 1; });
  var gone = {}, n = 0;
  op.ids.forEach(function (id) { if (!failed[id]) { gone[id] = 1; n++; } });
  if (n > 0) setTimeout(function () { Bridge.post({ cmd: 'win' }); }, 1500); // لحظة نجاح حقيقية: طلب التقييم بشروطه (3 نجاحات، مرة كل 60 يومًا)
  var bytes = 0;
  S.groups = S.groups.filter(function (g) {
    g.files = g.files.filter(function (f) { if (gone[f.id]) { bytes += g.size; return false; } return true; });
    return g.files.length > 1;
  });
  S.stats.files += n; if (op.op === 'delete') S.stats.bytes += bytes;
  save('stats', S.stats);
  chime(); if (navigator.vibrate) navigator.vibrate([12, 60, 18]);
  var head = op.op === 'delete' ? 'حُذف ' + plural(n) : (S.caps.move === 'album' ? 'جُمع ' : 'نُقل ') + plural(n);
  var body = op.op === 'delete' ? 'استرجعتَ ' + fmtSize(bytes) + ' من مساحة جهازك.'
    : (S.caps.move === 'album' ? 'تجدها في ألبوم «المكررات» في تطبيق الصور.' : 'تجدها في مجلد «المكررات»، راجعها ثم احذفها متى شئت.');
  sheet('<div class="center"><div class="burst">' + CHECK + '</div><h2>' + head + '</h2><p>' + body + '</p>' +
    (d.dest ? '<p class="path">' + esc(d.dest) + '</p>' : '') +
    (nFail ? '<p>تعذّر ' + nf.format(nFail) + ' ملفًا، وبقيت في القائمة.</p>' : '') + '</div><button class="btn gold" data-x>تم</button>');
  if (S.groups.length) { if (S.tab !== 'all' && !S.groups.some(function (g) { return g.type === S.tab; })) S.tab = 'all'; paintTabs(); paintList(); }
  else { show('home'); paintStats(); }
};

/* ---------- الإعدادات ---------- */
$('#btnSettings').addEventListener('click', function () {
  tap();
  sheet('<h2 id="setTitle">الإعدادات</h2>' +
    (S.caps.platform === 'ios' ? '' : '<div class="row"><span>امسح الملفات المخفية أيضًا<small>التي يبدأ اسمها بنقطة</small></span><button class="sw' + (S.set.hidden ? ' on' : '') + '" data-k="hidden" role="switch"></button></div>') +
    (S.plan && S.plan.owner ? '<div class="row"><span>👑 أنت المالك<small>كل المزايا مفتوحة لك دائمًا</small></span></div>' :
    S.plan ? '<div class="row"><span>الاشتراك<small>' + (S.plan.sub ? 'مشترك، بلا إعلانات' : (S.plan.unlocked ? 'الشهر المجاني: باقٍ ' + nf.format(S.plan.trialDays) + ' يومًا' : 'انتهى الشهر المجاني')) + '</small></span><button class="chip" data-plan>' + (S.plan.sub ? 'إدارة' : 'اشترك') + '</button></div>' : '') +
    '<div class="row"><span>الأصوات</span><button class="sw' + (S.set.sound ? ' on' : '') + '" data-k="sound" role="switch"></button></div>' +
    '<div class="row"><span>كيف يُختار الأصل؟<small>الأقدم تاريخًا، ويُقدَّم الاسم الخالي من علامات النسخ. المطابقة حرفية تامة.</small></span></div>' +
    '<div class="row"><span>الخصوصية<small>المسح والحذف كلهما داخل جهازك، ولا تُرسل ملفاتك ولا أسماؤها إلى أي مكان. يستعمل التطبيق الإنترنت للإعلانات وتحديثات Google Play فقط.</small></span></div>' +
    (window.AndroidBridge ? '<div class="row"><span>قيّم التطبيق وشاركه<small>رأيك يساعد غيرك على الوصول إليه</small></span><span><button class="chip" data-fb="rate">قيّم</button> <button class="chip" data-fb="share">شارك</button></span></div>' : '') +
    '<div class="row"><span>سياسة الخصوصية وشروط الاستخدام</span><span><button class="chip" data-open="privacy">الخصوصية</button> <button class="chip" data-open="terms">الشروط</button></span></div>' +
    '<button class="btn mint" data-x>أغلق</button>');
});
$('#sheet').addEventListener('click', function (e) {
  if (e.target.closest('[data-plan]')) { tap(); paywall(false); return; }
  var fb = e.target.closest('[data-fb]');
  if (fb) { tap(); Bridge.post({ cmd: fb.dataset.fb }); return; }
  var op = e.target.closest('[data-open]');
  if (op) { tap(); Bridge.post({ cmd: 'open', page: op.dataset.open }); return; }
  var sw = e.target.closest('.sw'); if (!sw) return;
  S.set[sw.dataset.k] = !S.set[sw.dataset.k];
  sw.classList.toggle('on', S.set[sw.dataset.k]); save('set', S.set); tap();
});

/* تعرّف المالك: ضغطة مطوّلة (ثانيتان) على عنوان «الإعدادات» تفتح نافذة أندرويد لاختيار الحساب، مرة واحدة على الجهاز */
(function () {
  var t = null;
  function start(e) { if (!e.target.closest || !e.target.closest('#setTitle')) return; t = setTimeout(function () { t = null; Bridge.post({ cmd: 'owner' }); }, 2000); }
  function stop() { if (t) { clearTimeout(t); t = null; } }
  $('#sheet').addEventListener('touchstart', start, { passive: true });
  $('#sheet').addEventListener('mousedown', start);
  ['touchend', 'touchcancel', 'mouseup', 'mouseleave'].forEach(function (ev) { $('#sheet').addEventListener(ev, stop); });
})();

/* ---------- الخطة: شهر مجاني ثم اشتراك شهري ---------- */
S.plan = null;
function paintPlan() {
  var p = S.plan, el = $('#planChip');
  if (!el) {
    el = document.createElement('button'); el.id = 'planChip'; el.className = 'planChip';
    $('#scope').insertAdjacentElement('afterend', el);
    el.addEventListener('click', function () { tap(); paywall(false); });
  }
  if (!p) { el.hidden = true; return; }
  el.hidden = false;
  if (p.owner) { el.className = 'planChip ok'; el.textContent = '👑 أنت المالك'; return; }
  el.className = 'planChip' + (p.sub ? ' ok' : (p.unlocked ? '' : ' end'));
  el.textContent = p.sub ? 'مشترك ✓ · بلا إعلانات'
    : (p.unlocked ? 'الشهر المجاني: باقٍ ' + nf.format(p.trialDays) + ' ' + (p.trialDays > 10 || p.trialDays < 3 ? 'يومًا' : 'أيام')
      : 'انتهى الشهر المجاني · اشترك');
}
function paywall(locked) {
  var p = S.plan || {};
  var price = p.price ? p.price + ' شهريًا' : '1.29 دولار شهريًا';
  if (p.owner) {
    sheet('<div class="center"><div class="burst">' + CHECK + '</div><h2>👑 أنت المالك</h2><p>كل المزايا مفتوحة لك دائمًا.</p></div><button class="btn gold" data-x>تم</button>');
    return;
  }
  if (p.sub) {
    sheet('<div class="center"><div class="burst">' + CHECK + '</div><h2>أنت مشترك</h2><p>كل المزايا مفتوحة، وبلا إعلانات.</p></div>' +
      '<button class="btn mint" data-manage>إدارة الاشتراك أو إلغاؤه</button><button class="btn ghostb" data-x>أغلق</button>');
    return;
  }
  sheet('<h2>' + (locked || !p.unlocked ? 'انتهى الشهر المجاني' : 'اشترك في ماسح المكرر') + '</h2>' +
    '<p>' + (locked || !p.unlocked ? 'المسح والمعاينة باقيان لك. ولحذف المكرر أو نقله اشترك في ماسح المكرر.' :
      'باقٍ لك ' + nf.format(p.trialDays || 0) + ' يومًا مجانًا. اشترك متى شئت لتبقى كل المزايا بعد الشهر.') + '</p>' +
    '<ul class="perks"><li>حذف المكرر ونقله بلا حدود</li><li>بلا إعلانات</li><li>يتجدد شهريًا، وتلغيه متى شئت من Google Play</li></ul>' +
    (p.error ? '<p class="err">' + esc(p.error) + '</p>' : '') +
    '<button class="btn gold" data-sub>اشترك · ' + esc(price) + '</button><button class="btn ghostb" data-x>ليس الآن</button>');
}
Bridge.on.plan = function (d) {
  var was = S.plan; S.plan = d; paintPlan();
  if (d.locked) { paywall(true); return; }
  if (d.error) { paywall(false); return; }
  if (was && !was.sub && d.sub) {
    sheet('<div class="center"><div class="burst">' + CHECK + '</div><h2>شكرًا لاشتراكك</h2><p>فُتحت كل المزايا، وأُزيلت الإعلانات.</p></div><button class="btn gold" data-x>تم</button>');
  }
};
$('#sheet').addEventListener('click', function (e) {
  if (e.target.closest('[data-sub]')) { tap(); Bridge.post({ cmd: 'subscribe' }); return; }
  if (e.target.closest('[data-manage]')) { tap(); Bridge.post({ cmd: 'manage' }); return; }
});
window.addEventListener('resize', moveInd);

paintHome();
Bridge.post({ cmd: 'ready' });
})();
