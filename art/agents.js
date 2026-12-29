// Original monochrome characters for the 16 agents, drawn from parts so they read as one family.
const fs=require('fs'),{chromium}=require('playwright');
const HAIR={
 bob:['M54 150C40 70 80 34 128 34S216 70 202 150C206 176 200 196 190 206L176 204C184 170 182 140 172 118C140 116 112 104 98 86C90 108 80 124 78 140C76 170 76 188 82 204L66 206C54 194 50 172 54 150Z'],
 long:['M52 150C38 66 80 30 128 30S218 66 204 150C208 190 214 226 222 250L184 250C186 200 186 150 174 112C150 110 134 96 126 76C116 98 96 108 82 114C70 150 70 200 72 250L34 250C42 226 48 190 52 150Z'],
 short:['M64 124C50 62 92 32 134 34C184 34 206 72 194 124C190 116 188 106 182 98C160 100 140 92 128 80C112 94 92 98 76 98C70 106 68 116 64 124Z'],
 spiky:['M62 128L48 92L66 94L58 56L84 66L92 30L116 50L138 22L150 50L180 34L178 66L206 64L192 94L208 100L194 128C190 114 186 106 180 98L160 104L150 86L132 102L118 84L102 104L88 90L76 100C70 108 66 116 62 128Z'],
 bun:['M128 8a26 24 0 1 1-.1 0Z','M62 128C50 66 88 38 128 38S206 66 194 128C188 108 176 92 158 82C140 92 104 94 84 92C74 102 66 114 62 128Z'],
 side:['M60 140C44 66 88 30 136 32C190 34 212 78 196 134C194 122 190 110 182 100C150 104 118 94 96 74C98 104 84 124 78 170C76 184 70 194 60 196C54 178 56 158 60 140Z'],
 hood:['M36 250C26 130 52 22 128 20S230 130 220 250L186 250C200 200 200 150 184 112C168 80 88 80 72 112C56 150 56 200 70 250Z'],
 bald:[]
};
const P=[
 ['morphy','bob',1,'#17171c','#f4f4f8',{ph:1}],['hermes','short',0,'#d9d9e2',0,{wing:1}],['build','spiky',0,'#1a1a20','#b9bac6',{gog:1}],['explore','hood',0,'#24242b',0,{visor:1}],
 ['general','side',1,'#eeeef4','#17171c',{diamond:1}],['coder','short',0,'#1b1b21',0,{glass:1,beard:1}],['plan','bun',1,'#202027','#dcdce6',{glass:1}],['debug','side',0,'#15151a',0,{mono:1}],
 ['review','long',1,'#f2f2f7',0,{glass:1}],['test','spiky',1,'#dadae4','#19191f',{mask:1}],['simplify','bald',0,'#ddd',0,{visor:1,ph:1}],['research','long',1,'#1a1a20','#9ea0ae',{mono:1}],
 ['writer','bun',1,'#e6e6ee',0,{pen:1}],['design','bob',1,'#f0f0f6','#1a1a20',{earr:1}],['summary','short',0,'#8f919f',0,{ph:1}],['files','hood',0,'#dfdfe8',0,{mask:1}]];
function svg([id,h,f,hc,st,o],k){
 const eye=(x)=>f?`<path d="M${x-15} 143Q${x} 126 ${x+15} 142" stroke="#0a0a0d" stroke-width="5" fill="none" stroke-linecap="round"/><ellipse cx="${x}" cy="146" rx="8.5" ry="10" fill="url(#ir)"/><circle cx="${x+3}" cy="142" r="3" fill="#fff"/>`
  :`<path d="M${x-14} 141L${x+14} 139" stroke="#0a0a0d" stroke-width="5" stroke-linecap="round"/><ellipse cx="${x}" cy="146" rx="7" ry="7" fill="url(#ir)"/><circle cx="${x+2}" cy="144" r="2.2" fill="#fff"/>`;
 const back=(h==='long'||h==='bob')?`<path d="M50 150C40 60 90 30 128 30S216 60 206 150L${h==='long'?'216 256L40 256':'196 212L60 212'}Z" fill="${hc}" opacity=".75"/>`:'';
 const hair=HAIR[h].map(d=>`<path d="${d}" fill="${hc}" stroke="#000" stroke-width="2.5"/>`).join('')+(st?`<path d="M132 36C112 52 100 68 96 90C112 78 126 60 146 38Z" fill="${st}"/>`:'')+(h!=='bald'&&h!=='hood'?`<path d="M88 56Q124 36 170 58" stroke="#fff" stroke-opacity=".35" stroke-width="5" fill="none" stroke-linecap="round"/>`:'');
 const x=[];
 if(o.visor)x.push(`<path d="M70 132Q128 118 186 132L182 158Q128 170 74 158Z" fill="#08080b" stroke="url(#ch)" stroke-width="4"/><path d="M82 146Q128 138 174 146" stroke="#fff" stroke-width="4" stroke-linecap="round" filter="url(#gl)"/>`);
 if(o.glass)x.push(`<g fill="#ffffff40" stroke="#26272f" stroke-width="4.5"><rect x="78" y="128" width="42" height="34" rx="12"/><rect x="136" y="128" width="42" height="34" rx="12"/><path d="M120 142h16"/></g>`);
 if(o.mono)x.push(`<circle cx="156" cy="145" r="21" fill="#ffffff40" stroke="#26272f" stroke-width="5"/><path d="M175 156Q188 190 180 214" stroke="#55576a" stroke-width="2.5" fill="none"/>`);
 if(o.gog)x.push(`<path d="M66 92Q128 74 190 92L188 112Q128 96 68 112Z" fill="#33343d" stroke="#000" stroke-width="2"/><g fill="url(#ch)" stroke="#000" stroke-width="2"><circle cx="102" cy="98" r="19"/><circle cx="154" cy="98" r="19"/></g><g fill="#0c0c10"><circle cx="102" cy="98" r="12"/><circle cx="154" cy="98" r="12"/></g><path d="M95 92l8-5M147 92l8-5" stroke="#fff" stroke-width="3" stroke-linecap="round"/>`);
 if(o.mask)x.push(`<path d="M74 162Q128 150 182 162Q178 198 128 214Q78 198 74 162Z" fill="#1c1c23" stroke="url(#ch)" stroke-width="3.5"/><path d="M112 180h32M116 190h24" stroke="#c9cad6" stroke-width="3" stroke-linecap="round"/>`);
 if(o.beard)x.push(`<path d="M76 164Q82 206 128 214Q174 206 180 164Q168 184 150 178Q128 170 106 178Q88 184 76 164Z" fill="#1b1b21"/><path d="M116 187Q128 192 140 187" stroke="#9a8f92" stroke-width="4" fill="none" stroke-linecap="round"/>`);
 if(o.wing)x.push(`<g fill="url(#ch)" stroke="#000" stroke-width="2"><path d="M62 124C36 116 24 92 20 64C40 74 58 84 70 108Z"/><path d="M194 124C220 116 232 92 236 64C216 74 198 84 186 108Z"/><path d="M66 104Q128 82 190 104L188 116Q128 96 68 116Z"/></g>`);
 if(o.ph)x.push(`<path d="M56 146C48 50 208 50 200 146" fill="none" stroke="url(#ch)" stroke-width="9"/><g stroke="#000" stroke-width="2"><rect x="42" y="128" width="26" height="46" rx="12" fill="url(#ch)"/><rect x="188" y="128" width="26" height="46" rx="12" fill="url(#ch)"/></g><path d="M55 140v22M201 140v22" stroke="#fff" stroke-width="4" stroke-linecap="round" filter="url(#gl)"/>`);
 if(o.diamond)x.push(`<path d="M156 160l8 11-8 11-8-11Z" fill="#0c0c10"/>`);
 if(o.earr)x.push(`<g fill="url(#ch)"><path d="M70 172l7 16-7 16-7-16Z"/><path d="M186 172l7 16-7 16-7-16Z"/></g>`);
 if(o.pen)x.push(`<path d="M168 24L112 40" stroke="#000" stroke-width="10" stroke-linecap="round"/><path d="M176 20L104 44" stroke="url(#ch)" stroke-width="6" stroke-linecap="round"/>`);
 return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 256 256" width="256" height="256"><defs>
 <radialGradient id="bg" cx=".5" cy=".38" r=".75"><stop offset="0" stop-color="#5b5d6b"/><stop offset=".55" stop-color="#24252c"/><stop offset="1" stop-color="#08080a"/></radialGradient>
 <linearGradient id="ch" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#fff"/><stop offset=".45" stop-color="#8d90a1"/><stop offset=".6" stop-color="#e9eaf2"/><stop offset="1" stop-color="#5c5e6c"/></linearGradient>
 <linearGradient id="sk" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#fbfbfd"/><stop offset=".6" stop-color="#d8d9e1"/><stop offset="1" stop-color="#9a9ca9"/></linearGradient>
 <radialGradient id="ir"><stop offset="0" stop-color="#0a0a0d"/><stop offset=".45" stop-color="#33353f"/><stop offset="1" stop-color="#8f93a8"/></radialGradient>
 <filter id="gl" x="-50%" y="-200%" width="200%" height="500%"><feGaussianBlur stdDeviation="3" result="b"/><feMerge><feMergeNode in="b"/><feMergeNode in="SourceGraphic"/></feMerge></filter></defs>
 <rect width="256" height="256" fill="url(#bg)"/><ellipse cx="128" cy="150" rx="128" ry="44" fill="none" stroke="#fff" stroke-opacity=".16" stroke-width="2" transform="rotate(-18 128 128)"/>
 ${back}<path d="M36 256Q44 218 100 212L128 226L156 212Q212 218 220 256Z" fill="#15151a" stroke="url(#ch)" stroke-width="3"/><path d="M106 190h44v26l-22 14-22-14Z" fill="#a9abb8"/>
 <path d="${f?'M74 126C74 78 182 78 182 126C184 168 160 200 128 212C96 200 72 168 74 126Z':'M70 124C70 76 186 76 186 124C188 166 172 196 148 208Q128 216 108 208C84 196 68 166 70 124Z'}" fill="url(#sk)" stroke="#000" stroke-width="2.5"/>
 ${h==='bald'?'<path d="M72 118C70 40 186 40 184 118Q128 96 72 118Z" fill="url(#ch)" stroke="#000" stroke-width="2.5"/><path d="M128 60v44" stroke="#33343d" stroke-width="3"/>':''}
 ${o.visor?'':eye(100)+eye(156)+`<path d="M86 ${f?122:124}Q100 ${f?114:119} 114 ${f?120:123}M142 ${f?120:123}Q156 ${f?114:119} 170 ${f?122:124}" stroke="#2a2b33" stroke-width="${f?3.5:5.5}" fill="none" stroke-linecap="round"/>`}
 <path d="M126 158q-4 12 4 13" stroke="#7d7f8c" stroke-width="3" fill="none" stroke-linecap="round"/>${o.mask||o.beard?'':f?'<path d="M114 187Q128 182 142 187Q128 198 114 187Z" fill="#4b4d59"/>':'<path d="M112 188Q130 194 146 186" stroke="#4b4d59" stroke-width="4" fill="none" stroke-linecap="round"/>'}
 ${hair}${x.join('')}</svg>`}
(async()=>{const b=await chromium.launch(),p=await b.newPage({viewport:{width:256,height:256}});
for(const a of P){const s=svg(a);fs.writeFileSync(a[0]+'.svg',s);await p.setContent('<style>body{margin:0}</style>'+s);await p.screenshot({path:a[0]+'.png'})}
await p.setViewportSize({width:1060,height:1060});await p.setContent('<style>body{margin:0;background:#000;display:grid;grid-template-columns:repeat(8,130px);gap:2px;height:265px}svg{width:126px;height:126px;border-radius:50%}</style>'+P.map(a=>svg(a)).join(''));await p.screenshot({path:'sheet.png',clip:{x:0,y:0,width:1060,height:265}});await b.close()})()
