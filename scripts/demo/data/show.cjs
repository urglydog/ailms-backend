// node data/show.cjs from to → tóm tắt playlist (bỏ tiền tố chung của series cho gọn)
const S = require('./selected.json'), R = require('./raw-new.json');
const [a, b] = process.argv.slice(2).map(Number);
S.slice(a, b).forEach((s, i) => {
  const r = R[s.id];
  if (!r) return console.log('#' + (a + i), 'KHONG CO');
  const T = r.lessons.map((l) => l.title.replace(/\s+/g, ' ').trim());
  let p = 0;
  while (T.length > 1 && p < T[0].length && T.filter((t) => t.slice(0, p + 1) === T[0].slice(0, p + 1)).length >= T.length * 0.8) p++;
  console.log(`#${a + i} [${s.cat}] ${r.channel} :: ${r.title} (${T.length})`);
  console.log(T.map((t, j) => {
    let u = (t.startsWith(T[0].slice(0, p)) ? t.slice(p) : t).replace(/^[\d\W_]+/, '');
    if (u.length < 4) u = t;
    return j + 1 + ' ' + u.slice(0, 28);
  }).join('/'));
});
