// Run with Node 22+ on Windows. Local fixtures only, isolated browser profile.
import fs from 'node:fs';
import path from 'node:path';
import {spawn} from 'node:child_process';
import {createServer} from 'node:http';
import {createHash} from 'node:crypto';
import {compareRelease} from './steam-release-comparison.mjs';
import {testDlc} from './steam-dlc.mjs';
import {testDiscountAlignment} from './steam-discount-alignment.mjs';

import {styles,sample} from './steam-adaptive-fixtures.mjs';

import {purchaseCss,purchases} from './steam-rdr-purchase.mjs';

async function fixture(source,styles,sample,purchaseCss,purchases,reference,compare,dlc,alignment) {
  const loc={origin:'https://store.steampowered.com',pathname:'/search/',href:'/search/'};
  const api=Function('location','return ('+source+')')(loc);
  const main=document.querySelector('main');
  const marker='[data-konlyut-price-v1]';
  const notes=()=>[...main.querySelectorAll(marker)];
  const row=(n,cls='search_result_row')=>'<div class="'+cls+'"><span class="discount_final_price">'+n+' USD</span></div>';
  const check=(ok,name)=>{if (!ok) throw Error(name);};
  let revision='v1',previous=false;
  let customLabel=null;
  let mode='auto',size='small',color='#B5ED74',insertMs=0,bytes=0;
  const inspect=(full=true)=>api.inspect(revision,String(previous),'false',String(full));
  function apply(p) {
    check(p.items.every(i=>!i.value.includes('≈')),'recursive conversion');
    const rows=JSON.stringify(p.items.map(i=>({id:i.id,value:i.value,previous:i.previous,label:customLabel || (i.value.includes('₸')?(i.previous?'≈ 3 217 ₽':'≈ 2 091,32 ₽'):'≈ '+parseInt(i.value)+' EUR')})));
    const start=performance.now();
    const result=api.insert(p.doc,rows,mode,size,color,p.ticket);
    insertMs+=performance.now()-start;
    bytes+=rows.length+JSON.stringify(p).length;
    return result;
  }
  async function drain(full=true) {
    const data={batches:0,items:0,shown:0,values:[]};
    for (;;) {
      await Promise.resolve();
      const p=inspect(full);
      if (p.state==='unchanged') break;
      check(p.state==='batch' && ++data.batches<=80,'state/loop '+JSON.stringify(p).slice(0,200));
      check(!full || p.items.length<=100,'batch overflow');
      data.items+=p.items.length;
      data.values.push(...p.items);
      const r=apply(p);
      data.shown+=r.shown;
      check(r.state==='processed','processed');
      if (!r.more) break;
    }
    await Promise.resolve();
    return data;
  }
  const metrics=[await alignment(source),await dlc(source)];
  if(reference) {
    const skin=document.createElement('style');
    skin.textContent=styles+purchaseCss;
    document.head.append(skin);
    metrics.push(await compare(reference,source,sample,purchases));
    skin.remove();
  }
  for (const n of [100,500,1000]) for (const full of [false,true]) {
    api.remove();
    main.innerHTML=Array.from({length:n},(_,i)=>row(i+1)).join('');
    scrollTo(0,0);
    void main.offsetHeight;
    const start=performance.now();
    const d=await drain(full);
    const ms=performance.now()-start;
    const original=notes();
    check(full ? original.length===n : original.length>0 && original.length<n,'initial '+n+' '+full+' '+original.length+' '+d.items+' '+d.shown);
    const idle=performance.now();
    for(let i=0;i<100;i++) check(inspect(full).state==='unchanged','idle '+full);
    const idleMs=performance.now()-idle;
    scrollTo(0,document.body.scrollHeight);
    window.dispatchEvent(new Event('scroll'));
    const down=await drain(full);
    check(full ? !down.batches && original.every(el=>el.isConnected) : down.batches===1,'scroll down');
    scrollTo(0,0);
    window.dispatchEvent(new Event('scroll'));
    const up=await drain(full);
    check(full ? !up.batches : up.batches===1,'scroll up');
    const add=performance.now();
    main.insertAdjacentHTML('beforeend',row(333));
    const extra=await drain(full);
    const addMs=performance.now()-add;
    check(full ? extra.items===1 && notes().length===n+1 : notes().length===original.length,'append '+extra.items);
    const change=performance.now();
    size=size==='small'?'medium':'small';
    revision+='x';
    const resized=await drain(full);
    const styleMs=performance.now()-change;
    check(resized.items===(full?n+1:original.length) && notes().every(x=>x.style.fontSize===(size==='small'?'11px':'13px')),'bulk style');
    metrics.push({n,full,ms,items:d.items,ops:d.batches*2,idleMs,addMs,addItems:extra.items,styleMs});
  }
  api.remove();
  main.innerHTML=row(11,'store_capsule');
  for (const full of [false,true]) for (const side of ['beside','below','auto']) {
    mode=side;size='large';revision+='p';
    const d=await drain(full);
    const el=notes()[0];
    check(d.items===1 && d.shown===1,'regular card');
    check(notes().length===1 && el.style.fontSize==='15px','style '+side);
    check(el.dataset.konlyutPlacement===(side==='below'?'below':'beside'),'placement '+side);
    check(getComputedStyle(el).pointerEvents==='none','click through');
  }
  revision+='bad';
  size='800';color='url(invalid)';await drain();
  check(notes()[0].style.fontSize==='11px' && !notes()[0].style.cssText.includes('url('),'field bounds');
  const before=notes()[0].textContent;
  notes()[0].remove();
  await drain();
  check(notes()[0]?.textContent===before && notes().length===1,'reapply style');
  api.remove();
  size='small';color='#FFFFFF';
  main.innerHTML=row(1)+'<div hidden>'+row(2)+'</div><div style="display:none">'+row(3)+'</div><div inert>'+row(4)+'</div>'+
    row(5,'review')+row(6,'cart')+'<template>'+row(7)+'</template>'+row('Free').replace('Free USD','Free')+
    '<div style="overflow:auto;height:80px">'+row(8)+row(9)+row(10)+'</div>';
  check((await drain()).items===4 && notes().length===4,'templates and nested scroll '+notes().length);
  const first=main.firstElementChild,price=first.firstElementChild;
  const label=notes()[0];
  window.dispatchEvent(new Event('resize'));
  check(!(await drain()).items && notes()[0]===label,'resize');
  price.firstChild.data='91 USD';
  price.firstChild.data='92 USD';
  check((await drain()).items===1 && notes()[0].textContent==='≈ 92 EUR','coalesced text');
  price.dataset.currency='CAD';
  check((await drain()).values[0]?.currency==='CAD','currency');
  notes()[0].remove();
  check(!(await drain()).items && notes().length===4,'restore erased label');
  notes()[0].textContent='erased';
  await drain();
  check(notes()[0].textContent==='≈ 92 EUR','restore overwritten label');
  first.hidden=true;
  await drain();
  check(notes().length===3,'hidden after');
  first.hidden=false;
  await drain();
  check(notes().length===4,'shown after');
  first.remove();
  await drain();
  check(notes().length===3 && !first.querySelector(marker),'detached');
  main.prepend(first);
  await drain();
  check(notes().length===4,'virtualized');
  price.textContent='45 USD';
  await Promise.resolve();
  const late=inspect();
  price.textContent='32 USD';
  await Promise.resolve();
  check(apply(late).changed>0,'stale source');
  await drain();
  check(notes()[0].textContent==='≈ 32 EUR','reused node');
  price.className='game_name';
  await drain();
  check(!price.querySelector(marker),'no longer a price');
  price.className='discount_final_price';
  await drain();
  check(notes().length===4,'price again');
  revision='new rates';
  check((await drain()).items===4,'settings revision');
  main.innerHTML='<div class="game_area_purchase_game"><div class="discount_prices"><div class="discount_original_price">50 USD</div><div class="discount_final_price">10 USD</div></div></div>';
  check((await drain()).shown===1,'discount context');
  check(notes().length===1 && notes()[0].textContent==='≈ 10 EUR','discount');
  previous=true;
  await drain();
  check(notes().length===2 && notes()[0].dataset.konlyutPrevious==='true','original');
  previous=false;
  await drain();
  check(notes().length===1,'disable original');
  const paths=['/','/search/','/app/12/','/wishlist/','/sale/demo/','/category/rpg/','/specials/'];
  for (const route of paths) {
    loc.pathname=loc.href=route;
    main.innerHTML=row(22);
    await drain();
    check(notes().length===1,'route '+route);
  }
  revision='late';
  const stale=inspect();
  loc.href='/search/?test';
  loc.pathname='/search/';
  check(apply(stale).state==='page_changed','navigation');
  const replacement=inspect();
  check(replacement.doc!==stale.doc,'same document SPA generation');
  const retry=inspect();
  check(apply(replacement).state==='page_changed' && apply(retry).shown===1 && apply(retry).state==='page_changed','ticket');
  loc.pathname=loc.href='/checkout/';
  window.dispatchEvent(new Event('popstate'));
  check(inspect().state==='unsupported_page' && !notes().length,'denied checkout');
  loc.pathname=loc.href='/app/17/';
  main.innerHTML=row(7)+'<div style="height:1400px"></div>'+row(8);
  for(let i=0;i<10;i++) {
    await drain(i%2===0);
    check(notes().length===(i%2===0?2:1),'toggle '+i);
  }
  await drain();
  window.dispatchEvent(new Event('pagehide'));
  check(!notes().length,'pagehide');
  await drain();
  const slot=Symbol.for('konlyut.store.prices.v4.18');
  const active=window[slot];
  const body=document.body.cloneNode(true);
  document.body.replaceWith(body);
  await Promise.resolve();
  check(active.abort.signal.aborted && !active.notes.size,'body replacement');
  document.body.replaceWith(main.parentNode);
  await drain();
  api.remove();
  check(!notes().length && !main.querySelector('[data-konlyut-price-host]'),'remove');
  // Simulate the missing heartbeat after a debugger disconnect, without a real timeout.
  const timer=window.setTimeout;
  let expire;
  window.setTimeout=(fn,ms)=>{check(ms===30000,'expected lease');expire=fn;};
  const lost=inspect();
  window.setTimeout=timer;
  apply(lost);
  window[slot].lastSeen-=31000;
  expire();
  check(!window[slot] && !notes().length && apply(lost).state==='page_changed','disconnect cleanup');
  main.innerHTML=row(9).repeat(300);
  const partial=inspect();
  check(apply(partial).more,'pending large page');
  const interrupted=inspect();
  const viewport=inspect(false);
  check(apply(interrupted).state==='page_changed' && !notes().length,'discard large queue');
  check(apply(viewport).shown>0 && notes().length<300,'viewport after cancellation');
  api.remove();
  scrollTo(0,0);
  loc.pathname=loc.href='/search/';
  main.className='samples';
  main.style.width='740px';
  const theme=document.createElement('style');theme.textContent=styles;
  document.head.append(theme);
  const position=root=>root.querySelector(marker)?.dataset.konlyutPlacement;
  const box=el=>el.getBoundingClientRect();
  const overlap=(a,b)=>a.left<b.right-0.5 && b.left<a.right-0.5 && a.top<b.bottom-0.5 && b.top<a.bottom-0.5;
  function geometry(root) {
    const parts=root.querySelectorAll('.discount_pct,.discount_final_price,.discount_original_price,.game_purchase_price,'+marker);
    const boundary=box(root);
    for(const part of parts) {
      const r=box(part);
      // With both amounts the release badge is 80.92px tall in a 78px row.
      const inset=part.matches('.discount_pct') && root.querySelectorAll(marker).length===2 ? 2 : 1;
      check(r.width>0 && r.height>0 && r.left>=boundary.left-1 && r.right<=boundary.right+1 &&
        r.top>=boundary.top-inset && r.bottom<=boundary.bottom+inset,'outside '+root.className+' '+part.className+' '+[r.top,r.bottom,boundary.top,boundary.bottom]);
      for(const protectedNode of root.querySelectorAll('.date,.search_reviewscore,.title,.poster,.tags,button,.caption'))
        check(!overlap(r,box(protectedNode)),root.className+' intersects '+protectedNode.className);
    }
    for (const note of root.querySelectorAll(marker)) {
      const range=document.createRange();range.selectNodeContents(note.parentNode.firstChild);
      const n=box(note),source=range.getBoundingClientRect();
      check(!overlap(n,source) && note.scrollWidth<=note.clientWidth+1,'clipping');
      check(note.dataset.konlyutPlacement==='below'?n.top>=source.bottom-1:n.left>=source.right-1,'direction');
    }
  }
  const types=['offer','home','catalog','buy','plain','dlc','bundle','wish','sale','unknown','edition','widget','recommended'];
  const expected=['beside','beside','below','beside','beside','beside','below','below','beside','beside','beside','beside','beside'];
  const setMode=async (next,full=true)=>{mode=next;revision+='a';await drain(full);};
  main.innerHTML=types.map(sample).join('');
  const original=main.innerHTML;
  const cart=main.querySelector('button');
  let fired=0;cart.addEventListener('click',()=>fired++);
  const roots=[...main.children];
  const [tile,home,catalog]=roots;
  const nativeBadge=box(catalog.querySelector('.discount_pct'));
  const icon=box(catalog.querySelector('.search_reviewscore'));
  const catalogPrice=catalog.querySelector('.discount_final_price');
  const bad=document.createElement('span');
  bad.textContent=' ≈ 2 091,32 ₽';bad.style.marginLeft='10px';catalogPrice.append(bad);
  check(overlap(box(catalog.querySelector('.discount_pct')),icon),'fixture must reproduce original overlap');
  bad.remove();
  for(const full of [true,false]) {
    await setMode('auto',full);
    for(const [i,root] of roots.entries()) {
      if(!full && box(root).bottom>innerHeight) continue;
      check(position(root)===expected[i],types[i]+' expected '+expected[i]+' got '+position(root)+' full='+full);
      geometry(root);
    }
    check(box(catalog.querySelector('.discount_pct')).left>=nativeBadge.left-16,'discount width');
    check(!fired && cart===main.querySelector('button'),'cart identity');
    await setMode('beside',full);
    check(position(tile)==='beside' && position(catalog)==='beside','manual overrides search rule');
    await setMode('below',full);
    check(position(home)==='below','safe manual vertical');
    geometry(home);
    api.remove(); check(main.innerHTML===original,'exact markup restored');
  }
  await setMode('auto');
  check(api.tracePrices('false').rows.some(n=>n.note && n.structure==='search' && n.direction==='below'),'search trace');
  tile.style.width='195px';
  await drain();check(position(tile)==='beside','orientation depends on type, not width');
  tile.style.width='364px';
  await drain();check(position(tile)==='beside','tile grows');
  for(const zoom of ['1.25','0.9','1']) {
    main.style.zoom=zoom;
    window.dispatchEvent(new Event('resize'));await drain();
    geometry(catalog);geometry(home);check(position(catalog)==='below','zoom '+zoom);
  }
  previous=true;size='medium';revision+='prev';await drain();
  check(catalog.querySelectorAll(marker).length===2,'pair of prices');
  geometry(catalog);
  catalog.style.height='61px';await drain();
  check(catalog.querySelectorAll(marker).length===2 && catalogPrice.querySelector(marker),'no adaptive suppression');
  catalog.style.height='';await drain();
  previous=false;size='large';revision+='font';await drain();
  check(catalog.querySelectorAll(marker).length===1 && position(catalog)==='below','large amount');geometry(catalog);
  const pct=catalog.querySelector('.discount_pct');
  pct.remove();await drain();geometry(catalog);
  catalog.querySelector('.discount_block').prepend(pct);await drain();geometry(catalog);
  catalogPrice.firstChild.data='111 699₸';customLabel='≈ 123 456,07 CAD';revision+='long';await drain();
  check(position(home)==='beside','long home');geometry(home);
  check(position(catalog)==='below' && catalogPrice.querySelector(marker)?.textContent===customLabel,'long catalog');
  // Measure legacy overflow with the long label separately from the standard search case.
  const badge=box(catalog.querySelector('.discount_pct'));
  metrics.push({longCAD15:{date:overlap(badge,box(catalog.querySelector('.date'))),
    review:overlap(badge,box(catalog.querySelector('.search_reviewscore')))}});
  size='small';revision+='small';await drain();
  check(position(catalog)==='below' && catalogPrice.querySelector(marker)?.textContent===customLabel,'small CAD');
  metrics.push({longCAD11:{review:overlap(box(catalog.querySelector('.discount_pct')),box(catalog.querySelector('.search_reviewscore')))}});
  customLabel=null;size='small';revision+='normal';
  main.innerHTML=sample('home');
  const short=main.firstChild;
  short.querySelector('.tags').remove();short.querySelector('.date').remove();
  short.style.height='35px';short.querySelector('.title').remove();short.querySelector('.price').style.bottom='0';
  await setMode('below');
  check(position(short)==='below','manual vertical preserved');
  short.style.width='124px';await drain();
  check(notes().length===1 && position(short)==='below','no geometry veto');
  short.style.width='700px';await drain();
  for(let i=0;i<30;i++) check(inspect().state==='unchanged','oscillation');
  api.remove();
  main.innerHTML='<div class="store_capsule"><div class="game_purchase_price">Бесплатно</div></div>';
  check(!(await drain()).items && !notes().length,'free');
  api.remove();
  main.style.zoom='1';size='small';
  // Two discounted editions and the bundle with a separate information action.
  api.remove();
  main.className='rdr';main.style.width='650px';
  const skin=document.createElement('style');skin.textContent=purchaseCss;document.head.append(skin);
  loc.pathname=loc.href='/app/1174180/';
  main.innerHTML=purchases();
  const games=[...main.querySelectorAll('.game_area_purchase_game')];
  const [base,ultimate,pack]=games;
  const purchaseMarkup=main.innerHTML;
  const sourceBox=el=>{const range=document.createRange();range.selectNodeContents(el.firstChild);return range.getBoundingClientRect();};
  const sourcePrice=base.querySelector('.discount_final_price');
  check(overlap(sourceBox(sourcePrice),box(sourcePrice.previousElementSibling)),'pre-existing font overlap missing');
  const ledge=box(base.querySelector('.game_purchase_action')).bottom-box(base).bottom;
  check(ledge>0,'pre-existing bottom hang missing');
  const settle=async full=>{
    await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)));
    await drain(full);
    await new Promise(resolve=>requestAnimationFrame(resolve));
    check(inspect(full).state==='unchanged','not settled');
  };
  function purchaseGeometry(root,expected) {
    const n=root.querySelector('.discount_final_price '+marker);
    check(n && n.isConnected && root.querySelectorAll(marker).length===1,'missing or duplicate purchase note');
    const r=box(n);
    const style=getComputedStyle(n);
    check(r.width>0 && r.height>0 && r.bottom<=innerHeight && r.top>=0 && r.left>0 && r.right<=innerWidth &&
      n.scrollWidth<=n.clientWidth+1 && n.scrollHeight<=n.clientHeight+1 && style.visibility==='visible' && +style.opacity>0,
      'invisible purchase note');
    if(expected)check(n.dataset.konlyutPlacement===expected,'purchase direction '+games.indexOf(root)+' '+n.dataset.konlyutPlacement+' vs '+expected+' '+JSON.stringify(api.tracePrices('false').rows.filter(x=>x.note).map(x=>x.direction)));
    const bg=box(n.closest('.game_purchase_action_bg'));
    check(r.top>=bg.top-1 && r.bottom<=bg.bottom+1 && r.left>=bg.left && r.right<=bg.right,'outside price rail');
    const pct=box(root.querySelector('.discount_pct'));
    for (const other of root.querySelectorAll('.discount_pct,.discount_original_price,.btn_addtocart,.bundle_info,.bundle_strip,h1,.game_purchase_discount_countdown')) {
      const b=other.matches('h1,.game_purchase_discount_countdown') ? sourceBox(other) : box(other);
      check(!overlap(r,b),'purchase hits '+other.className);
      if(!other.matches('.discount_pct'))check(!overlap(pct,b),'discount hits '+other.className);
    }
    const native=sourceBox(n.parentElement);
    check(!overlap(r,native),'note hits native price');
    check(expected==='below'?r.top>=native.bottom-1:r.left>=native.right-1,'purchase geometry');
    for(const other of games) if(other!==root) check(!overlap(r,box(other)),'next card');
  }
  scrollTo(0,0);
  for(const full of [false,true]) for(const side of ['beside','auto','below']) {
    mode=side;revision+='p';
    const p=inspect(full),result=apply(p);
    check(p.items.length===3 && result.shown===3 && result.visible===3 && result.removed===0,'purchase '+side+' '+JSON.stringify(result));
    await settle(full);
    for(const game of games) {
      if(side==='below' && game===pack) {
        check(position(pack)==='below','bundle respects manual direction');
        pack.classList.add('spacious');await settle(full);
        purchaseGeometry(pack,'below');
        pack.classList.remove('spacious');await settle(full);
        check(position(pack)==='below','manual retained');
      } else purchaseGeometry(game,side==='below'?'below':'beside');
    }
    const retained=notes();
    for(let i=0;i<20;i++)check(inspect(full).state==='unchanged','reinsert');
    check(retained.every(n=>n.isConnected),'unexpected removal');
    api.remove();
    check(main.innerHTML===purchaseMarkup,'purchase cleanup');
  }
  mode='auto';revision+='wide';
  pack.style.marginTop='1100px';
  const pAll=inspect(),rAll=apply(pAll);
  check(rAll.visible===2 && rAll.shown===3 && rAll.removed===0,'offscreen full');
  await settle(true);
  pack.scrollIntoView({block:'center'});await settle(true);
  purchaseGeometry(pack,'beside');
  check(api.tracePrices('false').rows.some(n=>n.noteInView && n.direction==='beside'),'current viewport after scroll');
  api.remove();scrollTo(0,0);
  const pWindow=inspect(false),rWindow=apply(pWindow);
  check(pWindow.items.length===2 && rWindow.visible===2 && rWindow.shown===2 && !rWindow.removed,'two editions');
  await settle(false);purchaseGeometry(base,'beside');purchaseGeometry(ultimate,'beside');
  api.remove();pack.style.marginTop='';
  // Real collision with the button versus an unchanged native price stack.
  const button=base.querySelector('.btn_addtocart');
  button.style.transform='translateX(-34px)';
  const conflict=apply(inspect());
  check(!base.querySelector(marker) && conflict.removed===1 && conflict.overlap===1,'cart protection '+JSON.stringify(conflict));
  await settle(true);
  check(!base.querySelector(marker),'no room after settle');
  button.style.transform='';await drain();await settle(true);purchaseGeometry(base,'beside');
  base.style.overflow='hidden';window.dispatchEvent(new Event('resize'));await drain();check(!base.querySelector(marker),'real clip');
  base.style.overflow='';await drain();purchaseGeometry(base,'beside');
  previous=true;revision+='both';await drain();await settle(true);
  check(notes().length===6 && games.every(g=>g.querySelector('.discount_original_price '+marker)),'both RDR amounts');
  previous=false;revision+='now';await drain();await settle(true);
  check(notes().length===3 && games.every(g=>g.querySelector('.discount_final_price '+marker)),'current RDR only');
  sourcePrice.firstChild.data='18 999₸';customLabel='≈ 123 456,07 CAD';revision+='money';await drain();
  check(sourcePrice.querySelector(marker)?.textContent===customLabel,'purchase currency changed');
  for(const zoom of ['1.25','0.9','1']) {
    main.style.zoom=zoom;window.dispatchEvent(new Event('resize'));await drain();
    purchaseGeometry(base,'beside');
  }
  api.remove();customLabel=null;main.className='samples';skin.remove();
  loc.pathname=loc.href='/search/';
  const measure=async (n,full,nested)=>{
    mode='auto';revision+='n';scrollTo(0,0);
    main.className=nested?'samples':'';
    const html=nested?sample('catalog'):row(159);
    main.innerHTML=html.repeat(n);
    main.style.width='740px';
    void main.offsetHeight;
    const run=async action=>{const start=performance.now();await action();return +(performance.now()-start).toFixed(2);};
    insertMs=0;bytes=0;
    let first;
    const initial=await run(async()=>{first=await drain(full)});
    const placement=+insertMs.toFixed(2),payload=bytes;
    const count=notes().length;
    check(full? count===n:count>0 && count<n,'count '+n+' '+count);
    if(nested) geometry(main.firstElementChild);
    const change=await run(()=>setMode('beside',full));
    const width=await run(async()=>{main.style.width='665px';window.dispatchEvent(new Event('resize'));await drain(full);});
    check(notes().length===count,'resize count');
    const add=await run(async()=>{main.insertAdjacentHTML('beforeend',html);const d=await drain(full);if(full)check(d.items===1,'incremental add');});
    const idle=await run(async()=>{for(let i=0;i<100;i++)check(inspect(full).state==='unchanged','idle');});
    const clean=await run(()=>api.remove());
    check(!notes().length && !main.querySelector('[data-konlyut-price-host]'),'cleanup');
    metrics.push({n,full,nested,initial,placement,change,width,add,idle,clean,count,payload,ops:first.batches*2});
  };
  for (const n of [100,500,1000]) for(const nested of [false,true]) for(const full of [true,false]) await measure(n,full,nested);
  document.querySelector('output').textContent='PASS '+JSON.stringify(metrics);
}

const root=path.resolve(import.meta.dirname,'../..');
const base=path.join(root,'build/full-page-fixtures');
fs.mkdirSync(base,{recursive:true});
const temp=fs.mkdtempSync(path.join(base,'run-'));
const file=path.join(temp,'fixture.html');
const js=fs.readFileSync(path.join(root,'src/main/resources/steam-price-dom.js'),'utf8');
// Optional first argument is steam-price-dom.js extracted from v1.1.0 Portable.
const reference=process.argv[2] ? fs.readFileSync(process.argv[2],'utf8') : null;
if(reference!==null && createHash('sha256').update(reference).digest('hex')!==
    '87a9434c943b84d82b3c9e7f78cb0768e84abc3788ca61f24d08315861d965ee') throw Error('Wrong v1.1.0 reference');
fs.writeFileSync(file,'<!doctype html><meta charset="utf-8"><style>body{margin:0}.search_result_row{height:56px}</style><output>Running</output><main></main>'+
  '<script>const wait=new Image();wait.src=location.pathname+"/wait";window.addEventListener("DOMContentLoaded",async()=>{try{await ('+fixture.toString()+')('+JSON.stringify(js).replaceAll('<','\\u003c')+
  ','+JSON.stringify(styles)+','+sample.toString()+','+JSON.stringify(purchaseCss)+','+purchases.toString()+
  ','+JSON.stringify(reference).replaceAll('<','\\u003c')+','+compareRelease.toString()+','+testDlc.toString()+
  ','+testDiscountAlignment.toString()+')}catch(err){document.querySelector("output").textContent="FAIL "+err.message+" "+err.stack;}})</script>');
const edge=process.env.EDGE_EXE || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
// Edge may relaunch on Windows and lose stdout. Keep the fixture local and
// accept one small result only at an unguessable path for this run.
let finish,waitForPaint;
const key=crypto.randomUUID();
const server=createServer((req,res)=>{
  // Keep --dump-dom alive until the browser has delivered real resize/paint callbacks.
  if(req.url==='/'+key+'/wait' && !waitForPaint) {waitForPaint=res;return;}
  if(req.url!=='/'+key) {res.writeHead(404).end();return;}
  if(req.method==='GET'){
    res.writeHead(200,{'Content-Type':'text/html; charset=utf-8','Content-Security-Policy':"default-src 'none'; img-src 'self'; script-src 'unsafe-inline' 'unsafe-eval'; style-src 'unsafe-inline'; connect-src 'self'"});
    res.end(html);return;
  }
  if(req.method!=='POST'){res.writeHead(405).end();return;}
  let body='';
  req.on('data',chunk=>{body+=chunk;if(body.length>65536)req.destroy();});
  req.on('end',()=>{res.end('ok');finish(body);});
});
const html=fs.readFileSync(file,'utf8').replace('}})</script>',"}finally{await fetch(location.href,{method:'POST',body:document.querySelector('output').textContent})}})</script>");
const result=await new Promise((resolve,reject)=>{
  const timer=setTimeout(()=>finish('FAIL Edge did not return fixture results'),60000);
  finish=body=>{clearTimeout(timer);waitForPaint?.writeHead(204).end();server.close();resolve(body);};
  server.listen(0,'127.0.0.1',()=>{
    const r=spawn(edge,['--headless=new','--disable-gpu','--disable-background-networking','--no-first-run','--disable-extensions',
      '--user-data-dir='+path.join(temp,'profile'),'--window-size=1280,800','--dump-dom','http://127.0.0.1:'+server.address().port+'/'+key],
      {stdio:'ignore',windowsHide:true});
    r.on('error',err=>finish('FAIL '+err.message));
  });
});
if(!result.startsWith('PASS ')) throw Error(result);
console.log(result);
