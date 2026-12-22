// Local facsimiles. No live links, images, Steam APIs or purchase actions.
export const styles=`
main.samples{font:15px "Segoe UI",sans-serif;background:#162434;color:#c5d3e2;}
.samples *{box-sizing:border-box}
.samples .price{position:absolute;right:9px;bottom:8px;display:flex;align-items:center}
.samples .discount_block{display:flex;align-items:stretch;background:#080e15;color:#fff;width:max-content}
.samples .discount_pct{display:flex;align-items:center;justify-content:center;padding:0 7px;background:#a4cc40;color:#122100;font-weight:700}
.samples .discount_prices{display:flex;align-items:center;gap:6px;padding:5px 7px}
.samples .discount_original_price{font-size:12px;color:#99a5b1;text-decoration:line-through}
.samples .discount_final_price{font-weight:600;white-space:nowrap;line-height:20px}
.samples .poster{background:radial-gradient(ellipse at 68% 115%,#fbad7b 0%,#c16c43 19%,transparent 20%),linear-gradient(124deg,#123441,#282b58 42%,#c65c51);display:grid;place-items:center;letter-spacing:3px;color:white;font-weight:700;position:relative;overflow:hidden}
.samples .poster:before{content:'';position:absolute;inset:0;background:linear-gradient(152deg,transparent 58%,#070d28aa 58%,#0e1a34aa 69%,transparent 69%)}
.samples .poster b{z-index:1;text-shadow:0 2px 6px #000}
.samples .store_capsule{position:relative;width:364px;height:185px;background:#203449}
.samples .store_capsule .poster{height:133px;font-size:23px}
.samples .store_capsule .price{right:0;bottom:0}
.samples .tab_item,.samples .search_result_row,.samples .wishlist_row,.samples .game_area_purchase_game,.samples .game_area_dlc_row,.samples .sale_capsule,.samples .bundle_package_item,.samples .other{width:100%;position:relative;height:84px;background:#293f61}
.samples .search_result_row{background:#141e2b;height:78px}
.samples .tab_item .poster,.samples .search_result_row .poster{width:21%;height:100%;font-size:12px}
.samples .title,.samples .tags,.samples .date{position:absolute;left:23%;top:9px}
.samples .title{font-weight:600;color:#f0f3f6}
.samples .tags{font-size:12px;top:31px;color:#bbcede}
.samples .date{top:auto;bottom:10px;font-size:12px;color:#91a7bd}
.samples .search_result_row .date{left:auto;right:188px;bottom:17px}
.samples .search_reviewscore{position:absolute;bottom:16px;right:164px;width:16px;height:16px;background:#27668d;text-align:center;color:#82d8ff;font-size:10px}
.samples .search_result_row .price{top:0;bottom:0}
.samples .search_result_row .discount_block,.samples .wishlist_row .discount_block{background:transparent}
.samples .search_result_row .discount_pct,.samples .wishlist_row .discount_pct{background:#496925;color:#c9f96c}
.samples .search_result_row .discount_prices,.samples .wishlist_row .discount_prices,.samples .game_area_dlc_row .discount_prices,.samples .game_purchase_action_bg .discount_prices,.samples .bundle_package_item .discount_prices{flex-direction:column;align-items:end;gap:0}
.samples .game_purchase_action_bg{background:#06090d;gap:4px;padding:4px}
.samples .btn_addtocart button{font:14px "Segoe UI";color:white;background:#66951d;border:none;border-radius:2px;padding:7px 12px}
.samples .game_purchase_price{color:white;white-space:nowrap;padding:4px}
.samples .caption{position:absolute;left:12px;top:12px;color:#dfeafa;font-weight:500}
.samples .sale_capsule{background:linear-gradient(120deg,#32396a,#773958)}
.samples .game_area_dlc_row,.samples .bundle_package_item{background:#233648}
`;
export function sample(type) {
  const discount='<div class="discount_block"><div class="discount_pct">−35%</div><div class="discount_prices"><div class="discount_original_price">17 999₸</div><div class="discount_final_price">11 699₸</div></div></div>';
  const poster='<div class="poster"><b>ASTRAL</b></div>';
  const title='<div class="title">Astral Heights</div>';
  const date='<div class="date search_released">25 фев. 2022 г.</div>';
  const strip='<div class="price">'+discount+'</div>';
  if(type==='offer')return '<div class="store_capsule">'+poster+strip+'</div>';
  if(type==='recommended')return '<div class="recommendation other"><div class="caption">Рекомендации</div>'+strip+'</div>';
  if(type==='edition')return '<div class="game_area_purchase_game"><div class="caption">Выбор издания</div>'+
    '<div class="price game_area_purchase_game_dropdown_panel"><div class="game_area_purchase_game_dropdown_selection">'+
    '<span>Deluxe — 11 699₸</span></div></div></div>';
  if(type==='widget')return '<div class="sale_capsule"><div class="caption">Специальное предложение</div>'+
    '<div class="price StoreSalePriceWidgetContainer"><span>11 699₸</span></div></div>';
  if(type==='home')return '<div class="tab_item">'+poster+title+'<div class="tags">Приключение · Открытый мир</div>'+date+strip+'</div>';
  if(type==='catalog')return '<div class="search_result_row">'+poster+title+date+
    '<div class="search_reviewscore"><span>▲</span></div><div class="price search_discount_and_price">'+discount+'</div></div>';
  const cls={buy:'game_area_purchase_game',plain:'game_area_purchase_game',dlc:'game_area_dlc_row',bundle:'bundle_package_item',
    wish:'wishlist_row',sale:'sale_capsule',unknown:'other'}[type];
  const caption={buy:'Купить Astral Heights',plain:'Купить базовое издание',dlc:'Дополнение · Aurora',
    bundle:'Набор · 3 предмета',wish:'В списке желаемого',sale:'Зимняя распродажа',unknown:'Особое предложение'}[type];
  const buy=type==='buy'||type==='plain';
  const content=buy?'<div class="price game_purchase_action_bg">'+(type==='plain'?'<div class="game_purchase_price">11 699₸</div>':discount)+
    '<div class="btn_addtocart"><button type="button">В корзину</button></div></div>':strip;
  return '<div class="'+cls+'" '+(type==='unknown'?'data-ds-appid="42"':'')+'><div class="caption">'+caption+'</div>'+content+'</div>';
}
