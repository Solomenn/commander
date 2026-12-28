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

// ---- 任务表 ----
/** 带范围的一条里，序号该写在哪儿。模型常忘了写 {n}，写成第一份的号码：做完第7题 → 做完第{n}题 */
const slot=(x,from)=>{x=x.replace(/[{｛]\s*\w+\s*[}｝]/g,'{n}');if(x.includes('{n}'))return x;for(const r of [/第\s*\d+\s*(?:到|至|-|~|～|—)+\s*第?\s*\d+/,/第\s*(?:\d+|[nNxX])(?!\d)/])if(r.test(x))return x.replace(r,'第{n}');const r=new RegExp(`(?<!\\d)${from}(?!\\d)`);return r.test(x)?x.replace(r,'{n}'):x.replace(/[。.]?\s*$/,'')+'，第{n}份。'};
const cut=(x,n)=>String(x??'').trim().replaceAll('\n',' ').slice(0,n);
function clean(raw,max){const r=[];
  for(const o of raw){const many='from' in o&&'to' in o;let x=String(o.x??'');if(many)x=slot(x,+o.from);
    for(let n=many?+o.from:0;n<=(many?+o.to:0)&&r.length<max;n++){const y=cut(x.replaceAll('{n}',n),60);if(y)r.push({s:newId(),x:y,m:Math.max(1,Math.min(90,+o.m||5))})}}
  return r}


// ---- LLM ----
/** 拆任务和拆小时让 DeepSeek 能联网；它说这个模型不能联网（400），就不联网再问一次 */
async function call(system,user,effort){const web=effort&&W.base?.includes('deepseek.com');try{return await ask(system,user,effort,web)}catch(e){if(web&&e.message.startsWith('LLM 返回 400'))return ask(system,user,effort);throw e}}
async function ask(system,user,effort,web){let url=W.base.replace(/\/+$/,'');if(!W.base||!W.model)throw Error('还没填 LLM 接口');if(!url.endsWith('/chat/completions'))url+='/chat/completions';
  const body={model:W.model,messages:[{role:'system',content:system},{role:'user',content:user}]};
  if(url.includes('deepseek.com')){body.thinking={type:effort?'enabled':'disabled'};if(effort)body.reasoning_effort=effort;if(web)body.tools=['deepseek_web_search','deepseek_read_url'].map(n=>({type:n,name:n}))}
  let r;try{r=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json',...(W.key&&{Authorization:'Bearer '+W.key})},body:JSON.stringify(body),signal:AbortSignal.timeout(310000)})}
  catch(e){throw Error(e.name=='TimeoutError'?'LLM 没有回应':'连不上这个 LLM 地址，检查地址和网络')}
  const t=await r.text();if(!r.ok){let m=t;try{m=JSON.parse(t).error.message}catch{}throw Error(`LLM 返回 ${r.status}：${m.slice(0,160)}`)}
  const bad=JSON.parse(t).error;if(bad)throw Error('LLM 出错：'+bad.message); // 联网搜到一半出错时，状态码还是 200
  const x=(JSON.parse(t).choices[0].message.content||'').replace(/<think>[\s\S]*?<\/think>/g,'').trim();if(!x)throw Error('LLM 只回了空白，再试一次。');return x}
async function json(name,user,field,ask,effort){const [a,b]=await Promise.all(['rule',name].map(async n=>{const r=await fetch(`watch/assets/${n}.txt`,{cache:'no-cache'});if(!r.ok)throw Error('读不到提示词');return r.text()}));
  for(let k=0;;k++){const r=await call(a+b,user,effort);
    try{const o=JSON.parse(r.slice(r.indexOf('{'),r.lastIndexOf('}')+1));if(ask&&String(o.ask??'').trim()||(field?o[field].length:['steps','title','time','keep'].some(f=>f in o)))return o}catch{}
    if(k)throw Error('LLM 答非所问，再试一次或换个模型。')}}
function plan(x){const d=new Date(),w='日一二三四五六'[d.getDay()],asked=x.includes('\n问：');
  return json('plan',`任务表里已经有的：\n${W.tasks.map(t=>{const g=prog(t);return `${t.title}，做完 ${g.done}/${g.n}\n`}).concat((W.rest||[]).map(t=>`${t.title}，固定的，上一遍做完了\n`)).join('')||'（空）\n'}\n现在是${d.getMonth()+1}月${d.getDate()}日 星期${w} ${d.toTimeString().slice(0,5)}。他写的话：\n${x}`+(asked?'\n\n你已经问过了，“答：”后面是他的回答。不要再问，按已有的信息拆。':''),'tasks',!asked,'high')}
/** LLM 写的 time，例如 "7:30"，换成从 0 点起的分钟数；没写或认不出来就是 -1 */
const minutes=o=>{const c=/^\s*(\d{1,2})[:：](\d{1,2})\s*$/.exec(o.time??'');return c&&c[1]<24&&c[2]<60?c[1]*60+ +c[2]:-1};
/** 定这个任务时他写的话；以前的任务没存，就是空的 */
const words=t=>t.w?`\n他原来写的话：\n${t.w}`:'';
const tune=(t,x)=>{const d=new Date(),w='日一二三四五六'[d.getDay()];return json('tune',`任务：${t.title}${t.c>=0?`，每天 ${clockOf(t.c)} 重来`:t.e?'，固定':''}${words(t)}\n步骤：\n${t.steps.map((s,k)=>`${k+1}. ${s.x}（${s.m} 分钟${s.d?'，已做完':k==t.i?'，做到这一步':''}）\n`).join('')}\n现在是${d.getMonth()+1}月${d.getDate()}日 星期${w} ${d.toTimeString().slice(0,5)}。他说：\n${x}`,'',true,'high')};
/** 把 LLM 给的改动 o 用到任务 t 上；was 是 LLM 看到的那一份。规则和 Tasks.java 的 tune 一样 */
function change(t,was,o){if(!t)throw Error('这个任务已经不在了');const before=structuredClone(t),raw=o.steps||[];if(cut(o.title,24))t.title=cut(o.title,24);
  if(raw.length){if(t.steps.map(s=>s.s).join()!=was.steps.map(s=>s.s).join())throw Error('步骤刚刚变过，再说一次');const now=t.steps[t.i].s,used=new Set(),added=new Set(),l=[];
    for(const q of raw){if(!('k' in q)){for(const s of clean([q],100)){l.push(s);added.add(s)}continue}const a=+q.k,b=Math.min(t.steps.length,+(q.to??a));
      for(let k=Math.max(1,a);k<=b;k++){if(used.has(k))continue;used.add(k);const s={...t.steps[k-1]};if(a==b&&cut(q.x,60))s.x=cut(q.x,60);if('m' in q)s.m=Math.max(1,Math.min(180,+q.m||5));l.push(s)}}
    l.splice(120);const first=l.findIndex(s=>!s.d);if(first<0){Object.assign(t,before);throw Error('这样改就没有要做的步骤了')}let i=l.findIndex(s=>s.s==now);if(i<0)i=first;while(i>0&&added.has(l[i-1]))i--;t.steps=l;t.i=i}
  W.tuned={task:before,at:W.tasks.indexOf(t)};
  if(o.time!=null){const c=minutes(o);if(c>=0||t.c>=0)OPS.clock(W,{x:t.id,c})}
  if('keep' in o&&!!o.keep!=!!t.e)OPS.pin(W,{x:t.id,v:!!o.keep})}
async function split(t){const s=t.steps,i=t.i,l=s.map((o,k)=>`${k+1}. ${o.x}${o.d?'（已做完）':''}\n`).slice(Math.max(0,i-3),i+4).join('');
  return (await json('split',`任务：${t.title}，共 ${s.length} 步${words(t)}\n前后几步：\n${l}`+(s[i].px?`这一步是从“${s[i].px}”里拆出来的，还是太难。\n`:'')+`他做不动的是这一步：${s[i].x}`,'steps',false,'low')).steps}

// ---- 收网页发来的消息 ----
const st=(id,s,x='')=>out({t:'st',id,s,x});
const off=new Set(); // 点了不拆、不等的消息编号
const on={
  drop(m){off.add(m.x)},
  hi(m){if(ring(W,Date.now())|fateLate(W,Date.now()))W.rev++;out({t:'on',id:m.id,m:W.model,v:5});sumDay();if(m.rev!=W.rev){W.rev--;sync('')}},
  async plan(m){st(m.id,'got');try{if(m.to){const find=()=>[...W.tasks,...(W.rest||[])].find(t=>t.id==m.to),t=structuredClone(find());if(!t)throw Error('这个任务已经不在了');
      const o=await tune(t,m.x);if(off.has(m.id))return;if(String(o.ask??'').trim())return st(m.id,'ask',cut(o.ask,200));change(find(),t,o);st(m.id,'ok');return sync('')}
    const o=await plan(m.x);if(off.has(m.id))return;if(!o.tasks?.length)return st(m.id,'ask',cut(o.ask,200));
    for(const t of o.tasks.slice(0,5)){const at=minutes(t),R=W.rest||=[],hit=y=>y.title==String(t.same??'').trim(),k=W.tasks.findIndex(hit),z=k<0?R.findIndex(hit):-1,old=W.tasks[k]||R[z],steps=clean(t.steps||[],100);
      if(!steps.length){if(old&&at>=0)OPS.clock(W,{x:old.id,c:at});continue} // 没有步骤：只是给已经有的事定时间
      const id=newId(),n={id,title:cut(t.title||'未命名',24),who:cut(t.who||'受令者',10),steps,i:0,v:2,w:m.x.replace(/\n粗细：[粗中细]/,'').trim()};
      if(old)for(const f of ['e','c','due'])if(f in old)n[f]=old[f]; // 换掉旧的：原来的固定、固定时间留着
      if(k>=0)W.tasks[k]=n;else if(z>=0&&n.c>=0)R[z]=n;else{if(z>=0)R.splice(z,1);W.tasks.push(n)}
      if(at>=0)OPS.clock(W,{x:id,c:at})}
    st(m.id,'ok');sync('')}catch(e){st(m.id,'err',e.message)}},
  async stuck(m){st(m.id,'got');const t=W.tasks[0],now=t&&t.steps[t.i];if(!now||now.s!=m.s)return sync('');
    try{const small=clean(await split(t),5);if(off.has(m.id))return;const k=t.steps.indexOf(now);if(W.tasks[0]!=t||k!=t.i||!small.length)return sync('');
      t.steps.splice(k,1,...small.map(x=>({...x,p:now.p||now.s,px:now.px||now.x,pm:now.pm||now.m})));sync('')}catch(e){st(m.id,'err',e.message)}},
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
