package com.antonslastyon.albioncraft

import android.app.Activity
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

class MainActivity : Activity() {
    private lateinit var webView: WebView

    private val enhancements = """
        (function () {
          if (window.__albionEnhancementsInstalled) return;
          window.__albionEnhancementsInstalled = true;

          const byId = id => document.getElementById(id);
          const itemSelect = byId('item');
          const categorySelect = byId('category');
          const enchantData = window.albionEnchantedRecipes || {};
          if (!itemSelect || !categorySelect) return;

          function canonicalItemId(id) {
            if (enchantData[id]) return id;
            const special = {
              T2_MEAL_SALAD_BEAN: 'T2_MEAL_SALAD',
              T8_MEAL_BISCUITS_DRAKE: 'T8_MEAL_SPECIAL_FOOD_DRAKE_EGG',
              T1_MEAL_FISH: 'T1_MEAL_GRILLEDFISH',
              T1_MEAL_SALAD_SEAWEED: 'T1_MEAL_SEAWEEDSALAD'
            };
            if (special[id] && enchantData[special[id]]) return special[id];
            const candidates = [
              id.replace(/_AVALONIAN$/, '_AVALON'),
              id.replace(/_FISH_[A-Z]+$/, '_FISH'),
              id.replace(/_GIANT$/, '_REVIVE'),
              id.replace(/_RESISTANCE$/, '_STONESKIN')
            ];
            return candidates.find(candidate => candidate !== id && enchantData[candidate]) || id;
          }

          const extraMaterialNames = {
            T1_FISHSAUCE_LEVEL1: { ru: 'Базовый рыбный соус', en: 'Basic Fish Sauce' },
            T1_FISHSAUCE_LEVEL2: { ru: 'Изысканный рыбный соус', en: 'Fancy Fish Sauce' },
            T1_FISHSAUCE_LEVEL3: { ru: 'Особый рыбный соус', en: 'Special Fish Sauce' },
            T1_ALCHEMY_EXTRACT_LEVEL1: { ru: 'Базовый арканический экстракт', en: 'Basic Arcane Extract' },
            T1_ALCHEMY_EXTRACT_LEVEL2: { ru: 'Улучшенный арканический экстракт', en: 'Refined Arcane Extract' },
            T1_ALCHEMY_EXTRACT_LEVEL3: { ru: 'Чистый арканический экстракт', en: 'Pure Arcane Extract' }
          };

          const itemField = itemSelect.closest('.field');
          const tierField = document.createElement('div');
          tierField.className = 'field';
          tierField.innerHTML = '<label id="tierLabel">Тир</label><select id="tier"><option value="all">Все тиры</option><option value="1">T1</option><option value="2">T2</option><option value="3">T3</option><option value="4">T4</option><option value="5">T5</option><option value="6">T6</option><option value="7">T7</option><option value="8">T8</option></select>';
          itemField.after(tierField);

          const enchantField = document.createElement('div');
          enchantField.className = 'field';
          enchantField.innerHTML = '<label id="enchantLabel">Зачарование</label><select id="enchantment"></select>';
          tierField.after(enchantField);

          const tier = byId('tier');
          const enchantment = byId('enchantment');
          let catalog = [];
          let filterBusy = false;
          let requestTimer = null;

          function isRussian() {
            return byId('langBtn') && byId('langBtn').textContent.trim() === 'EN';
          }

          function labels() {
            byId('tierLabel').textContent = isRussian() ? 'Тир' : 'Tier';
            byId('enchantLabel').textContent = isRussian() ? 'Зачарование' : 'Enchantment';
            tier.options[0].textContent = isRussian() ? 'Все тиры' : 'All tiers';
          }

          function populateEnchantments() {
            const base = current();
            const records = enchantData[canonicalItemId(base.id)] || {};
            const levels = Object.keys(records).map(Number).filter(n => n >= 1 && n <= 3).sort();
            const previous = enchantment.value || localStorage.getItem('albionEnchantment') || '0';
            enchantment.innerHTML = '';
            const zero = document.createElement('option');
            zero.value = '0';
            zero.textContent = '.0';
            enchantment.appendChild(zero);
            levels.forEach(level => {
              const option = document.createElement('option');
              option.value = String(level);
              option.textContent = '.' + level;
              enchantment.appendChild(option);
            });
            enchantment.disabled = levels.length === 0;
            enchantment.value = levels.includes(Number(previous)) ? String(previous) : '0';
            localStorage.setItem('albionEnchantment', enchantment.value);
            return levels;
          }

          function captureCatalog() {
            catalog = Array.from(itemSelect.options).map(o => ({ value: o.value, text: o.textContent }));
            applyTier();
            populateEnchantments();
          }

          function applyTier() {
            if (filterBusy) return;
            filterBusy = true;
            const previous = itemSelect.value;
            const wanted = tier.value;
            const filtered = wanted === 'all'
              ? catalog
              : catalog.filter(o => new RegExp('^T' + wanted + '_').test(o.value));
            itemSelect.innerHTML = '';
            filtered.forEach(o => {
              const option = document.createElement('option');
              option.value = o.value;
              option.textContent = o.text;
              itemSelect.appendChild(option);
            });
            itemSelect.disabled = filtered.length === 0;
            if (filtered.length) itemSelect.value = filtered.some(o => o.value === previous) ? previous : filtered[0].value;
            localStorage.setItem('albionTierFilter', wanted);
            filterBusy = false;
            if (itemSelect.value !== previous) itemSelect.dispatchEvent(new Event('change', { bubbles: true }));
            populateEnchantments();
            if (typeof render === 'function') render();
          }

          const savedTier = localStorage.getItem('albionTierFilter') || 'all';
          if (Array.from(tier.options).some(o => o.value === savedTier)) tier.value = savedTier;
          captureCatalog();
          tier.addEventListener('change', applyTier);
          categorySelect.addEventListener('change', captureCatalog);
          itemSelect.addEventListener('change', function () {
            populateEnchantments();
            const match = itemSelect.value.match(/^T([1-8])_/);
            if (match && tier.value !== 'all' && tier.value !== match[1]) {
              tier.value = match[1];
              localStorage.setItem('albionTierFilter', tier.value);
            }
          });
          enchantment.addEventListener('change', function () {
            localStorage.setItem('albionEnchantment', enchantment.value);
            render();
            scheduleRefresh();
          });
          if (byId('langBtn')) byId('langBtn').addEventListener('click', function () {
            window.setTimeout(labels, 50);
          });
          labels();

          function selectedRecipe() {
            const base = current();
            const level = Number(enchantment.value || 0);
            const canonicalId = canonicalItemId(base.id);
            const recipe = enchantData[canonicalId] && enchantData[canonicalId][String(level)];
            if (!recipe) return base;
            const ingredients = recipe.ingredients.map(material => {
              const original = base.ingredients.find(i => i.id === material.id);
              const extra = extraMaterialNames[material.id] || {};
              return {
                id: material.id,
                ru: original ? original.ru : (extra.ru || material.id),
                en: original ? original.en : (extra.en || material.id),
                qty: material.qty,
                returnable: material.returnable !== false
              };
            });
            return {
              ...base,
              id: level ? canonicalId + '@' + level : canonicalId,
              yield: recipe.yield || base.yield,
              focus: recipe.focus || 0,
              ingredients: ingredients,
              enchantment: level
            };
          }

          // Update all item images from the official Albion render service.
          function prepareImages(root) {
            (root || document).querySelectorAll('img').forEach(img => {
              if (img.dataset.albionPrepared) return;
              img.dataset.albionPrepared = '1';
              img.loading = 'lazy';
              img.referrerPolicy = 'strict-origin-when-cross-origin';
              img.onerror = function () {
                this.onerror = null;
                const row = this.closest('.ingredient');
                const itemId = row && row.querySelector('small')
                  ? row.querySelector('small').textContent.split(' ')[0] : '';
                if (itemId && !this.src.includes('/' + itemId + '.png')) {
                  this.src = 'https://render.albiononline.com/v1/item/' + encodeURIComponent(itemId) + '.png?quality=1&size=64';
                } else {
                  this.style.display = 'none';
                }
              };
            });
          }
          prepareImages(document);
          new MutationObserver(records => records.forEach(record => record.addedNodes.forEach(node => {
            if (node.nodeType === 1) prepareImages(node);
          }))).observe(document.body, { childList: true, subtree: true });

          // Replace display/calculation with exact enchanted recipes from the game item data.
          render = function () {
            const r = selectedRecipe();
            if (!r) return;
            const n = Math.max(1, Math.floor(+byId('cycles').value || 1));
            const level = Number(enchantment.value || 0);
            byId('productImg').src = 'https://render.albiononline.com/v1/item/' + encodeURIComponent(r.id) + '.png?quality=1&size=128';
            byId('productName').textContent = (isRussian() ? r.ru : r.en) + (level ? ' .' + level : '');
            byId('productMeta').textContent = r.id + ' · T' + (r.tier || '?') + (level ? '.' + level : '.0');
            byId('productYield').textContent = (isRussian() ? 'Выход за цикл' : 'Output per cycle') + ': '
              + r.yield + ' · ' + (isRussian() ? 'Всего' : 'Total') + ': ' + n * r.yield;
            const rows = r.ingredients.map(i => {
              const q = i.qty * n;
              const p = quote(i.id, byId('buyCity').value);
              const unit = byId('buyMode').value === 'instant' ? p.sell_price_min : p.buy_price_max;
              const dateKey = byId('buyMode').value === 'instant' ? 'sell_price_min_date' : 'buy_price_max_date';
              const date = p[dateKey];
              const priceDate = date && validDate(date) ? validDate(date).toLocaleString() : '—';
              return '<div class="ingredient"><img src="https://render.albiononline.com/v1/item/' + i.id
                + '.png?size=64" alt="' + i.en + '"><div><b>' + (isRussian() ? i.ru : i.en)
                + '</b><small>' + i.id + ' · ' + (isRussian() ? 'цена' : 'price') + ': '
                + (unit > 0 ? fmt(unit) : '—') + ' · ' + priceDate + '</small></div><div class="qty">'
                + fmt(q) + '<div class="price">' + (i.returnable ? (isRussian() ? 'возвратный' : 'returnable')
                : (isRussian() ? 'без возврата' : 'no return')) + '</div></div></div>';
            }).join('');
            byId('ingredients').innerHTML = rows || '<div class="status">No recipe data</div>';
            calculate();
          };

          calculate = function () {
            const r = selectedRecipe();
            if (!r) return;
            const n = Math.max(1, Math.floor(+byId('cycles').value || 1));
            const focused = byId('focus').checked;
            const city = byId('craftCity').value;
            const royalCities = ['Bridgewatch', 'Caerleon', 'Fort Sterling', 'Lymhurst', 'Martlock', 'Thetford', 'Brecilien'];
            let bonus = royalCities.includes(city) ? 18 : 0;
            const food = r.category === 'Еда';
            if ((food && city === 'Caerleon') || (!food && city === 'Brecilien')) bonus += 15;
            bonus += (+byId('daily').value || 0) + (+byId('extraBonus').value || 0) + (focused ? 59 : 0);
            const rrr = bonus / (100 + bonus);
            let gross = 0, net = 0, missing = [];
            r.ingredients.forEach(i => {
              const p = quote(i.id, byId('buyCity').value);
              const unit = byId('buyMode').value === 'instant' ? p.sell_price_min : p.buy_price_max;
              const amount = i.qty * n;
              gross += (unit || 0) * amount;
              const returned = i.returnable ? amount * rrr : 0;
              net += Math.max(0, amount - returned) * (unit || 0);
              if (!(unit > 0)) missing.push(i.id);
            });
            const product = quote(r.id, byId('sellCity').value);
            const sell = byId('saleMode').value === 'order' ? product.sell_price_min : product.buy_price_max;
            const total = n * r.yield;
            const grossRevenue = (sell || 0) * total;
            const tax = byId('premium').value === 'yes' ? 0.04 : 0.08;
            const orderFee = byId('saleMode').value === 'order' ? 0.025 : 0;
            const revenue = grossRevenue * (1 - tax - orderFee);
            const profit = revenue - net;
            byId('cost').textContent = fmt(gross);
            byId('netCost').textContent = missing.length ? '—' : fmt(net);
            byId('revenue').textContent = sell > 0 ? fmt(revenue) : '—';
            byId('profit').textContent = sell > 0 && !missing.length ? fmt(profit) : '—';
            byId('profit').className = sell > 0 && profit >= 0 ? 'profit' : 'loss';
            byId('perCycle').textContent = sell > 0 && !missing.length ? fmt(profit / n) : '—';
            byId('rrr').textContent = (rrr * 100).toFixed(2) + '%';
            if (focused) {
              byId('focusCost').textContent = r.focus
                ? (isRussian() ? 'Расход фокуса за цикл: ' : 'Focus per cycle: ') + fmt(r.focus)
                  + (isRussian() ? ' · всего: ' : ' · total: ') + fmt(r.focus * n)
                : (isRussian() ? 'Расход фокуса не указан в игровых данных.' : 'Focus cost is not available in game data.');
            } else byId('focusCost').textContent = '';
            byId('apiStatus').textContent = missing.length
              ? (isRussian() ? 'Нет котировок для: ' : 'Missing quotes: ') + missing.join(', ')
              : (isRussian() ? 'Котировки ингредиентов найдены.' : 'Ingredient quotes found.');
            byId('priceStamp').textContent = Object.keys(prices).length
              ? (isRussian() ? 'Котировки сохранены' : 'Quotes cached') : '—';
          };

          function validDate(value) {
            if (!value) return null;
            const date = new Date(String(value).endsWith('Z') ? value : value + 'Z');
            if (!Number.isFinite(date.getTime()) || date.getUTCFullYear() < 2000) return null;
            return date;
          }

          function selectedPrice(row, field) {
            if (!row) return 0;
            const value = Number(row[field] || 0);
            return Number.isFinite(value) && value > 0 ? value : 0;
          }

          function currentQuotes() {
            const recipe = selectedRecipe();
            if (!recipe) return { missing: [], ages: [] };
            const buyCity = byId('buyCity').value;
            const sellCity = byId('sellCity').value;
            const buyField = byId('buyMode').value === 'instant' ? 'sell_price_min' : 'buy_price_max';
            const sellField = byId('saleMode').value === 'order' ? 'sell_price_min' : 'buy_price_max';
            const required = recipe.ingredients.map(i => ({ id: i.id, city: buyCity, field: buyField }))
              .concat([{ id: recipe.id, city: sellCity, field: sellField }]);
            const missing = [], ages = [];
            required.forEach(q => {
              const row = prices[q.id + '|' + q.city];
              if (!selectedPrice(row, q.field)) missing.push(q.id + ' (' + q.city + ')');
              const date = row && validDate(row[q.field + '_date']);
              if (date) ages.push(Date.now() - date.getTime());
            });
            return { missing, ages };
          }

          function updateQuoteStatus(prefix) {
            const q = currentQuotes();
            const stale = q.ages.some(age => age > 24 * 60 * 60 * 1000);
            if (q.missing.length) {
              byId('apiStatus').textContent = prefix + ' ' + (isRussian() ? 'Нет котировок для: ' : 'Missing quotes: ') + q.missing.join(', ');
            } else if (stale) {
              byId('apiStatus').textContent = prefix + ' ' + (isRussian() ? 'Есть котировки старше 24 часов.' : 'Some quotes are older than 24 hours.');
            } else {
              byId('apiStatus').textContent = prefix + ' ' + (isRussian() ? 'Все нужные котировки найдены.' : 'All required quotes found.');
            }
            byId('priceStamp').textContent = stale
              ? (isRussian() ? 'Старые котировки' : 'Stale quotes')
              : (q.missing.length ? (isRussian() ? 'Не все цены найдены' : 'Missing quotes')
                : (q.ages.length ? (isRussian() ? 'Цены получены' : 'Quotes loaded')
                  : (isRussian() ? 'Нет цен' : 'No quotes')));
          }

          async function refreshQuotes() {
            const recipe = selectedRecipe();
            if (!recipe) return;
            const ids = Array.from(new Set([recipe.id].concat(recipe.ingredients.map(i => i.id))));
            const buyCity = byId('buyCity').value;
            const sellCity = byId('sellCity').value;
            const cities = Array.from(new Set([buyCity, sellCity]));
            const host = byId('server').value;
            const encodedIds = ids.map(id => encodeURIComponent(id).replace(/%40/gi, '@')).join(',');
            const url = 'https://' + host + '.albion-online-data.com/api/v2/stats/prices/'
              + encodedIds + '.json?locations=' + encodeURIComponent(cities.join(',')) + '&qualities=1';
            const ru = isRussian();
            const refreshButton = byId('refresh');
            refreshButton.disabled = true;
            byId('apiStatus').textContent = ru ? 'Запрашиваю котировки AODP…' : 'Requesting AODP market quotes…';
            try {
              const response = await fetch(url, { method: 'GET', cache: 'no-store' });
              if (!response.ok) throw new Error('HTTP ' + response.status);
              const data = await response.json();
              if (!Array.isArray(data)) throw new Error('Invalid API response');
              ids.forEach(id => cities.forEach(city => { delete prices[id + '|' + city]; }));
              let accepted = 0;
              data.forEach(row => {
                if (!row || !row.item_id || !row.city || !ids.includes(row.item_id) || !cities.includes(row.city)) return;
                prices[row.item_id + '|' + row.city] = row;
                accepted++;
              });
              localStorage.setItem('albionPrices', JSON.stringify(prices));
              localStorage.setItem('albionStamp', new Date().toISOString());
              render();
              const valid = data.filter(row => row && (
                Number(row.sell_price_min || 0) > 0 || Number(row.buy_price_max || 0) > 0
              )).length;
              const prefix = (ru ? 'AODP ответил: ' : 'AODP response: ')
                + accepted + ' ' + (ru ? 'строк, рабочих котировок: ' : 'rows, usable quotes: ') + valid + '.';
              updateQuoteStatus(prefix);
            } catch (error) {
              render();
              byId('apiStatus').textContent = (ru ? 'Ошибка загрузки AODP: ' : 'AODP request failed: ')
                + error.message + (ru ? '. Проверь интернет и повтори запрос.' : '. Check internet and retry.');
              byId('priceStamp').textContent = ru ? 'Ошибка API' : 'API error';
            } finally {
              refreshButton.disabled = false;
            }
          }

          function scheduleRefresh() {
            window.clearTimeout(requestTimer);
            requestTimer = window.setTimeout(refreshQuotes, 900);
          }

          const refreshButton = byId('refresh');
          if (refreshButton) refreshButton.onclick = refreshQuotes;
          ['item', 'server', 'buyCity', 'sellCity', 'buyMode', 'saleMode', 'category'].forEach(id => {
            const el = byId(id);
            if (el) el.addEventListener('change', function () {
              scheduleRefresh();
              window.setTimeout(function () { updateQuoteStatus(''); }, 1000);
            });
          });
          // Rebind existing controls to the enhanced renderer (their original handlers hold the old function).
          ['item', 'cycles', 'focus', 'craftCity', 'buyCity', 'sellCity', 'saleMode', 'buyMode', 'premium', 'daily', 'extraBonus']
            .forEach(id => {
              const el = byId(id);
              if (el) el.addEventListener('change', function () { render(); });
            });

          // Select the requested enchantment only when the game-data catalog has a real recipe.
          populateEnchantments();
          render();
          window.setTimeout(refreshQuotes, 1200);
        })();
    """.trimIndent()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = android.graphics.Color.rgb(16, 26, 43)
        window.navigationBarColor = android.graphics.Color.rgb(8, 14, 24)

        webView = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(11, 18, 32))
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (view != null && url == "file:///android_asset/index.html") {
                        try {
                            val recipeData = assets.open("enchanted-recipes.json").bufferedReader().use { it.readText() }
                            view.evaluateJavascript("window.albionEnchantedRecipes = $recipeData;\n$enhancements", null)
                        } catch (error: Exception) {
                            view.evaluateJavascript(enhancements, null)
                        }
                    }
                }
            }
            webChromeClient = WebChromeClient()

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                allowFileAccess = true
                allowContentAccess = false
                allowFileAccessFromFileURLs = true
                allowUniversalAccessFromFileURLs = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
            }
        }
        setContentView(webView)

        webView.loadUrl("file:///android_asset/index.html")
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.apply {
                stopLoading()
                loadUrl("about:blank")
                clearHistory()
                removeAllViews()
                destroy()
            }
        }
        super.onDestroy()
    }
}
