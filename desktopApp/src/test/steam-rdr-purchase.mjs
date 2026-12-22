// Offline model of the two supplied screenshots. No live Steam HTML, IDs or handlers.
export const purchaseCss=`
main.rdr {width:650px;font:14px "Segoe UI",sans-serif;background:#1b2838;color:#fff;padding:6px}
.rdr .game_area_purchase_game {box-sizing:border-box;position:relative;margin:0 0 24px;padding:13px 14px 28px;
  min-height:76px;border-radius:4px;background:linear-gradient(115deg,#314150,#586774)}
.rdr h1 {margin:0;font:500 18px/21px "Segoe UI"}
.rdr .game_purchase_platform {float:right;width:16px;height:16px;background:#d9e7f4}
.rdr .game_purchase_discount_countdown {color:#81b9dd;font:11px/14px "Segoe UI"}
.rdr .bundle_strip {display:flex;gap:4px;background:#223140;padding:5px;margin-top:8px}
.rdr .bundle_strip span {width:100px;height:36px;background:linear-gradient(115deg,#8c1818,#271210)}
.rdr .bundle_note {font:12px/16px "Segoe UI";color:#c5d3e2}
.rdr .game_purchase_action {position:absolute;right:13px;bottom:-14px;white-space:nowrap;display:flex;gap:4px;align-items:end}
.rdr .game_purchase_action_bg {display:inline-flex;align-items:center;background:#050708;padding:2px;height:30px;box-sizing:border-box}
.rdr .game_purchase_discount {display:flex;align-items:stretch;height:26px}
.rdr .discount_pct {display:grid;place-items:center;min-width:48px;color:#c5ef50;background:#4c6b22;font:600 16px/26px "Segoe UI"}
.rdr .discount_prices {display:flex;flex-direction:column;justify-content:center;align-items:end;padding:0 6px 0 10px}
.rdr .discount_original_price {font-size:10px;line-height:11px;text-decoration:line-through;color:#9da4ab}
.rdr .discount_final_price {font-size:14px;line-height:14px;font-weight:600}
.rdr .btn_addtocart,.rdr .bundle_info {display:inline-block;font:13px/26px "Segoe UI";background:#648718;padding:0 12px;color:#fff}
.rdr .bundle_info {background:#2579c0}
.rdr .game_area_purchase_game_wrapper {position:relative}
.rdr .game_area_purchase_game.spacious {padding-bottom:55px}
`;

export function purchases() {
  return ['','\u003a Ultimate Edition',' Bundle'].map((suffix,i)=>{
    const bundle=i===2;
    return `<div class="game_area_purchase_game_wrapper"><div class="game_area_purchase_game">
      <div class="game_purchase_platform"></div>
      <h1>Купить ${bundle?'Red Dead Redemption &amp; ':''}Red Dead Redemption 2${suffix}</h1>
      ${bundle?'<div class="bundle_note">НАБОР<br>Часть товаров уже есть в вашей библиотеке.</div><div class="bundle_strip"><span></span><span></span></div>':
        '<div class="game_purchase_discount_countdown">СПЕЦИАЛЬНОЕ ПРЕДЛОЖЕНИЕ! Заканчивается 4 января</div>'}
      <div class="game_purchase_action">
        ${bundle?'<div class="game_purchase_action_bg"><a class="bundle_info" role="button">Информация о наборе</a></div>':''}
        <div class="game_purchase_action_bg">
          <div class="discount_block game_purchase_discount">
            <div class="discount_pct">${i===1?'-80%':'-75%'}</div>
            <div class="discount_prices" aria-hidden="true">
              <div class="discount_original_price">${i===1?'50 000':'29 999'}₸</div>
              <div class="discount_final_price">${i===1?'10 000':'7 499'}₸</div>
            </div>
          </div>
          <div class="btn_addtocart"><a role="button"><span>В корзину</span></a></div>
        </div>
      </div>
    </div></div>`;
  }).join('');
}
