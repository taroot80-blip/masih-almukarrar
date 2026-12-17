// محرك وهمي لتجربة الواجهة في المتصفح دون هاتف.
window.Mock = {
  post: function (o) {
    var B = window.Bridge;
    if (o.cmd === 'ready') return setTimeout(function () { B.emit('caps', { platform: 'android', granted: true, sd: true }); }, 0);
    if (o.cmd === 'scan') {
      var i = 0, t = setInterval(function () {
        i++;
        if (i <= 5) B.emit('progress', { phase: 'list', done: i * 2310, total: 0 });
        else if (i <= 12) B.emit('progress', { phase: 'hash', done: (i - 5) * 60, total: 420 });
        else { clearInterval(t); B.emit('result', { groups: Mock.groups(o.types) }); }
      }, window.MOCK_FAST ? 5 : 220);
      Mock.t = t; return;
    }
    if (o.cmd === 'cancel') return clearInterval(Mock.t);
    if (o.cmd === 'delete' || o.cmd === 'move') return setTimeout(function () {
      B.emit('done', { op: o.cmd, failed: [], dest: o.cmd === 'move' ? '/storage/emulated/0/المكررات' : undefined });
    }, window.MOCK_FAST ? 5 : 900);
  },
  groups: function (types) {
    var out = [], hues = [150, 35, 200, 20, 90, 260, 330, 60], n = 0;
    types.forEach(function (ty) {
      for (var g = 0; g < 9; g++) {
        var files = [], k = 2 + (g % 3), h = hues[(g + n) % 8];
        for (var f = 0; f < k; f++) files.push({
          id: ty + g + '_' + f, name: (ty === 'image' ? 'IMG_2026' : ty === 'video' ? 'VID_' : ty === 'audio' ? 'تسجيل ' : 'كشف الدرجات ') + (1000 + g) + (f ? ' (' + f + ')' : '') + (ty === 'image' ? '.jpg' : ty === 'video' ? '.mp4' : ty === 'audio' ? '.m4a' : '.pdf'),
          dir: '/storage/emulated/0/DCIM/Camera/', date: 1.78e12 + g * 1e8,
          thumb: 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200"><rect width="200" height="200" fill="hsl(' + h + ',35%,62%)"/><circle cx="' + (60 + g * 9) + '" cy="80" r="46" fill="hsl(' + h + ',40%,78%)"/><rect y="140" width="200" height="60" fill="hsl(' + h + ',30%,40%)"/></svg>')
        });
        out.push({ type: ty, size: 180000 * (g + 1) * (ty === 'video' ? 40 : 1), files: files });
      }
      n += 3;
    });
    return out;
  }
};
