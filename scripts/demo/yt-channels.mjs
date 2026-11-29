// Liệt kê playlist của các kênh đã chọn (rẻ hơn Search nhiều: ~1-4 đơn vị/kênh), bỏ playlist đã dùng và ngoài 8–60 bài.
// Chạy:  node yt-channels.mjs channels.json candidates.json     (channels.json: {"@handle": "slug-danh-mục"})
import fs from 'node:fs';
import { yt, quota } from './yt-lib.mjs';

const [inFile, outFile] = process.argv.slice(2);
const channels = JSON.parse(fs.readFileSync(inFile, 'utf8'));
const used = new Set(JSON.parse(fs.readFileSync(new URL('../../src/main/resources/demo/courses.json', import.meta.url), 'utf8')).courses.map((c) => c.playlist));
const out = [];
for (const [handle, cat] of Object.entries(channels)) {
  const ch = (await yt('channels', { part: 'snippet', forHandle: handle })).items?.[0];
  if (!ch) { console.log('--', handle, 'không tìm thấy'); continue; }
  let pageToken, n = 0;
  for (let i = 0; i < 4; i++) {
    let page;
    try { page = await yt('playlists', { part: 'snippet,contentDetails', channelId: ch.id, maxResults: 50, pageToken }); }
    catch (e) { if (e.status !== 404) throw e; break; }
    for (const p of page.items) {
      const count = p.contentDetails.itemCount;
      if (count < 8 || count > 60 || used.has(p.id)) continue;
      out.push({ id: p.id, cat, handle, channel: ch.snippet.title, title: p.snippet.title, count }); n++;
    }
    pageToken = page.nextPageToken;
    if (!pageToken) break;
  }
  console.log(handle, cat, n);
}
fs.writeFileSync(outFile, JSON.stringify(out, null, 1));
console.log('Ứng viên:', out.length, '| ~' + quota() + ' đơn vị');
