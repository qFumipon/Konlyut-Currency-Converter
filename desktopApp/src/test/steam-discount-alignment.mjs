// Runs in the offline Edge fixture. Only the test reads text and layout rectangles.
export async function testDiscountAlignment(source) {
  const api=Function('location','return ('+source+')')({
    origin:'https://store.steampowered.com',pathname:'/search/',href:'/search/'
  });
  const main=document.querySelector('main');
  const marker='[data-konlyut-price-v1]';
  const skin=document.createElement('style');
  // Model the blockified inline-block and stretched flex item in Steam search.css.
  skin.textContent=`
    .measure {font:14px Arial; width:720px}
    .measure section {display:flex;align-items:center;gap:12px;min-height:84px}
    .measure .discount_block {display:flex;align-items:stretch;width:max-content}
    .measure .discount_pct {display:inline-block;font:14px/32px Arial;padding:0 6px;background:#4c6b22;color:#beee11}
    .measure .discount_prices {display:flex;flex-direction:column;align-items:end;justify-content:center;padding:0 6px}
    .measure .discount_original_price {font:11px/12px Arial;white-space:nowrap}
    .measure .discount_final_price {font:14px/16px Arial;white-space:nowrap}
    .measure .search_discount_block {height:32px}
    .measure .discount_block_inline .discount_pct {font:12px/15px Arial;padding:0 3px}
    .measure .discount_block_inline .discount_prices {flex-direction:row;align-items:center;gap:4px}
    .measure .discount_block_large .discount_pct {font:25px/34px Arial}
    .measure .game_purchase_discount .discount_pct {height:32px;text-align:center}
    .measure .dual {display:grid;grid-template-columns:auto auto}
    .measure .dual .bundle_base_discount {grid-area:1/1;justify-self:end;padding:2px 6px 0;font:10px/11px Arial}
    .measure .dual .discount_pct {grid-area:1/1/3/2;height:auto;padding-top:12px;line-height:18px}
    .measure .dual .discount_prices {grid-area:1/2/3/3}
    .measure .tab_item_discount .discount_pct,body.v7 .measure .discount_pct {display:flex;align-items:center}
    .measure .tight .discount_final_price {width:105px;overflow:hidden}
    .measure .StoreSaleDiscountBox {display:grid;place-items:center;min-width:60px;height:40px}
  `;
  document.head.append(skin);
  main.className='measure';
  const check=(v,msg)=>{if(!v)throw Error('discount '+msg);};
  const rect=el=>el.getBoundingClientRect();
  const textBox=el=>{const r=document.createRange();r.selectNodeContents(el.firstChild);return r.getBoundingClientRect();};
  let measurements=0,maxError=0,revision=0;
  function centered(el) {
    const b=rect(el),t=textBox(el),style=getComputedStyle(el);
    // In a two-rate bundle the upper rate occupies Steam's reserved top padding.
    const inset=parseFloat(style.paddingTop)*parseFloat(main.style.zoom||1);
    const x=Math.abs(t.left+t.right-b.left-b.right)/2;
    const y=Math.abs(t.top+t.bottom-b.top-b.bottom-inset)/2;
    maxError=Math.max(maxError,x,y);
    check(x<=1.5 && y<=1.5,'off center '+el.parentElement.className+' '+[x,y]);
    check(t.width>0 && t.height>0 && t.left>=b.left-1 && t.right<=b.right+1 &&
      t.top>=b.top-1 && t.bottom<=b.bottom+1,'clipping '+el.parentElement.className);
    const lane=el.nextElementSibling;
    if(lane) {
      const p=rect(lane);
      check(t.right<=p.left+1 || t.left>=p.right-1 || t.bottom<=p.top+1 || t.top>=p.bottom-1,'text crosses price lane');
    }
    measurements++;
  }
  function row(host,type,pct,price) {
    return '<section class="'+host+'"><span>Title</span><div class="discount_block '+type+'">'+
      (type.includes('dual')?'<div class="bundle_base_discount">-8%</div>':'')+
      '<div class="discount_pct">'+pct+'</div><div class="discount_prices">'+
      '<div class="discount_original_price">19 999₸</div><div class="discount_final_price">'+price+
      '</div></div></div><span>Details</span></section>';
  }
  const catalog=row('search_result_row search_discount_and_price','search_discount_block','-35%','11 699₸');
  const geometry=()=>[...main.querySelectorAll('section,section *,article')].map(n=>{
    const r=rect(n),c=getComputedStyle(n);
    return [r.x,r.y,r.width,r.height,c.fontSize,c.color,c.backgroundColor,c.display,c.lineHeight,c.padding];
  });
  let rev;
  async function render(full,mode,old,change=true) {
    if(change)rev=String(++revision);
    const inspect=()=>api.inspect(rev,String(old),'false',String(full));
    await Promise.resolve();
    const p=inspect();
    check(p.state==='batch','batch '+mode+' '+p.state);
    const rows=p.items.map(x=>({...x,label:x.value.includes('€')?'≈ 123 456,07 CAD':'≈ 2 098,35 ₽'}));
    const result=api.insert(p.doc,JSON.stringify(rows),mode,old?'large':'small','#FFFFFF',p.ticket);
    check(!result.more && result.shown===result.converted && !result.insertFailed,'retention '+JSON.stringify(result));
    await Promise.resolve();
    check(inspect().state==='unchanged','idle');
    const all=[...main.querySelectorAll(marker)];
    check(all.length===main.querySelectorAll('section').length*(old?2:1),'lost or duplicate note '+all.length);
    for(const n of all) {
      const expected=mode==='below' || n.closest('.tight') || (mode==='auto' && n.closest('.search_result_row,.wishlist_row,.bundle_package_item'))?'below':'beside';
      check(n.dataset.konlyutPlacement===expected && rect(n).width>0 && rect(n).height>0,'direction '+mode+' '+n.closest('section').className);
    }
    const badges=[...main.querySelectorAll('section .discount_pct')];
    check(badges.length===main.querySelectorAll('section').length,'duplicate badge');
    for(const badge of badges)centered(badge);
    const sheet=document.querySelector('style[data-konlyut-steam-prices]').sheet;
    const rule=[...sheet.cssRules].find(r=>r.selectorText?.includes('.discount_pct:has('));
    check(rule && rule.style.length===2,'missing scoped rule');
    const original=rule.style.cssText;
    const before=JSON.stringify(geometry());
    rule.style.cssText='';
    check(JSON.stringify(geometry())===before,'badge or neighbour moved');
    if(mode==='below' && badges[0].closest('.search_discount_block')) {
      const first=badges[0];
      check(rect(first).top+rect(first).height/2-textBox(first).top-textBox(first).height/2>5,'fixture did not reproduce');
    }
    rule.style.cssText=original;
  }
  for(const full of [false,true]) {
    main.innerHTML=catalog+row('game_area_dlc_row','discount_block_inline','-5%','7,95€')+
      row('sale_capsule','discount_block_large','-90%','90 USD')+
      row('game_area_purchase_game','game_purchase_discount dual','-68%','55 USD')+
      row('game_area_purchase_game','game_purchase_discount','-70%','15 USD')+
      row('bundle_package_item','tab_item_discount','-15%','55 USD')+
      row('wishlist_row','','-20%','18 USD');
    const html=main.innerHTML,first=main.querySelector('.discount_pct');
    const initial=JSON.stringify(geometry());
    centered(first);
    for(const mode of ['auto','beside','below']) {
      await render(full,mode,false);
      await render(full,mode,true);
      check(first===main.querySelector('.discount_pct') && first.textContent==='-35%','original discount');
    }
    api.remove();
    check(main.innerHTML===html && initial===JSON.stringify(geometry()),'cleanup');
    main.innerHTML=catalog;
    await render(full,'auto',false);
    for(const zoom of ['1.25','0.9','1']) {
      main.style.zoom=zoom;
      main.style.width=zoom==='1.25'?'510px':'700px';
      window.dispatchEvent(new Event('resize'));
      await render(full,'auto',false,false);
    }
    main.querySelector('.discount_final_price').firstChild.data='21,90€';
    await render(full,'auto',false,false);
    check(main.querySelector(marker).textContent.includes('CAD'),'changed amount');
    main.insertAdjacentHTML('beforeend',row('search_result_row search_discount_and_price tight','search_discount_block','-75%','12 USD'));
    await render(full,'auto',false,false);
    await render(full,'beside',false);
    const badge=main.querySelector('.discount_pct');
    badge.style.backgroundColor='rgb(5, 65, 12)';
    main.querySelector(marker).remove();
    check(getComputedStyle(badge).alignContent==='normal','unrelated marker kept rule alive');
    api.remove();
    check(badge.style.backgroundColor==='rgb(5, 65, 12)' && !main.querySelector(marker),'Steam change lost');
    main.innerHTML=catalog;
    await render(full,'below',false);
    api.remove();
    check(!document.querySelector('style[data-konlyut-steam-prices]'),'style leaked');
  }
  document.body.classList.add('v7');
  main.innerHTML=row('store_capsule','discount_block_inline','-45%','10 USD')+
    row('tab_item','discount_block_inline','-65%','12 USD');
  await render(true,'below',false);
  check(getComputedStyle(main.querySelector('.discount_pct')).alignContent==='normal','home override');
  api.remove();document.body.classList.remove('v7');
  main.innerHTML='<article class="StoreSalePriceWidgetContainer Discounted"><div class="StoreSaleDiscountBox">-25%</div><div class="discount_prices"><div class="discount_original_price">20 USD</div><div class="discount_final_price">15 USD</div></div></article>';
  const widget=main.querySelector('.StoreSaleDiscountBox');
  const probe=api.inspect('widget','false','false','true');
  api.insert(probe.doc,JSON.stringify(probe.items.map(x=>({...x,label:'≈ 12 €'}))),'below','small','#FFFFFF',probe.ticket);
  check(main.querySelectorAll(marker).length===1 && widget.style.length===0,'widget');
  centered(widget);
  api.remove();skin.remove();main.innerHTML='';main.className='';main.removeAttribute('style');
  return {measurements,maxError};
}
