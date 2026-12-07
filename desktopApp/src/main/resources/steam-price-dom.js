(() => {
  const marker = '[data-konlyut-price-v1="1"]';
  const scriptBuild = '4.10.1';
  const slot = Symbol.for('konlyut.store.prices.v4.10.1');
  const legacySlots = ['4.1','4.2','4.3','4.4','4.5','4.6','4.7','4.8','4.9','4.10'].map(v=>Symbol.for('konlyut.store.prices.v'+v));
  const route = /^(?:\/|\/(?:app|sub|bundle|dlc)\/[1-9]\d*(?:\/[\w%-]+)?\/?|\/wishlist(?:\/(?:id\/[A-Za-z0-9_-]+|profiles\/[0-9]+))?\/?|\/(?:search|specials|explore|recommended|charts|genre|category|tags|sale)(?:\/[\w%-]+){0,3}\/?)$/i;
  const allowed = () => window === window.top && !/%(?:2[ef]|5c|25|0[0-9a-f])/i.test(location.pathname) && location.origin === 'https://store.steampowered.com' && route.test(location.pathname);
  const scopes = '.game_area_purchase_game,#dlc_purchase_action,#game_area_purchase,.search_result_row,.sale_capsule,.store_capsule,.tab_row_item,.tab_item,.cluster_capsule,.dailydeal,.recommendation,.home_area_spotlight,.game_area_dlc_row,.bundle_package_item,.store_horizontal_autoslider,.capsule,.main_capsule,.store_main_capsule,.StoreSalePriceWidgetContainer,#search_resultsRows,.wishlist_row';
  const known = '.discount_final_price,.discount_original_price,.bundle_final_price_with_dailydiscount,.game_purchase_price,.search_price,.tab_item_price,.game_area_dlc_price';
  const regions = '.game_purchase_action_bg,.discount_prices,.main_cap_discount,.StoreSalePriceWidgetContainer,[itemprop="price"],[data-price-final],[data-price],[class*="price" i]';
  const product = '[data-ds-appid],[data-ds-packageid],[data-ds-bundleid],[itemtype$="/Offer"],.community_recommendation_capsule,.community_recommendation_app';
  const link = 'a[href^="/app/"],a[href^="/sub/"],a[href^="/bundle/"],a[href^="https://store.steampowered.com/"],a[href^="//store.steampowered.com/"]';
  const selected = '.game_area_purchase_game_dropdown_panel > .game_area_purchase_game_dropdown_selection > span';
  const saleWidget = '.StoreSalePriceWidgetContainer';
  const promotions = '[data-featuretarget="discounts-and-events"]';
  const cardBar = '.CapsuleBottomBar';
  const singlePrice = '.home_content.single .discount_block_ctn';
  const modal = '.ModalOverlayContent,[role="dialog"],dialog';
  const tracked = [known,regions,product,link,selected,singlePrice].join(',');
  const excluded = marker + ',.discount_aria_label,.sr-only,.visually-hidden,script,style,input,button,select,option,.discount_pct,.bundle_base_discount,.StoreSaleDiscountBox,nav,header,footer,.game_purchase_subscription,[class*="wallet" i],#game_area_description,.game_description_section,.game_description_snippet,.game_purchase_description,.game_area_purchase_game_dropdown_description,.product_description,.community_recommendations_block,blockquote,.review_box,.review_content,.user_review,.review,[itemprop="review"],[itemprop="reviewBody"],[itemprop="description"],[class*="review_text" i],[class*="review_body" i],.commentthread_area,.recommendation_reason,.single_header_ctn,.single_buttonbar,.header_inline,.game_area_purchase_game_dropdown_menu_container,[class*="price_filter" i],[class*="PriceFilter"],[class*="price_range" i],.search_filters,#global_actions,.btn_addtocart,[class*="cart" i]';
  const purchase = '.game_purchase_action,.game_purchase_action_bg,#dlc_purchase_action';
  const safeHost = /^(DIV|SPAN|B|STRONG|EM|SMALL|INS|DEL|S|STRIKE|P|TD|DD|LABEL|A)$/;
  const productPath = /^\/(?:app|sub|bundle)\/\d+(?:\/|$)/;
  const styleSelector = 'style[data-konlyut-steam-prices]';
  const pageKey = () => location.href;
  function pageKind() {
    const section = location.pathname.split('/')[1].toLowerCase();
    return section || 'home';
  }
  function context(state, s, reason) {
    return {state,kind:pageKind(),doc:s?.doc ?? null,ready:document.readyState,reason,
      scriptBuild,retired:s?.retired ?? 0};
  }
  const layoutStamp = () => [scrollX,scrollY,innerWidth,innerHeight].join('/');
  const box = el => el.getBoundingClientRect();
  const intersects = (a,b) => a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top;
  const number = String.raw`[0-9][0-9\s.,'’]*`;
  const currency = String.raw`(?:\p{Sc}|[\p{L}./\p{Sc}]{1,24})(?:[ \t]+[\p{L}.]{1,20}){0,2}`;
  const money = new RegExp(String.raw`^(?:${currency}\s*${number}(?:\s+[A-Za-z]{3})?|${number}\s*${currency})(?:\s*[–—-]\s*(?:${currency}\s*)?${number}(?:\s*${currency})?)?(?:\s*/\s*[\p{L}.]{1,14})?$`,'u');
  // In an opaque product card require a complete monetary string. ISO codes
  // and regional spellings are evidence of money, not a choice between currencies.
  let isoCodes;
  function currencyToken(part) {
    if (regionalToken.test(part)) return true;
    if (!/^[a-z]{3}$/i.test(part)) return false;
    if (typeof Intl.supportedValuesOf!=='function') return /^[A-Z]{3}$/.test(part);
    isoCodes ??= new Set(Intl.supportedValuesOf('currency'));
    return isoCodes.has(part.toUpperCase());
  }
  const regionalToken=/^(?:\p{Sc}|[A-Z]{1,3}\p{Sc}|\p{Sc}[A-Z]{1,3}|(?:бел\.\s*)?руб\.?|грн\.?|тг\.?|zł|kr|Rp|RM|KD|QR|SR|P|R|S\/\.?)$/iu;
  function monetary(value) {
    if (!money.test(value) || value.length>96) return false;
    const amount=value.replace(/\s*\/\s*(?:mo\.?|month|year|week|мес\.?|месяц|год|нед\.?)$/iu,'');
    const parts=amount.split(/[0-9][0-9\s.,'’]*|[–—-]/u).map(part=>part.trim()).filter(Boolean);
    return parts.length>0 && parts.every(currencyToken);
  }
  const localCss = `
    [data-konlyut-price-host]:has(> ${marker}) {
      height: auto !important; min-width: 0;
    }
    [data-konlyut-price-host="inline"]:has(> ${marker}) { display: inline-block; }
    ${marker} {
      display: inline-block; vertical-align: baseline; margin-inline-start: 10px;
      white-space: nowrap; line-height: 1.15; font-family: inherit; background: transparent;
      pointer-events: none;
    }
    ${marker}[data-konlyut-placement="below"] {
      display: block; width: auto; margin-inline-start: 0; margin-block-start: 3px;
    }
    ${marker}[data-konlyut-placement="below"][data-konlyut-previous="false"] {
      padding-block-end: 4px;
    }
    .game_purchase_action_bg .game_purchase_price > ${marker}[data-konlyut-placement="below"] {
      padding-block-end: 0;
    }
    [data-konlyut-price-host]:has(> ${marker}[data-konlyut-placement="below"]) {
      text-align: end; line-height: 1.15;
    }
    [data-konlyut-price-host="flex"]:has(> ${marker}[data-konlyut-placement="below"]) {
      flex-direction: column; align-items: flex-end;
    }
    .game_purchase_action_bg:has(${marker}),#dlc_purchase_action:has(${marker}) {
      display: inline-flex !important; align-items: center; flex-wrap: nowrap;
      height: auto !important; min-height: 34px; min-width: 0; max-width: 100%; box-sizing: border-box;
    }
    .game_purchase_action_bg:has(${marker}) > .btn_addtocart {
      float: none !important; flex: 0 0 auto; align-self: center;
    }
    .game_purchase_action_bg .game_purchase_price:has(> ${marker}[data-konlyut-placement="below"]) {
      padding-block: 4px; min-height: 26px; align-content: center;
    }
    .game_purchase_discount:has(${marker}),.game_purchase_discount .discount_prices:has(${marker}) {
      height: auto !important;
    }
    .discount_prices:has(> [data-konlyut-price-host] > ${marker}[data-konlyut-placement="below"]) {
      height: auto !important; overflow: visible;
    }
    .search_discount_and_price .discount_block:not(.no_discount):has(${marker}) {
      height: auto; min-height: 32px;
    }
    .tab_item_price:has(${marker}),.tab_item_purchase:has(${marker}),.tab_item_capsule_purchase:has(${marker}) {
      height: auto !important; min-width: 0;
    }
    .game_area_purchase_game_dropdown_right_panel:has(${marker}) { height: auto; min-height: 40px; }
    .game_area_purchase_game_dropdown_panel:has(> ${marker}) {
      float: none; display: inline-flex; align-items: center;
    }
    .game_area_purchase_game_dropdown_panel:has(> ${marker}[data-konlyut-placement="below"]) {
      flex-direction: column; align-items: flex-end;
    }
    .game_area_purchase_game_dropdown_panel > ${marker} { margin-inline-end: .625rem; }
    .game_area_purchase_game_dropdown_panel > ${marker}[data-konlyut-placement="below"] {
      text-align: end; margin-block-end: 3px;
    }
    .StoreSalePriceWidgetContainer:has(${marker}[data-konlyut-placement="below"]) {
      height: auto !important;
    }
    .carousel__slider .CapsuleBottomBar:has(${marker}[data-konlyut-placement="below"]) {
      height: auto !important; min-height: 38px;
    }
    .carousel__slider:has(.CapsuleBottomBar ${marker}[data-konlyut-placement="below"]) {
      min-block-size: max-content;
    }
    [data-konlyut-price-host]:has(> ${marker}[data-konlyut-separate-strike]) {
      display: grid !important; grid-template-columns: max-content max-content;
      align-items: baseline; justify-items: end; align-content: center; column-gap: 10px;
    }
    ${marker}[data-konlyut-separate-strike] { margin-inline-start: 0; }
    ${marker}[data-konlyut-separate-strike] ~ * { grid-column: 1 / -1; }
    [data-konlyut-price-host]:has(> ${marker}[data-konlyut-separate-strike][data-konlyut-placement="below"]) {
      grid-template-columns: max-content;
    }
  `;

  function rendered(el) {
    const css = getComputedStyle(el);
    return css.display !== 'none' && css.visibility === 'visible' && css.contentVisibility !== 'hidden' && +css.opacity > 0;
  }
  function outsidePriceControl(el) {
    // Steam also uses role=button on clickable product cards. Only the
    // rendered price lane of those cards is relevant here.
    if (el.closest(saleWidget)) return false;
    return !!(el.closest(modal) || (el.closest('[role="button"]') &&
      !el.closest(singlePrice) && !el.matches(selected)));
  }

  function text(el) {
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT, {
      acceptNode(node) {
        const owner = node.parentElement;
        if (!owner || owner.closest(excluded) || (!el.matches(selected) && outsidePriceControl(owner))) return NodeFilter.FILTER_REJECT;
        for (let p = owner; p && p !== el; p = p.parentElement)
          if (!rendered(p)) return NodeFilter.FILTER_REJECT;
        return NodeFilter.FILTER_ACCEPT;
      }
    });
    let value = '';
    for (let node, seen=0; (node=walker.nextNode());) {
      value += node.textContent;
      if (value.length > 120 || ++seen > 35) return '';
    }
    return value.trim().replace(/\s+/g,' ');
  }
  function productKey(anchor) {
    if (!anchor?.matches(link) || anchor.closest(excluded)) return null;
    try {
      const url=new URL(anchor.getAttribute('href'),'https://store.steampowered.com');
      return url.origin==='https://store.steampowered.com' ? url.pathname.match(productPath)?.[0].replace(/\/$/,'') : null;
    } catch { return null; }
  }

  function singleProduct(container) {
    const anchors=container.querySelectorAll(link);
    if (!anchors.length || anchors.length>8) return false;
    return new Set(Array.from(anchors,productKey).filter(Boolean)).size===1;
  }

  function productFrame(anchor) {
    const parent=anchor.parentElement;
    if (!parent || parent.children.length<2 || parent.children.length>8 ||
        parent.matches('body,main,section,nav,header,footer,[role="main"]')) return anchor;
    return singleProduct(parent) ? parent : anchor;
  }

  function offer(el, findNearby) {
    if (el.closest(excluded) || outsidePriceControl(el)) return null;
    const single=el.closest(singlePrice);
    if (single) return single;
    const trusted=el.closest(scopes+','+product);
    if (trusted) return trusted;
    const anchor=el.closest('a[href]');
    if (productKey(anchor)) return anchor;
    if (!findNearby) return null;
    // A heading or image link may be a sibling of the price. Look only within
    // a small single-product container and never use a page-wide list as evidence.
    for (let p=el.parentElement, depth=0; p && depth<4; p=p.parentElement, depth++) {
      if (p.matches('body,main,section,nav,form,header,footer,[role="main"]')) break;
      const anchors=p.querySelectorAll(link);
      if (anchors.length) return singleProduct(p) ? p : null;
    }
    return null;
  }

  function priceText(el) {
    const value=text(el);
    return el.matches(selected) ? value.match(/\s[-–—]\s([^–—-]+)$/u)?.[1]?.trim() || '' : value;
  }

  function offerCurrency(el) {
    const offer=el.closest('[itemtype$="/Offer"]');
    const codes=[el.getAttribute('data-currency-code'),el.getAttribute('data-currency')];
    if (offer) for (const meta of offer.querySelectorAll('meta[itemprop="priceCurrency"][content]')) {
      if (meta.closest('[itemtype$="/Offer"]')===offer) codes.push(meta.getAttribute('content'));
      if (codes.length>8) return null;
    }
    const distinct=[...new Set(codes.filter(code=>/^[A-Z]{3}$/.test(code || '')))];
    return distinct.length===1 ? distinct[0] : null;
  }

  function visibility(el, cache) {
    const rect=box(el);
    if (rect.width && rect.height && (rect.right<=0 || rect.left>=innerWidth || rect.bottom<=0 || rect.top>=innerHeight))
      return 'offscreen';
    let minX=rect.left,maxX=rect.right,minY=rect.top,maxY=rect.bottom;
    for (let p=el; p && p!==document.documentElement; p=p.parentElement) {
      let state=cache.get(p);
      if (!state) {
        const css=getComputedStyle(p);
        // Steam's drawn price can be aria-hidden because an adjacent
        // live label provides the same price to a screen reader.
        state={inactive:p.matches('[inert]') ||
          (p.matches('[aria-hidden="true"]') && !p.matches(known+',.discount_prices,.discount_block')),
          hidden:css.display==='none' || css.visibility!=='visible' || css.contentVisibility==='hidden' || +css.opacity===0,
          x:/^(hidden|clip|auto|scroll)$/.test(css.overflowX),y:/^(hidden|clip|auto|scroll)$/.test(css.overflowY)};
        if (state.x || state.y) state.rect=box(p);
        cache.set(p,state);
      }
      if (state.inactive) return 'inactive';
      if (state.hidden) return 'hidden';
      if (p===el || !state.rect) continue;
      if (state.x) { minX=Math.max(minX,state.rect.left); maxX=Math.min(maxX,state.rect.right); }
      if (state.y) { minY=Math.max(minY,state.rect.top); maxY=Math.min(maxY,state.rect.bottom); }
      if (maxX<=minX || maxY<=minY) return 'clipped';
    }
    if (!rect.width || !rect.height) return 'hidden';
    return maxX>0 && minX<innerWidth && maxY>0 && minY<innerHeight ? 'visible' : 'offscreen';
  }

  function indexTree(s, root) {
    if (root.nodeType!==1 || root.closest(excluded)) return;
    if (root.matches(tracked)) s.index.add(root);
    for (const el of root.querySelectorAll(tracked)) s.index.add(el);
  }

  function promotionGroup(el) {
    if (!el.closest(promotions)) return null;
    // The promotions module uses a separate inline price component. Its
    // price pair and percent badge are siblings within one small price row.
    for (let lane=el.parentElement, depth=0; lane && depth<3; lane=lane.parentElement, depth++) {
      const amounts=[...lane.children].filter(n=>!n.matches(marker));
      if (amounts.length!==2 || !lane.parentElement || lane.parentElement.children.length>3) continue;
      if (!amounts.every(n=>money.test(priceText(n)))) continue;
      if ([...lane.parentElement.children].some(n=>n!==lane && /^[-−]\d{1,3}\s*%$/.test(text(n))))
        return lane;
    }
    return null;
  }

  function crossedPrice(el, group, usePseudo) {
    for (let node=el, depth=0; node && node!==group && depth<4; node=node.parentElement, depth++) {
      if (node.matches('.discount_original_price,del,s,strike,[data-price-role="original"]') ||
          getComputedStyle(node).textDecorationLine.includes('line-through')) return {previous:true};
      if (usePseudo && ['::before','::after'].some(pseudo=>{
        const style=getComputedStyle(node,pseudo);
        // Valve also draws a line through the original with an empty
        // absolutely-positioned pseudo-element and a centered border.
        if (style.content!=='""' || style.position!=='absolute' || style.borderBottomStyle==='none' ||
            !parseFloat(style.borderBottomWidth)) return false;
        const height=box(node).height, top=parseFloat(style.top);
        return height>0 && top>=height*.35 && top<=height*.65;
      })) return {previous:true,lineAnchor:node};
      if (!group && depth>=1) break;
    }
    return {previous:false};
  }

  function classifyPrices(matches) {
    const discountedWidgets=new Map();
    for (const [el,entry] of matches) {
      const widget=el.closest(saleWidget);
      const promotion=widget ? null : promotionGroup(el);
      const group=widget || promotion || el.closest('.discount_prices,.discount_block');
      // When both amounts are monetary text and a discount has been
      // confirmed, the companion amount need not be inside the viewport.
      if (widget && !discountedWidgets.has(widget)) {
        // A bundle-only badge can be neutral and omit the Discounted class.
        // Price text intentionally excludes badges, so read this marker separately.
        const hasBadge=widget.matches('.Discounted') || [...widget.children].some(badge=>
          rendered(badge) && /^[-−]\d{1,3}\s*%$/.test(badge.textContent.trim()));
        discountedWidgets.set(widget,hasBadge);
      }
      const discounted=!!(promotion || discountedWidgets.get(widget));
      Object.assign(entry,crossedPrice(el,group,discounted));
      if (promotion) entry.priceLane=promotion;
      if (!discounted || entry.previous || el.matches('.discount_final_price,[data-price-role="current"]')) continue;
      let pair=null;
      for (let node=el; node && node!==group; node=node.parentElement) {
        const parent=node.parentElement;
        const prices=[...parent.children].filter(n=>!n.matches(marker));
        if (prices.length===2 && prices.every(n=>money.test(priceText(n)))) {
          pair={first:prices[0],sibling:prices.find(price=>price!==node),node};
          break;
        }
      }
      if (pair) {
        entry.previous=pair.first===pair.node && !crossedPrice(pair.sibling,group,true).previous;
      } else entry.uncertain=true;
    }
  }

  function collect(s) {
    const started=performance.now();
    const matches=new Map(), parentsOfMatches=new Set(), seeds=[], productSeeds=[];
    const skips={outsideArea:0,excluded:0,hidden:0,inactive:0,offscreen:0,clipped:0,unreadable:0,duplicate:0};
    const scan={known:0,regions:0,areas:0,fallbackRan:false,fallbackVisited:0,accepted:0,
      seedOutside:0,seedOffscreen:0,seedHidden:0,seedInactive:0,seedClipped:0,seedExcluded:0,
      indexed:0,reindexed:s.reindex.size,discoveryUs:0};
    for (const root of s.reindex) if (root.isConnected) indexTree(s,root);
    s.reindex.clear();
    const visibilityStyles=new WeakMap(), visibilityResults=new WeakMap(), offers=new Set();
    function visibleState(el) {
      if (!visibilityResults.has(el)) visibilityResults.set(el,visibility(el,visibilityStyles));
      return visibilityResults.get(el);
    }
    function candidate(el, fast, scope, priceRegion=true) {
      if (matches.size>=200 || matches.has(el) || !safeHost.test(el.tagName)) return;
      if (el.closest(excluded)) { if (fast) skips.excluded++; return; }
      if (!scope) { if (fast) skips.outsideArea++; return; }
      offers.add(scope);
      const state=visibleState(el);
      if (state!=='visible') { if (fast) skips[state]++; return; }
      if (el.querySelector(known+',del,s,strike,[data-price-role="original"],button,select,.discount_pct,.StoreSaleDiscountBox') ||
          parentsOfMatches.has(el)) {
        if (fast) skips.duplicate++;
        return;
      }
      if (!priceRegion && el.matches('p')) return;
      const value=priceText(el);
      if (!priceRegion && !monetary(value)) return;
      if (!value || !/\d/.test(value) || /%/.test(value) || ((!fast || el.matches(selected)) && !money.test(value))) {
        if (fast) skips.unreadable++;
        return;
      }
      matches.set(el,{value,previous:false,fallback:!fast});
      for (let p=el.parentElement; p; p=p.parentElement) parentsOfMatches.add(p);
    }
    for (const el of s.index) {
      if (!el.isConnected || !el.matches(tracked)) { s.index.delete(el); continue; }
      if (el.matches(known+','+selected)) {
        scan.known++;
        candidate(el,true,offer(el,true));
      }
      if (el.matches(regions+','+singlePrice)) seeds.push([el,true]);
      else if (el.matches(product)) productSeeds.push([el,false]);
      else if (productKey(el)) productSeeds.push([productFrame(el),false]);
    }
    scan.indexed=s.index.size;
    scan.regions=seeds.length+productSeeds.length;
    const explored=new Set();
    function hasMatchedParent(el) {
      for (let p=el; p; p=p.parentElement) if(matches.has(p)) return true;
      return false;
    }
    // Price regions come first. Product links and offer metadata also support
    // unfamiliar price markup within a bounded subtree.
    for (const [region,priceRegion] of [...seeds,...productSeeds]) {
      if (matches.size>=200) break;
      scan.fallbackRan=true;
      if (region.closest(excluded)) { scan.seedExcluded++; continue; }
      const scope=offer(region,priceRegion) || (!priceRegion && singleProduct(region) ? region : null);
      if (!scope) { scan.seedOutside++; continue; }
      offers.add(scope);
      const state=visibleState(region);
      if (state!=='visible') { scan['seed'+state[0].toUpperCase()+state.slice(1)]++; continue; }
      const queue=[region];
      for (let i=0; i<queue.length && matches.size<200; i++) {
        const el=queue[i];
        if (explored.has(el) || hasMatchedParent(el) || el.closest(excluded) ||
            outsidePriceControl(el) || el.matches('h1,h2,h3,h4,h5,h6,aside,form,video,img,svg') ||
            visibleState(el)!=='visible') continue;
        explored.add(el);
        scan.fallbackVisited++;
        if (el!==scope || priceRegion) candidate(el,false,scope,priceRegion);
        if (!matches.has(el)) for (const child of el.children) {
          if (queue.length>=72) break;
          queue.push(child);
        }
      }
    }
    for (const el of matches.keys()) for (let p=el.parentElement; p; p=p.parentElement) if (matches.has(p)) {
      matches.delete(el); skips.duplicate++; break;
    }
    classifyPrices(matches);
    scan.areas=offers.size;
    scan.accepted=matches.size;
    scan.discoveryUs=Math.round((performance.now()-started)*1000);
    return {matches,skips,scan};
  }

  function removeNote(s,el) {
    const note=s.notes.get(el), host=note?.parentElement;
    note?.remove();
    s.notes.delete(el);
    if (!host?.querySelector(':scope > '+marker)) host?.removeAttribute('data-konlyut-price-host');
  }
  function removeOwned() {
    document.querySelectorAll(marker+','+styleSelector).forEach(n=>n.remove());
    document.querySelectorAll('[data-konlyut-price-host]').forEach(n=>n.removeAttribute('data-konlyut-price-host'));
  }
  function clear(s) {
    if (!s || window[slot]!==s) return;
    delete window[slot];
    s.observer.disconnect();
    s.abort.abort();
    s.wake?.();
    s.notes.forEach((_,el)=>removeNote(s,el));
    s.style?.remove();
  }
  function retireLegacy() {
    let count=0;
    for (const key of legacySlots) {
      const old=window[key];
      if (!old || !(old.observer instanceof MutationObserver) || !(old.abort instanceof AbortController)) continue;
      delete window[key];
      old.observer.disconnect();
      old.abort.abort();
      old.wake?.();
      count++;
    }
    return count;
  }
  function session() {
    let s=window[slot];
    const sameDocument=s?.url===pageKey() && s.body===document.body;
    const replaced=retireLegacy();
    if (sameDocument && !replaced) return s;
    const retired=replaced+(sameDocument?s.retired:0);
    clear(s);
    removeOwned();
    s={url:pageKey(),body:document.body,doc:crypto.randomUUID(),pending:true,nodes:new Map(),notes:new Map(),
      dirty:true,reason:'document',changedAt:performance.now(),abort:new AbortController(),retired,
      index:new Set(),reindex:new Set([document.body])};
    function dirty(reason) {
      if (!allowed() || s.url!==pageKey() || s.body!==document.body) { clear(s); return; }
      if (!s.dirty) { s.changedAt=performance.now(); s.reason=reason; }
      s.dirty=true;
      s.wake?.();
    }
    function relevant(el) {
      if (!el || el.closest(excluded) || el.closest('video,canvas,svg')) return false;
      if (el.closest(modal)) return !!(el.closest(saleWidget) || el.querySelector(saleWidget));
      for (let p=el, depth=0; p && depth<4; p=p.parentElement, depth++)
        if (s.results?.has(p)) return true;
      return !!(el.closest(tracked+','+scopes) || el.querySelector(tracked));
    }
    s.observer=new MutationObserver(changes => {
      if (s.url!==pageKey() || s.body!==document.body) { dirty('document'); return; }
      const affected=new Set();
      for (const c of changes) {
        const el=c.target.nodeType===1?c.target:c.target.parentElement;
        if (!el || el.closest(excluded) || el.closest('video,canvas,svg')) continue;
        if (c.type==='childList') {
          const nodes=[...c.addedNodes,...c.removedNodes];
          if (nodes.every(n=>n.nodeType===1 && n.matches(marker+','+styleSelector))) continue;
          for (const n of c.addedNodes) if (n.nodeType===1 && relevant(n)) s.reindex.add(n);
          if (!relevant(el) && !nodes.some(n=>n.nodeType===1 &&
              (n.matches(saleWidget+','+modal) || n.querySelector(saleWidget) ||
                (!el.closest(modal) && n.matches(tracked))))) continue;
        } else if (!relevant(el)) continue;
        if (el.matches(tracked)) s.index.add(el);
        affected.add(el);
      }
      if (!affected.size && !s.reindex.size) return;
      const changed=[...affected];
      for (const [el,n] of s.notes) {
        if (!el.isConnected || !n.isConnected ||
            (changed.some(node=>el.contains(node) || node.contains(el)) && priceText(el)!==n.dataset.expected))
          removeNote(s,el);
      }
      dirty('mutation');
    });
    s.observer.observe(document.documentElement,{subtree:true,childList:true,characterData:true,attributes:true,
      attributeFilter:['class','hidden','aria-hidden','inert','style','href','itemprop','data-ds-appid','data-ds-packageid',
        'data-ds-bundleid','data-price','data-price-final','data-currency','data-currency-code','content']});
    const options={passive:true,capture:true,signal:s.abort.signal};
    for (const event of ['scroll','resize','visibilitychange','pageshow','popstate','hashchange'])
      window.addEventListener(event,()=>dirty(event),options);
    for (const event of ['transitionend','animationend'])
      window.addEventListener(event,e=>{if (relevant(e.target)) dirty('slide');},options);
    window.addEventListener('pagehide',()=>clear(s),options);
    window[slot]=s;
    return s;
  }

  function inspect(revision,old) {
    if (!allowed()) return {state:'unsupported_page'};
    if (!document.body || document.readyState==='loading' || document.visibilityState==='hidden')
      return context('document_waiting',null,document.visibilityState==='hidden'?'hidden':'loading');
    const s=session(), view=layoutStamp();
    const includeOld=old==='true';
    if (!s.pending && !s.dirty && s.revision===revision && s.view===view && s.includeOld===includeOld)
      return context('unchanged',s,'unchanged');
    if (!includeOld) for (const [el,note] of s.notes) if (note.dataset.konlyutPrevious==='true') removeNote(s,el);
    s.includeOld=includeOld;
    const reason=s.dirty?s.reason:s.revision!==revision?'settings':s.view!==view?'viewport':'retry';
    s.pending=true; s.dirty=false; s.view=view; s.revision=revision; s.nodes.clear();
    const {matches,skips,scan}=collect(s), items=[];
    s.results=new WeakMap();
    for (const [el,entry] of matches) {
      const result=entry.uncertain?'uncertainRole':entry.previous && !s.includeOld?'previousDisabled':'notConverted';
      s.results.set(el,{result,value:entry.value,previous:entry.previous,fallback:entry.fallback});
      if (entry.uncertain || (entry.previous && !s.includeOld)) continue;
      const id=String(items.length);
      const currency=offerCurrency(el);
      s.results.get(el).id=id;
      s.nodes.set(id,{el,...entry,currency});
      const {value,previous,fallback}=entry;
      items.push({id,value,previous,fallback,currency});
    }
    return {...context('batch',s,reason),items,skips,scan,eventMs:Math.round(performance.now()-s.changedAt)};
  }

  function containerFor(el,lineAnchor,priceLane) {
    if (!el.isConnected || !offer(el,true)) return null;
    if (el.matches(selected)) {
      const panel=el.closest('.game_area_purchase_game_dropdown_panel');
      return {host:panel,container:panel,after:el.parentElement};
    }
    if (!safeHost.test(el.tagName) || el.querySelector('button,input,textarea,select') ||
        getComputedStyle(el).display==='contents') return null;
    const container=priceLane || el.closest('.game_purchase_action_bg,.discount_prices,.tab_item_price,.search_price,.game_area_dlc_price,'+saleWidget) || el;
    // Keep an ordinary shared widget's inner amount padding and alignment.
    if (el.matches(saleWidget) && el.children.length===1) {
      const amount=el.firstElementChild;
      if (safeHost.test(amount.tagName) && !amount.matches(excluded) && priceText(amount)===priceText(el))
        return {host:amount,container};
    }
    const pair=lineAnchor?.parentElement;
    if (pair && (pair!==container || priceLane) && container.contains(pair) && lineAnchor===pair.firstElementChild)
      return {host:pair,container,after:lineAnchor,separateStrike:true};
    return {host:el,container};
  }
  function placementState(note, host, priceContainer) {
    const r=box(note);
    if (!r.width || !r.height || !rendered(note)) return 'hidden';
    for (let el=host; el && el!==document.documentElement; el=el.parentElement) {
      if (!rendered(el)) return 'hidden';
      const style=getComputedStyle(el), clip=box(el);
      if ((style.overflowX!=='visible' && (r.left<clip.left-1 || r.right>clip.right+1)) ||
          (style.overflowY!=='visible' && (r.top<clip.top-1 || r.bottom>clip.bottom+1))) return 'clipped';
    }
    if (!priceContainer.contains(note)) return 'containerMissing';
    if (priceContainer !== host) {
      const rBox=box(priceContainer);
      if (r.left<rBox.left-1 || r.right>rBox.right+1 || r.top<rBox.top-1 || r.bottom>rBox.bottom+1) return 'clipped';
    }
    const lane=host.closest(purchase) || priceContainer;
    if ([...lane.querySelectorAll('button,.btn_addtocart,.discount_pct,.bundle_base_discount,.StoreSaleDiscountBox')].some(el=>intersects(r,box(el)))) return 'overlap';
    return '';
  }

  function tracePrices(old) {
    if (!allowed()) return {state:'unsupported_page'};
    const kind=pageKind();
    if (document.visibilityState==='hidden') return {state:'document_waiting'};
    const current=window[slot];
    const s=current?.url===pageKey() && current.body===document.body ? current : null;
    const cache=new WeakMap(), rows=[];
    const viewport={left:0,top:0,right:innerWidth,bottom:innerHeight};
    const classes=el=>[...el.classList].filter(c=>/^[A-Za-z0-9_-]{1,48}$/.test(c)).slice(0,6);
    const dimensions=r=>[r.x,r.y,r.width,r.height].map(Math.round);
    // Explicit, bounded sample of rendered offer lanes, independent of the last batch.
    // Product-only seeds may have opaque classes. Inspect short monetary leaves there.
    const visited=new Set(), candidates=new Set(s?.nodes ? [...s.nodes.values()].map(item=>item.el) : []);
    function addLane(lane, productOnly) {
      if (visited.has(lane) || lane.closest(excluded) || !intersects(box(lane),viewport)) return;
      visited.add(lane);
      const queue=[lane];
      for (let i=0;i<queue.length;i++) {
        const el=queue[i];
        if (el.closest(excluded) || el.matches('video,svg,form,aside,h1,h2,h3,h4,h5,h6')) continue;
        if (safeHost.test(el.tagName) && (!productOnly || !el.childElementCount)) candidates.add(el);
        for (const child of el.children) {
          if (queue.length>=72) break;
          queue.push(child);
        }
      }
    }
    for (const lane of document.querySelectorAll(known+','+regions+','+saleWidget+','+singlePrice+','+selected)) addLane(lane,false);
    for (const el of document.querySelectorAll(product+','+link)) {
      if (productKey(el)) addLane(productFrame(el),true);
      else if (el.matches(product)) addLane(el,true);
    }
    for (const el of candidates) {
      if (!el.isConnected || el.closest(excluded) || outsidePriceControl(el) || !intersects(box(el),viewport)) continue;
      const scope=offer(el,true);
      if (!scope || visibility(el,cache)!=='visible') continue;
      const value=priceText(el);
      if (!monetary(value)) continue;
      const verdict=s?.results?.get(el);
      const seen=verdict?.value===value ? verdict : null;
      if (!seen && [...el.children].some(child=>!child.matches(marker) && money.test(priceText(child)))) continue;
      let covered=false;
      for (let parent=el.parentElement; !seen && parent && parent!==scope.parentElement; parent=parent.parentElement) {
        if (s?.results?.get(parent)?.value===value) { covered=true; break; }
      }
      if (covered) continue;
      const role=new Map([[el,{previous:false}]]);
      classifyPrices(role);
      const resolved=role.get(el);
      const feature=el.closest('[data-featuretarget]')?.getAttribute('data-featuretarget');
      const css=getComputedStyle(el);
      const pseudo=['::before','::after'].map(key=>{
        const st=getComputedStyle(el,key);
        return {empty:st.content==='""',top:st.top,height:st.height,position:st.position,
          borderBottom:st.borderBottomWidth,decoration:st.textDecorationLine};
      });
      rows.push({area:['creatorhome-carousel','storeitems-carousel','discounts-and-events'].includes(feature)?feature:kind,
        value,currency:offerCurrency(el),role:resolved.uncertain?'uncertain':resolved.previous?'previous':'current',
        result:seen?.result ?? 'notDetected',note:s?.notes.get(el)?.isConnected===true,
        batchId:!s?.pending ? seen?.id ?? null : null,fallback:seen?.fallback ?? null,classes:classes(el),rect:dimensions(box(el)),
        visibility:"visible",decoration:css.textDecorationLine,pseudo});
      if (rows.length>=48) break;
    }
    return {state:'traced',kind,scriptBuild,doc:s?.doc ?? null,active:s!==null,previous:old==='true',
      runningPrevious:s?.includeOld ?? null,retired:s?.retired ?? 0,
      legacyPresent:legacySlots.filter(key=>!!window[key]).length,
      rows:rows.sort((a,b)=>Number(a.note)-Number(b.note)).slice(0,12)};
  }

  return {
    tracePrices,
    inspect(revision,old,wait) {
      const result=inspect(revision,old);
      if (result.state!=='unchanged' || wait!=='true') return result;
      const s=window[slot];
      return new Promise(resolve => {
        const finish=() => {
          clearTimeout(timer);
          s.wake=null;
          resolve(window[slot]===s ? inspect(revision,old) : {state:'page_changed'});
        };
        const timer=setTimeout(finish,450);
        s.wake=() => {clearTimeout(timer);s.wake=null;setTimeout(finish,60);};
      });
    },
    insert(doc,json,place,size,color) {
      if (!allowed()) return {state:'unsupported_page'};
      const s=window[slot];
      if (!s || s.doc!==doc || s.url!==pageKey() || s.body!==document.body) return {state:'page_changed'};
      const counts={converted:0,inserted:0,shown:0,hidden:0,clipped:0,overlap:0,removed:0,changed:0,updated:0,containerMissing:0,insertFailed:0};
      const active=new Map();
      const rows=JSON.parse(json).sort((a,b)=>a.previous-b.previous);
      counts.converted=rows.length;
      for (const {id,value,label} of rows) {
        const source=s.nodes.get(id);
        if (!source) {counts.changed++;continue;}
        if ((source.previous && !s.includeOld) || source.value!==value ||
            !source.el.isConnected || priceText(source.el)!==value || offerCurrency(source.el)!==source.currency) {
          s.results.get(source.el).result='changed';
          counts.changed++;
          continue;
        }
        const {el,previous}=source;
        const placement=containerFor(el,source.lineAnchor,source.priceLane);
        if (!placement) {
          s.results.get(el).result='containerMissing';
          counts.containerMissing++;
          continue;
        }
        const {host,container,after,separateStrike}=placement;
        try {
          if (!s.style?.isConnected) {
            s.style=document.createElement('style'); s.style.dataset.konlyutSteamPrices='1';
            s.style.textContent=localCss; (document.head || document.body).append(s.style);
          }
          let note=s.notes.get(el);
          if (!note || note.parentElement!==host) {
            if (note) removeNote(s,el);
            note=document.createElement('span'); note.dataset.konlyutPriceV1='1';
            if (after) after.after(note); else host.append(note);
            s.notes.set(el,note);
          }
          counts.inserted++;
          if (!host.hasAttribute('data-konlyut-price-host')) {
            const display=getComputedStyle(host).display;
            host.dataset.konlyutPriceHost=display.includes('flex')?'flex':display==='inline'?'inline':'block';
          }
          note.dataset.expected=value;
          note.dataset.konlyutPrevious=String(previous);
          note.toggleAttribute('data-konlyut-separate-strike',!!separateStrike);
          note.dataset.konlyutPlacement=place==='below'?'below':'beside';
          note.style.color=/^#[0-9a-f]{6}$/i.test(color)?color:'#FFFFFF';
          note.style.fontSize=({small:11,medium:13,large:15}[size]||11)+'px';
          note.style.textDecoration=previous?'line-through':'none';
          if (note.textContent!==label) {note.textContent=label;counts.updated++;}
          active.set(el,{note,host,container});
        } catch {
          s.results.get(el).result='insertFailed';
          counts.insertFailed++;
        }
      }
      for (const [el] of s.notes) if (!active.has(el)) {removeNote(s,el);counts.removed++;}
      for (const [el,{note,host,container}] of active) {
        let reason=placementState(note,host,container);
        if ((reason==='clipped' || reason==='overlap') && note.dataset.konlyutPlacement==='beside') {
          note.dataset.konlyutPlacement='below';
          reason=placementState(note,host,container);
        }
        s.results.get(el).result=reason || 'shown';
        if (reason) {counts[reason]++;removeNote(s,el);counts.removed++;}
        else counts.shown++;
      }
      s.pending=false;
      return {state:'processed',...counts};
    },
    remove() {
      if (!allowed()) return {state:'unsupported_page'};
      const count=document.querySelectorAll(marker).length;
      clear(window[slot]); retireLegacy(); removeOwned();
      return {state:'removed',count};
    }
  };
})()
