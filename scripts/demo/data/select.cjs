const fs=require('fs');
const have=require('../../../src/main/resources/demo/courses.json').courses.reduce((m,c)=>(m[c.category]=(m[c.category]||0)+1,m),{});
const T={'lap-trinh-web':28,'khoa-hoc-du-lieu':18,'tri-tue-nhan-tao':20,'phat-trien-game':18,'lap-trinh-di-dong':17,'devops-dam-may':20,'an-toan-thong-tin':14,'nen-tang-lap-trinh':24,'thiet-ke-ui-ux':14,'do-hoa-dung-phim':16,'tin-hoc-van-phong':18,'kinh-doanh-tai-chinh':18,'lanh-dao-quan-ly':12,'giao-tiep-thuyet-trinh':10,'phat-trien-ban-than':13};
const S=require('./scored.json').filter(s=>s.score>=75&&s.usable>=8&&s.usable<=45&&s.totalHours>=0.6);
const out=[];const titles=new Set();
for(const [cat,t] of Object.entries(T)){
  const need=t-(have[cat]||0), by={};
  for(const s of S.filter(s=>s.cat===cat).sort((a,b)=>b.score-a.score)) (by[s.channelId]||=[]).push(s);
  const L=Object.values(by); let n=0;
  for(let i=0;i<14&&n<need;i++) for(const l of L) if(l[i]&&n<need&&!titles.has(l[i].title.toLowerCase())){titles.add(l[i].title.toLowerCase());out.push(l[i]);n++;}
  console.log(cat,n+'/'+need);
}
fs.writeFileSync(__dirname+'/selected.json',JSON.stringify(out,null,1));
console.log('chọn',out.length);
