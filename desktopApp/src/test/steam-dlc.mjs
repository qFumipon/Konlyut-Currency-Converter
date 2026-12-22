// Offline models of Steam's game-specific DLC list and public curator browser.
// No game names, tab labels or example IDs are passed to the classifier.
export async function testDlc(source) {
  const loc={origin:'https://store.steampowered.com'};
  const api=Function('location','return ('+source+')')(loc);
  const main=document.querySelector('main');
  const marker='[data-konlyut-price-v1]';
  const notes=()=>[...main.querySelectorAll(marker)];
  const check=(ok,name)=>{if(!ok)throw Error('DLC '+loc.pathname+' '+name);};
  const go=path=>{api.remove();loc.pathname=loc.href=path;scrollTo(0,0);};
  const prices=(current,old='')=>'<div class="discount_block discount_block_inline">'+
    (old?'<div class="discount_pct">-50%</div>':'')+'<div class="discount_prices" aria-hidden="true">'+
    (old?'<div class="discount_original_price">'+old+'</div>':'')+
    (current?'<div class="discount_final_price">'+current+'</div>':'')+'</div></div>';
  const listItem=(price,highlight=false)=>'<a class="game_area_dlc_row'+(highlight?' dlc_highlight':'')+
    '" data-ds-appid="555">'+(highlight?'<div class="capsule_container"><img class="capsule" alt="DLC"></div>':'')+
    '<div class="game_area_dlc_name">Expansion 2026</div><div class="game_area_dlc_price">'+price+'</div></a>';
  const card=(price)=>'<div class="recommendation" role="button"><div>'+
    '<a class="store_capsule price_inline" data-ds-appid="456" href="/app/456/">'+
    '<div class="capsule"></div>'+price+'</a></div><a class="recommendation_link">'+
    '<div class="recommendation_midcol">2025-11-27 · 12 345 followers · 80%</div></a></div>';
  let steps=0;
  async function render(full,mode,old,count) {
    // Keep settings stable across tab changes, filtering and incremental loads.
    const rev=[mode,old,full].join('/');
    const probe=()=>api.inspect(rev,String(old),'false',String(full));
    await Promise.resolve();
    for(let i=0;i<10;i++) {
      const p=probe();
      check(p.kind===loc.pathname.split('/')[1] && p.state==='batch','batch '+p.state);
      const rows=p.items.map(x=>{
        check(['10 USD','20 USD','125 руб.','15,90€','900₸'].includes(x.value),'non-price '+x.value);
        check(x.previous===(x.value==='20 USD'),'price role');
        return {...x,label:'≈ '+x.value};
      });
      const result=api.insert(p.doc,JSON.stringify(rows),mode,'small','#FFFFFF',p.ticket);
      // Changing the filter or disabling previous prices also prunes obsolete notes.
      // Full Page also includes reused conversions in the processed batch.
      check(result.state==='processed' && result.shown===result.converted &&
        result.shown>=rows.length && !result.insertFailed,
        'insert '+JSON.stringify(result));
      if(!result.more)break;
    }
    await Promise.resolve();
    check(probe().state==='unchanged','idle');
    const all=notes();
    check(all.length===count && new Set(all.map(n=>n.parentNode)).size===count,'retained '+all.length+'/'+count);
    for(const n of all){
      check(n.isConnected && n.getBoundingClientRect().width>0 && n.getBoundingClientRect().height>0,'empty');
      check(n.dataset.konlyutPlacement===(mode==='below'?'below':'beside'),'placement '+mode);
    }
    if(count && mode==='auto')check(api.tracePrices(String(old)).rows.some(x=>
      x.noteInView && x.structure==='dlc' && x.direction==='beside'),'trace');
    steps++;
  }
  for(const full of [false,true]) {
    go('/app/987654321/Test/');
    main.innerHTML='<div class="game_area_dlc_section"><div class="game_area_dlc_list">'+
      listItem(prices('10 USD','20 USD'),true)+listItem('125 руб.')+
      '<div hidden>'+listItem(prices('15,90€'))+'</div></div></div>';
    const baseline=main.innerHTML;
    for(const mode of ['auto','beside','below'])await render(full,mode,false,2);
    await render(full,'auto',true,3);
    const more=main.querySelector('[hidden]');
    more.hidden=false;
    await render(full,'auto',true,4);
    check(main.querySelector('.dlc_highlight .discount_original_price '+marker),'highlight previous');
    more.hidden=true;
    api.remove();check(main.innerHTML===baseline,'restore list');
    const routes=['/dlc/227300/Euro_Truck_Simulator_2/','/dlc/270880/American_Truck_Simulator/',
      '/dlc/281990/Stellaris/','/dlc/227300/','/dlc/270880','/dlc/987654321/Any_Name-42/'];
    for(const [index,path] of routes.entries()){
      go(path);
      main.innerHTML='<h1>Дополнительный контент</h1><div id="RecommendationsRows"></div>';
      const list=main.lastElementChild;
      const discounted=card(prices('10 USD','20 USD'));
      const plain=card(prices('125 руб.'));
      const pending=card(prices(''))+card(prices('Coming soon'))+card(prices('Бесплатно'));
      const tabs=[['topsellers',plain+discounted,2],['newreleases',card(prices('15,90€')),1],
        ['upcoming',pending,0],['discounted',discounted,1]];
      if(index===routes.length-1)tabs.splice(2,1);
      for(const [tab,html,n] of tabs){
        main.firstElementChild.textContent=index%2?'Downloadable Content For 123':'Новое название';
        list.innerHTML=html;
        const before=list.innerHTML;
        await render(full,'auto',false,n);
        if(tab==='upcoming'){
          list.insertAdjacentHTML('beforeend',card(prices('900₸')));
          await render(full,'auto',false,1);
          list.lastElementChild.remove();
        }
        if(tab==='discounted')await render(full,'auto',true,2);
        if(tab==='topsellers'){
          for(const mode of ['below','beside'])await render(full,mode,true,3);
          await render(full,'auto',false,2);
          list.firstElementChild.hidden=true;await render(full,'auto',false,1);
          list.firstElementChild.hidden=false;await render(full,'auto',false,2);
          api.remove();check(list.innerHTML===before,'hide');
          await render(full,'auto',false,2);
        }
        if(tab==='newreleases'){
          api.remove();
          list.innerHTML=html;
          await render(full,'auto',false,1);
        }
        check(list.querySelectorAll('button '+marker+',.recommendation_midcol '+marker+',.discount_pct '+marker).length===0,'metadata');
      }
      api.remove();
      list.innerHTML=plain+'<div style="height:1500px"></div>'+discounted;
      await render(full,'auto',false,full?2:1);
      const first=notes()[0];
      scrollTo(0,document.body.scrollHeight);
      window.dispatchEvent(new Event('scroll'));
      await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)));
      if(full)check(api.inspect('auto/false/true','false','false','true').state==='unchanged' &&
        first.isConnected && notes().length===2,'scroll retained');
      else {await render(false,'auto',false,1);check(!first.isConnected,'viewport moved');}
      api.remove();
      check(!notes().length && !main.querySelector('[data-konlyut-price-host]'),'cleanup');
    }
    go('/dlc/987654321/');
    const field=prices('10 USD');
    main.innerHTML='<div id="RecommendationsRows">'+card('<button>'+field+'</button>')+
      card('<div role="button">'+field+'</div>')+card('<div role="dialog">'+field+'</div>')+
      '<div role="button" class="recommendation">'+field+'</div></div>'+card(field);
    await render(full,'auto',false,0);
    go('/search/');
    main.innerHTML='<div id="RecommendationsRows">'+card(field)+'</div>';
    await render(full,'auto',false,0);
  }
  api.remove();main.innerHTML='';
  return {dlcChecks:steps};
}
