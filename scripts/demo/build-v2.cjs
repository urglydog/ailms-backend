// Ghép bộ 55 khóa đã có (data/courses-55.json) + các khóa mới (data/defs/*.txt + data/selected.json + data/raw-new.json)
// → src/main/resources/demo/courses.json, có thêm learningOutcomes / requirements / targetAudience.
// Chạy:  node build-v2.cjs
// Dòng defs: idx|tiêu đề|B/I/A|giá (nghìn đồng)|câu giới thiệu|mục tiêu;..|yêu cầu;..|đối tượng;..|Chương:từ-đến~..|bài bỏ|danh mục
// Số bài tính theo thứ tự gốc trong playlist (đếm từ 1).
const fs = require('fs');
const path = require('path');

const RES = path.resolve(__dirname, '../../src/main/resources/demo');
const DATA = path.join(__dirname, 'data');
const baseFile = path.join(DATA, 'courses-55.json');
if (!fs.existsSync(baseFile)) fs.copyFileSync(path.join(RES, 'courses.json'), baseFile);
const base = JSON.parse(fs.readFileSync(baseFile, 'utf8'));
// Danh mục có sẵn trên máy dev nhưng chưa khai báo trong file: thêm để server mới cũng tạo được (chỉ tạo khi thiếu).
Object.assign(base.categories, { 'lap-trinh-web': 'Lập trình Web', 'khoa-hoc-du-lieu': 'Khoa học dữ liệu', 'tri-tue-nhan-tao': 'Trí tuệ nhân tạo', 'thiet-ke-ui-ux': 'Thiết kế UI/UX', ...base.categories });
const selected = require(path.join(DATA, 'selected.json'));
const raw = require(path.join(DATA, 'raw-new.json'));

const slugify = (s) => s.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/&/g, ' and ').replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 120);

// ── Tiêu đề bài: bỏ tên series lặp lại và số thứ tự ───────────────
const norm = (s) => s.toLowerCase().replace(/[\d#]+/g, '').replace(/\s+/g, ' ').trim();
function lessonTitles(raws, courseTitle) {
  let titles = raws.map((t) => t.replace(/[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]/gu, '').replace(/\s+/g, ' ').trim());
  // 1) bỏ đoạn (ngăn bởi | hoặc ||) xuất hiện ở phần lớn bài
  const split = titles.map((t) => t.split(/\s*\|+\s*/).filter(Boolean));
  const freq = {};
  split.forEach((p) => new Set(p.map(norm)).forEach((k) => { freq[k] = (freq[k] || 0) + 1; }));
  titles = split.map((p, i) => {
    const kept = p.filter((s) => p.length === 1 || freq[norm(s)] < Math.max(3, raws.length * 0.4));
    return kept[0] || p[0] || titles[i];
  });
  // 2) bỏ tiền tố chung (cắt đúng ranh giới từ)
  const first = titles.map((t) => t.toLowerCase());
  let prefix = '';
  for (const cand of first) {
    for (let n = cand.length - 1; n > Math.max(7, prefix.length); n--) {
      const p = cand.slice(0, n);
      if (/[\s:\-–#\])]$/.test(p) && first.filter((t) => t.startsWith(p)).length >= titles.length * 0.7) { prefix = p; break; }
    }
  }
  return titles.map((t, i) => {
    let u = prefix && t.toLowerCase().startsWith(prefix) ? t.slice(prefix.length) : t;
    u = u.replace(/^(?:\s*(?:#|part|ep\.?|episode|lesson|lecture|chapter|tutorial)?\s*[\[(]?\s*\d{1,3}[a-z]?\s*[\])]?\s*(?:of\s*\d+\)?)?\s*[-–—:.|,)]+)+\s*/i, '')
      .replace(/^[\])\-–—:.|,\s]+/, '')
      .replace(/\s*[-–—|(\[]?\s*(?:#|part|ep\.?)\s*\d{1,3}\s*[\])]?\s*$/i, (m) => (/part/i.test(m) ? ' (Part ' + m.replace(/\D/g, '') + ')' : ''))
      .replace(/^#?\d{1,3}\s+(?=[A-Z])/, '').trim();
    if (u.length < 4 || /^\d+$/.test(u)) u = raws[i].trim();
    if (/^[a-z]/.test(u)) u = u[0].toUpperCase() + u.slice(1);
    return u.length > 240 ? u.slice(0, 237) + '…' : u;
  });
}

const BAD = /(@|https?:|www\.|subscribe|discount|patreon|donate|follow|instagram|twitter|github|discord|sponsor|affiliate|#\w|©|coupon|enroll|join|premium|netninja\.dev|support|watch thousands|check out|download|link|course on|pro:)/i;
function clean(desc) {
  const lines = (desc || '').split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  const good = lines.filter((l) => !BAD.test(l) && !/^[\W_]+$/.test(l) && !/^\d{1,2}:\d{2}/.test(l) && l.length > 30 && !l.includes('|'));
  const head = good.length && good[0].length < 80 ? good.slice(0, 2) : good.slice(0, 1);
  let t = head.join(' ').replace(/[\u200b-\u200f\u2060\ufeff]/g, '').replace(/[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]/gu, '').replace(/\s+/g, ' ').trim();
  if (t.length < 40) return '';
  if (t.length > 300) {
    const cut = t.slice(0, 300);
    const i = Math.max(cut.lastIndexOf('. '), cut.lastIndexOf('! '), cut.lastIndexOf('? '));
    t = i > 80 ? cut.slice(0, i + 1) : cut.replace(/\s+\S*$/, '') + '…';
  }
  return t;
}

async function thumb(id) {
  for (const n of ['maxresdefault', 'sddefault', 'hqdefault']) {
    const u = `https://i.ytimg.com/vi/${id}/${n}.jpg`;
    try { if ((await fetch(u, { method: 'HEAD' })).ok) return u; } catch (e) { /* thử cỡ khác */ }
  }
  return `https://i.ytimg.com/vi/${id}/hqdefault.jpg`;
}

/** Khóa cũ: chuyển 3 mục trong mô tả sang trường riêng để trang chi tiết không hiện trùng 2 lần. */
function splitGoals(c) {
  if (c.learningOutcomes) return c;
  const out = { ...c };
  let desc = c.description;
  for (const [head, field] of [["What you'll learn", 'learningOutcomes'], ['Requirements', 'requirements'], ['Who this course is for', 'targetAudience']]) {
    const m = new RegExp(`\\n*## ${head}\\n+((?:• .*(?:\\n|$))+)`).exec(desc);
    out[field] = m ? m[1].split('\n').map((l) => l.replace(/^• /, '').trim()).filter(Boolean) : [];
    if (m) desc = desc.slice(0, m.index) + '\n\n' + desc.slice(m.index + m[0].length).replace(/^\n+/, '');
  }
  out.description = desc.replace(/\n{3,}/g, '\n\n').trim();
  return out;
}

const HEADLINE = {
  'lap-trinh-web': 'Web development educator', 'khoa-hoc-du-lieu': 'Data analysis and data science educator',
  'tri-tue-nhan-tao': 'AI and machine learning educator', 'phat-trien-game': 'Game development educator',
  'lap-trinh-di-dong': 'Mobile app development educator', 'devops-dam-may': 'DevOps and cloud instructor',
  'an-toan-thong-tin': 'Networking and security instructor', 'nen-tang-lap-trinh': 'Computer science and programming educator',
  'thiet-ke-ui-ux': 'UI/UX design educator', 'do-hoa-dung-phim': 'Graphic design and video instructor',
  'tin-hoc-van-phong': 'Office productivity trainer', 'kinh-doanh-tai-chinh': 'Business and finance educator',
  'lanh-dao-quan-ly': 'Management and project trainer', 'giao-tiep-thuyet-trinh': 'Communication coach',
  'phat-trien-ban-than': 'Learning and personal development educator',
};
const who = (s) => slugify(s.replace(/^the\s+/i, '').split(/ [-–|] /).pop()).replace(/-/g, '');

(async () => {
  const courses = base.courses.map(splitGoals);
  const instructors = new Map(base.instructors.map((i) => [i.email, i]));
  const byName = new Map(base.instructors.map((i) => [who(i.fullName), i]));
  const slugs = new Set(courses.map((c) => c.slug));
  const used = new Set(courses.map((c) => c.playlist));

  const lines = fs.readdirSync(path.join(DATA, 'defs')).sort()
    .flatMap((f) => fs.readFileSync(path.join(DATA, 'defs', f), 'utf8').split(/\r?\n/).filter((l) => l.trim()));
  const problems = [];
  const jobs = [];
  for (const line of lines) {
    const f = line.split('|');
    const [idx, title, lvl, price, tag, learn, req, aud, chapterSpec, dropSpec = '', catOverride = ''] = f;
    const s = selected[+idx];
    const r = s && raw[s.id];
    if (!r || f.length < 9 || !chapterSpec) { problems.push('dòng lỗi #' + idx); continue; }
    if (used.has(s.id)) continue;
    let slug = slugify(title);
    if (slugs.has(slug)) slug += '-' + slugify(r.channel);
    slugs.add(slug); used.add(s.id);
    jobs.push({ idx: +idx, s, r, slug, title, lvl, price, tag, learn, req, aud, chapterSpec, dropSpec, cat: catOverride || s.cat });
  }

  for (const j of jobs) {
    const { r } = j;
    const drop = new Set(j.dropSpec.split(',').filter(Boolean).map(Number));
    const L = r.lessons;
    const titles = lessonTitles(L.map((l) => l.title), j.title);
    const ranges = j.chapterSpec.split('~').map((c) => {
      const m = /^(.*):(\d+)-(\d+)$/.exec(c.trim());
      if (!m) throw new Error('chương sai ở #' + j.idx + ': ' + c);
      return { name: m[1], from: +m[2], to: +m[3], items: [] };
    });
    L.forEach((l, i) => {
      const n = i + 1;
      if (drop.has(n)) return;
      // bài ngoài mọi khoảng được xếp vào chương đứng trước nó
      const ch = ranges.find((c) => n >= c.from && n <= c.to) || [...ranges].reverse().find((c) => c.from <= n) || ranges[0];
      ch.items.push(i);
    });
    const counts = {};
    L.forEach((l) => { const c = clean(l.desc); if (c) counts[c] = (counts[c] || 0) + 1; });
    let order = 0;
    const chapters = ranges.filter((c) => c.items.length).map((c) => ({
      title: c.name,
      lessons: c.items.map((i) => {
        const l = L[i]; const own = clean(l.desc);
        return {
          title: titles[i],
          description: own && counts[own] <= 2 ? own : `In this lesson: ${titles[i]}. Part of the "${c.name}" section of ${j.title}.`,
          youtubeId: l.id, durationSec: l.sec, isPreview: order++ < 2,
        };
      }),
    }));
    const all = chapters.flatMap((c) => c.lessons);
    const hours = (all.reduce((a, l) => a + l.durationSec, 0) / 3600).toFixed(1);
    const names = chapters.map((c) => c.title);
    const outline = names.length > 1 ? `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}` : names[0];

    let inst = byName.get(who(r.channel));
    if (!inst) {
      const fullName = r.channel.trim();
      const head = HEADLINE[j.cat];
      inst = {
        fullName, email: `${who(fullName) || 'creator' + j.idx}@example.com`, headline: head,
        bio: `${fullName} publishes video courses as ${/^[aeiou]/i.test(head) ? 'an' : 'a'} ${head.toLowerCase()}. The lessons in this catalogue come from the channel's public YouTube playlists.`,
        avatarUrl: r.avatar,
      };
      byName.set(who(r.channel), inst);
    }
    instructors.set(inst.email, inst);

    const description = [
      j.tag,
      `This course is organised into ${chapters.length === 1 ? 'one section' : chapters.length + ' sections'}: ${outline}. Follow the video lessons in order or jump to the topic you need.`,
      '## Course details',
      `**Instructor:** ${inst.fullName}\n**Video source:** YouTube playlist "${r.title}" by ${r.channel}\n**Video language:** English, can be dubbed into many languages\n**Content:** ${all.length} lessons · about ${hours} hours`,
    ].join('\n\n');
    courses.push({
      key: 'v2-' + j.idx, lang: 'en', slug: j.slug, title: j.title, description, thumbnailUrl: await thumb(all[0].youtubeId),
      level: { B: 'BEGINNER', I: 'INTERMEDIATE', A: 'ADVANCED' }[j.lvl], price: +j.price * 1000, category: j.cat,
      status: 'PUBLISHED', ageMonths: 0, ageDays: 8 + ((j.idx * 37) % 420), playlist: j.s.id,
      instructor: { fullName: inst.fullName, email: inst.email }, chapters,
      learningOutcomes: j.learn.split(';'), requirements: j.req.split(';'), targetAudience: j.aud.split(';'),
    });
  }

  for (const c of courses) {
    if (!c.level) problems.push('thiếu level ' + c.slug);
    if (!base.categories[c.category]) problems.push('danh mục lạ ' + c.category);
    for (const k of ['learningOutcomes', 'requirements', 'targetAudience']) {
      if (!c[k]?.length) problems.push(`${c.slug} trống ${k}`);
      if (c[k]?.some((x) => x.length > 160)) problems.push(`${c.slug} ${k} quá 160 ký tự`);
    }
  }
  fs.writeFileSync(path.join(RES, 'courses.json'), JSON.stringify({ categories: base.categories, instructors: [...instructors.values()], courses }));
  const per = courses.reduce((m, c) => ((m[c.category] = (m[c.category] || 0) + 1), m), {});
  console.log('Đã ghi', courses.length, 'khóa,', instructors.size, 'giảng viên,', courses.reduce((n, c) => n + c.chapters.reduce((k, h) => k + h.lessons.length, 0), 0), 'bài');
  console.log(per);
  console.log('Vấn đề:', problems.length ? problems : 'không có');
})();
