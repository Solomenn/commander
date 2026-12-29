'use strict';
// 试用模式：在浏览器里做手表做的事，收发的消息和手表一样，只是不经过中转站。提示词和手表读的是同一份（watch/assets）。
// 对应手表上的 Tasks.java、Llm.java、Link.java。
{
const W=mem.get('watch')||{tasks:[],rev:0,paused:false,base:'',model:'',key:''};
W.set||={vib:2,snd:1,nud:3,lock:1};W.set.fine??=1;fresh(W.tasks);W.fate||={g:0,day:'',step:'',r:0};
delete W.mem;delete W.mrev;delete W.told;
const keep=()=>mem.set('watch',W);
const out=m=>{line=line.then(()=>handle({f:'w',...m})).catch(e=>console.error(e))};
const sync=ack=>{track(Date.now());fateTrack(W,Date.now());W.rev++;keep();out({t:'tasks',rev:W.rev,k:0,n:1,a:structuredClone(W.tasks),rest:structuredClone(W.rest||[]),pause:W.paused,set:W.set,fate:structuredClone(W.fate),ack})};

// ---- 每天做完的步骤，规则和 Log.java 一样 ----
const LG=W.logs||={},C=W.lt||={s:'',b:0,w:0,p:0,u:{}},dayOf=t=>{const d=new Date(t),z=n=>String(n).padStart(2,'0');return `${d.getFullYear()}${z(d.getMonth()+1)}${z(d.getDate())}`},dayAt=d=>LG[d]||={l:[],sum:''};
const spent=t=>Math.max(0,(C.p||t)-C.b-C.w);
function track(t){const h=W.tasks[0],s=h?h.steps[h.i].s:'';if(W.paused&&!C.p)C.p=t;if(!W.paused&&C.p){if(t-C.p>=6e4&&C.s&&dayOf(C.p)==dayOf(t)){dayAt(dayOf(t)).l.push({k:'a',b:C.p,at:t});tellLog(dayOf(t))}C.w+=t-C.p;C.p=0}
  if(s==C.s)return;if(C.s)C.u[C.s]=(C.u[C.s]||0)+spent(t);Object.assign(C,{s,b:t,w:0,p:W.paused?t:0})}
/** 做完一步记一行；end 是整个任务做完了 */
function logDone(t,x,end,now){const here=x.s==C.s,T=(C.u[x.s]||0)+(here?spent(now):0),w=Math.max(0,T-Math.max(30,3*x.m)*6e4),d=dayOf(now),r={n:newId(),s:x.s,t:t.title,x:x.x,at:now,T,w,m:x.m};delete C.u[x.s];if(here){C.s='';C.p=0}if(end)r.e=1;if(w&&dayOf(now-T)!=d)r.o=1;dayAt(d).l.push(r);tellLog(d)}
/** 取消完成：去掉最近的那一行，用过的时间留着，再做完时接着算 */
function logUndo(s,now){for(const back of [0,1]){const d=dayOf(now-back*864e5),l=LG[d]?.l||[],k=l.findLastIndex(r=>r.s==s&&(!back||now-r.at<216e5));if(k<0)continue;const [r]=l.splice(k,1);C.u[s]=(C.u[s]||0)+Math.max(0,r.T-r.w);tellLog(d);return}}
async function tellLog(d){keep();const o={...(kindOf(d)=='D'?dayAt(d):range(LG,d)),days:Object.keys(LG).filter(k=>LG[k].l.length).sort()},z=new Uint8Array(await new Response(new Blob([JSON.stringify(o)]).stream().pipeThrough(new CompressionStream('deflate'))).arrayBuffer());let b='';for(const c of z)b+=String.fromCharCode(c);out({t:'log',id:newId(),d,k:0,n:1,z:btoa(b)})}
const stepsOf=()=>new Map([...W.tasks].flatMap(t=>t.steps.map(x=>[x.s,{t,x:{...x},end:t.steps.every(y=>y.d||y==x)}])));
/** 过了一天，写前一天的总结，最多试 3 次 */
let sumTry=0;async function sumDay(){const d=Object.keys(LG).filter(k=>k<today()&&LG[k].l.some(r=>r.k!='a')).sort().pop();if(!d||LG[d].sum||!W.model||sumTry>=3)return;sumTry++;
  const f=LG[d].l.map(r=>r.k=='a'?`${hm(r.b)} 合上双目 ${long(r.at-r.b)}`:`${hm(r.at)} ${r.t}：${r.x}${r.T>r.w?`用了${long(r.T-r.w)}，`:''}估 ${r.m} 分钟${r.e?'，这件事做完了':''}`).join('\n'),w='日一二三四五六'[new Date(+d.slice(0,4),d.slice(4,6)-1,+d.slice(6)).getDay()];
  try{const r=await fetch('watch/assets/day.txt',{cache:'no-cache'});if(!r.ok)return;LG[d].sum=(await call(await r.text(),`日期：${+d.slice(4,6)}月${+d.slice(6)}日 星期${w}\n合计：${dayTotal(LG[d].l)}\n记录：\n${f}\n`,'')).slice(0,300);tellLog(d)}catch{}}

const {call,plan,tune,change,add,cut}=LLM(W);

// ---- 收网页发来的消息 ----
const st=(id,s,x='')=>out({t:'st',id,s,x});
const off=new Set(); // 点了不拆的消息编号
const on={
  drop(m){off.add(m.x)},
  hi(m){if(ring(W,Date.now())|fateLate(W,Date.now()))W.rev++;out({t:'on',id:m.id,m:W.model,v:6});sumDay();if(m.rev!=W.rev){W.rev--;sync('')}},
  async plan(m){st(m.id,'got');try{if(m.to){const find=()=>[...W.tasks,...(W.rest||[])].find(t=>t.id==m.to),t=structuredClone(find());if(!t)throw Error('这个任务已经不在了');
      const o=await tune(t,m.x);if(off.has(m.id))return;if(String(o.ask??'').trim())return st(m.id,'ask',cut(o.ask,200));change(find(),t,o);st(m.id,'ok');return sync('')}
    const o=await plan(m.x);if(off.has(m.id))return;if(!o.tasks?.length)return st(m.id,'ask',cut(o.ask,200));
    add(o,m.x);
    st(m.id,'ok');sync('')}catch(e){st(m.id,'err',e.message)}},
  async cfg(m){W.base=m.base;W.model=m.model;if(m.key)W.key=m.key;keep();try{await call('只回一个字。','好','');st(m.id,'ok',W.model)}catch(e){st(m.id,'err',e.message)}}};
for(const k of ['done','first','go','del','pause','undo','join','move','set','time','pin','nap','clock','untune','back','seat'])on[k]=m=>{const was=stepsOf(),g=W.gone,now=Date.now();track(now);
  OPS[k](W,m);const is=stepsOf(); // 哪几步刚划线、哪几步刚去掉
  if(k=='undo'&&g?.done&&W.tasks.some(t=>t.id==m.x))logUndo(g.task.steps[g.task.i].s,now);
  if(['done','go','back','seat'].includes(k)){for(const [s,o] of was){const q=is.get(s);if(!o.x.d&&(q?q.x.d:k=='done'&&W.gone?.done&&W.gone.task.id==o.t.id&&o.end))logDone(o.t,o.x,!q,now);if(o.x.d&&q&&!q.x.d)logUndo(s,now)}
    if(k=='back')for(const [s,q] of is)if(!was.has(s)&&!q.x.d&&s==m.s)logUndo(s,now)}
  sync(m.id)};
on.log=m=>tellLog(m.x);on.used=m=>{const r=dayAt(m.d).l.find(r=>r.n==m.x);if(r){r.w=Math.max(0,r.T-Math.max(1,m.m)*6e4);delete r.o}tellLog(m.d)};
setInterval(()=>{if(ring(W,Date.now())|fateLate(W,Date.now()))sync('')},3000); // 倒计时走完就减加护
send=async o=>{setTimeout(()=>on[o.t](structuredClone(o)))};
listen=()=>{since0=0};
}
