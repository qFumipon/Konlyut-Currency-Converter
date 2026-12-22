// Run inside the same isolated document as steam-full-page.mjs. The reference
// comes from the published JAR, never from a second copy of the current code.
export async function compareRelease(reference,current,sample,purchases) {
  const main=document.querySelector('main');
  const marker='[data-konlyut-price-v1]';
  const check=(ok,name)=>{if(!ok)throw Error('release parity '+name);};
  const notes=()=>[...main.querySelectorAll(marker)];
  const directions={
    offer:'beside',home:'beside',catalog:'below',search:'below',buy:'beside',plain:'beside',
    dlc:'beside',bundle:'below',wish:'below',sale:'beside',unknown:'beside',edition:'beside',
    widget:'beside',recommended:'beside',rdr:'beside',limited:'beside',long:'below'
  };
  const totals={cases:0,release:0,manual:0,auto:0,long:{},limitedFallback:false};
  const rect=el=>Array.from(['x','y','width','height'],p=>el.getBoundingClientRect()[p]);
  const intersects=(a,b)=>a.left<b.right && a.right>b.left && a.top<b.bottom && a.bottom>b.top;
  async function render(src,type,previous,mode) {
    const key=[type,previous,mode].join('/');
    const route=type==='rdr'?'/app/1174180/':type==='search'?'/search/':'/';
    const loc={origin:'https://store.steampowered.com',pathname:route,href:route};
    const api=Function('location','return ('+src+')')(loc);
    main.className=type==='rdr'?'rdr':'samples';
    main.style.width=type==='rdr'?'650px':'740px';
    main.innerHTML=type==='rdr'?purchases():type==='limited'?
      '<div class="store_capsule" style="overflow:hidden;width:115px;height:80px"><div class="game_purchase_price">11 699₸</div></div>':
      type==='long'?sample('catalog').replace('11 699₸','111 699₸'):sample(type==='search'?'catalog':type);
    const original=main.innerHTML;
    const snapshots=[];
    let prior;
    for(const revision of ['initial','updated']) {
      const probe=()=>api.inspect(revision,String(previous),'false','false');
      const p=probe();
      check(p.state==='batch',key+' batch');
      const rows=p.items.map(i=>({...i,label:type==='long'?'≈ 123 456,07 CAD':
        revision==='initial'?'≈ 2 091,32 ₽':'≈ 17,00 EUR'}));
      const size=type==='long'?'large':previous?'medium':'small';
      const r=api.insert(p.doc,JSON.stringify(rows),mode,size,'#B5ED74',p.ticket);
      await Promise.resolve();
      const labels=notes();
      check(labels.length>0 && labels.length===r.shown && r.removed===0,key+' '+JSON.stringify(r));
      check(labels.length===rows.length && labels.every(n=>n.isConnected && n.getBoundingClientRect().width>0 &&
        n.getBoundingClientRect().height>0 && getComputedStyle(n).visibility==='visible'),key+' missing');
      if(prior) check(prior.length===labels.length && prior.every((n,i)=>n===labels[i]),key+' update replaced node');
      prior=labels;
      // Only the 4.18 native badge alignment is outside the release signature.
      const sheet=document.querySelector('style[data-konlyut-steam-prices]').sheet;
      const style=[...sheet.cssRules].filter(rule=>!(
        rule.selectorText?.includes('.discount_pct:has(') && rule.style.length===2 &&
        rule.style.alignContent==='center' && rule.style.textAlign==='center'
      )).map(rule=>rule.cssText);
      const signature=labels.map(n=>{
        const css=getComputedStyle(n);
        return [rect(n),css.display,css.fontSize,css.lineHeight,css.color,css.textDecorationLine,css.pointerEvents];
      });
      snapshots.push([main.innerHTML,style,signature]);
      if(type==='limited' && mode==='beside') {
        check(labels[0].dataset.konlyutPlacement==='below','stock clipping fallback');
        totals.limitedFallback=true;
      }
      if(type==='unknown' && mode==='auto') {
        check(api.tracePrices(String(previous)).rows.some(x=>x.structure==='unknown' && x.defaultDirection &&
          x.direction==='beside' && x.noteInView),'unknown default trace');
      }
      if((type==='search'||type==='catalog'||type==='long') && revision==='initial' && !previous) {
        const hits=['.date','.search_reviewscore'].map(sel=>{
          const other=main.querySelector(sel).getBoundingClientRect();
          return [...main.querySelectorAll('.discount_pct,.discount_prices,'+marker)].some(n=>intersects(n.getBoundingClientRect(),other));
        });
        if(type==='long')totals.long[(src===reference?'release/':'new/')+mode]=hits;
        else if(mode==='auto')check(!hits.some(Boolean),key+' obscured metadata');
      }
      // Reading layout must not cause another round of insertions.
      check(probe().state==='unchanged' && labels.every(n=>n.isConnected),key+' idle');
    }
    api.remove();
    check(main.innerHTML===original && !document.querySelector('style[data-konlyut-steam-prices]'),key+' cleanup');
    return {snapshot:JSON.stringify(snapshots),count:prior.length};
  }
  for(const [type,chosen] of Object.entries(directions)) for(const previous of [false,true]) {
    const results={};
    for(const mode of ['beside','below']) {
      const release=await render(reference,type,previous,mode);
      const manual=await render(current,type,previous,mode);
      check(release.snapshot===manual.snapshot,type+' '+mode+' '+previous+' markup/style');
      totals.release+=release.count;totals.manual+=manual.count;
      results[mode]=manual;
    }
    const auto=await render(current,type,previous,'auto');
    check(results[chosen].snapshot===auto.snapshot,type+' auto '+previous);
    totals.auto+=auto.count;totals.cases++;
  }
  main.innerHTML='';main.className='';main.style.width='';
  return totals;
}
