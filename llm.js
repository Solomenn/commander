'use strict';
// 浏览器自己问 LLM：试用页，和填了 API Key 的 iPhone、Mac 用。提示词和手表读的是同一份（watch/assets），规则和手表上的 Llm.java、Tasks.java 一样。
// W 是 {tasks 任务表, rest 等着的和做完的固定任务, base 接口地址, model 模型名, key}；change 和 add 直接改 W 里的任务表
function LLM(W){
// ---- 任务表 ----
/** 带范围的一条里，序号该写在哪儿。模型常忘了写 {n}，写成第一份的号码：做完第7题 → 做完第{n}题 */
const slot=(x,from)=>{x=x.replace(/[{｛]\s*\w+\s*[}｝]/g,'{n}');if(x.includes('{n}'))return x;for(const r of [/第\s*\d+\s*(?:到|至|-|~|～|—)+\s*第?\s*\d+/,/第\s*(?:\d+|[nNxX])(?!\d)/])if(r.test(x))return x.replace(r,'第{n}');const r=new RegExp(`(?<!\\d)${from}(?!\\d)`);return r.test(x)?x.replace(r,'{n}'):x.replace(/[。.]?\s*$/,'')+'，第{n}份。'};
const cut=(x,n)=>String(x??'').trim().replaceAll('\n',' ').slice(0,n);
function clean(raw,max){const r=[];
  for(const o of raw){const many='from' in o&&'to' in o;let x=String(o.x??'');if(many)x=slot(x,+o.from);
    for(let n=many?+o.from:0;n<=(many?+o.to:0)&&r.length<max;n++){const y=cut(x.replaceAll('{n}',n),60);if(y)r.push({s:newId(),x:y,m:Math.max(1,Math.min(90,+o.m||5))})}}
  return r}


// ---- LLM ----
/** 纺织时让 DeepSeek 能联网；它说这个模型不能联网（400），就不联网再问一次 */
async function call(system,user,effort){const web=effort&&W.base?.includes('deepseek.com');try{return await ask(system,user,effort,web)}catch(e){if(web&&e.message.startsWith('LLM 返回 400'))return ask(system,user,effort);throw e}}
async function ask(system,user,effort,web){let url=W.base.replace(/\/+$/,'');if(!W.base||!W.model)throw Error('还没填 LLM 接口');if(!url.endsWith('/chat/completions'))url+='/chat/completions';
  const body={model:W.model,messages:[{role:'system',content:system},{role:'user',content:user}]};
  if(url.includes('deepseek.com')){body.thinking={type:effort?'enabled':'disabled'};if(effort)body.reasoning_effort=effort;if(web)body.tools=['deepseek_web_search','deepseek_read_url'].map(n=>({type:n,name:n}))}
  let r;try{r=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json',...(W.key&&{Authorization:'Bearer '+W.key})},body:JSON.stringify(body),signal:AbortSignal.timeout(310000)})}
  catch(e){throw Object.assign(Error(e.name=='TimeoutError'?'LLM 没有回应':'连不上这个 LLM 地址，检查地址和网络'),{net:e.name!='TimeoutError'})}
  let t;try{t=await r.text()}catch{throw Object.assign(Error('和 LLM 的连接断了，再试一次'),{net:true})}
  if(!r.ok){let m=t;try{m=JSON.parse(t).error.message}catch{}throw Error(`LLM 返回 ${r.status}：${m.slice(0,160)}`)}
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
/** 把 LLM 拆好的放进任务表。返回 [[新任务的编号, 它换掉的旧任务的编号]] */
function add(o,say){const hits=[];
    for(const t of o.tasks.slice(0,5)){const at=minutes(t),R=W.rest||=[],hit=y=>y.title==String(t.same??'').trim(),k=W.tasks.findIndex(hit),z=k<0?R.findIndex(hit):-1,old=W.tasks[k]||R[z],steps=clean(t.steps||[],100);
      if(!steps.length){if(old&&at>=0){OPS.clock(W,{x:old.id,c:at});hits.push([old.id])}continue} // 没有步骤：只是给已经有的事定时间
      const id=newId(),n={id,title:cut(t.title||'未命名',24),who:cut(t.who||'受令者',10),steps,i:0,v:2,w:say.replace(/\n粗细：[粗中细]/,'').trim()};
      if(old)for(const f of ['e','c','due'])if(f in old)n[f]=old[f]; // 换掉旧的：原来的固定、固定时间留着
      if(k>=0)W.tasks[k]=n;else if(z>=0&&n.c>=0)R[z]=n;else{if(z>=0)R.splice(z,1);W.tasks.push(n)}
      if(at>=0)OPS.clock(W,{x:id,c:at,wait:1});hits.push([id,old?.id])}
  return hits}
return {call,plan,tune,change,add,cut}}
