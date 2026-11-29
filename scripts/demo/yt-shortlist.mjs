// Lọc ứng viên theo tiêu đề rồi chấm điểm cấu trúc (yt-inspect). Chạy: node yt-shortlist.mjs data/candidates.json data/scored.json
import fs from 'node:fs';
import { quota } from './yt-lib.mjs';
import { inspect } from './yt-inspect.mjs';

const [inFile, outFile] = process.argv.slice(2);
const TARGET = { 'lap-trinh-web': 28, 'khoa-hoc-du-lieu': 18, 'tri-tue-nhan-tao': 20, 'phat-trien-game': 18, 'lap-trinh-di-dong': 17, 'devops-dam-may': 20, 'an-toan-thong-tin': 14, 'nen-tang-lap-trinh': 24, 'thiet-ke-ui-ux': 14, 'do-hoa-dung-phim': 16, 'tin-hoc-van-phong': 18, 'kinh-doanh-tai-chinh': 18, 'lanh-dao-quan-ly': 12, 'giao-tiep-thuyet-trinh': 10, 'phat-trien-ban-than': 13 };
const BAD = /\b(live|stream(s|ed)?|podcast|news|shorts?|q ?(&|and) ?a|vlogs?|interviews?|conference|summit|keynote|challenge|reacts?|reaction|giveaway|trailer|highlights?|updates?|what'?s new|office hours|webinar|events?|announcements?|compilation|best of|top \d+|tips|reviews?|favou?rites?|random|misc|archive|talks?|meet|stories|shows?|ask|weekly|monthly|20(0\d|1[0-8]))\b/i;
const GOOD = /\b(tutorials?|course|beginners?|crash|fundamentals?|basics|introduction|intro|masterclass|learn|bootcamp|guide|series|class|lessons?|101|essentials|from scratch|how to|training|project)\b/i;
const rows = JSON.parse(fs.readFileSync(inFile, 'utf8'))
  .filter((p) => /^[\x20-\x7E’‘“”–—|]+$/.test(p.title) && !BAD.test(p.title) && p.count <= 45);
const pick = [];
for (const [cat, target] of Object.entries(TARGET)) {
  // luân phiên giữa các kênh trong cùng danh mục, ưu tiên tiêu đề giống khóa học
  const by = {};
  for (const p of rows.filter((r) => r.cat === cat).sort((a, b) => GOOD.test(b.title) - GOOD.test(a.title))) (by[p.handle] ||= []).push(p);
  const lists = Object.values(by); const chosen = [];
  for (let i = 0; i < 20 && chosen.length < target * 2.4; i++) for (const l of lists) if (l[i] && chosen.length < target * 2.4) chosen.push(l[i]);
  pick.push(...chosen);
  console.log(cat, chosen.length);
}
console.log('Chấm điểm', pick.length);
const done = fs.existsSync(outFile) ? JSON.parse(fs.readFileSync(outFile, 'utf8')) : [];
const seen = new Set(done.map((d) => d.id));
let k = 0;
try {
  for (const p of pick) {
    if (seen.has(p.id)) continue;
    const r = await inspect({ id: p.id, title: p.title });
    if (r) done.push({ ...r, cat: p.cat });
    if (++k % 50 === 0) { fs.writeFileSync(outFile, JSON.stringify(done)); console.log(k, '~' + quota()); }
  }
} finally { fs.writeFileSync(outFile, JSON.stringify(done)); console.log('Đã chấm', done.length, '| ~' + quota() + ' đơn vị'); }
