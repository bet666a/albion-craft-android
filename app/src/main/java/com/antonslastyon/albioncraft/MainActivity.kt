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
          if (!itemSelect || !categorySelect) return;

          // Tier filter for the food and potion recipes currently included in the catalog.
          const itemField = itemSelect.closest('.field');
          const tierField = document.createElement('div');
          tierField.className = 'field';
          tierField.innerHTML = '<label id="tierLabel">Тир</label><select id="tier"><option value="all">Все тиры</option><option value="2">T2</option><option value="3">T3</option><option value="4">T4</option><option value="5">T5</option><option value="6">T6</option><option value="7">T7</option><option value="8">T8</option></select>';
          itemField.after(tierField);

          const enchantField = document.createElement('div');
          enchantField.className = 'field';
          enchantField.innerHTML = '<label id="enchantLabel">Зачарование</label><select id="enchantment" disabled><option value="0">@0 — не применяется</option><option value="1">@1</option><option value="2">@2</option><option value="3">@3</option></select><div class="muted" id="enchantHint" style="margin-top:5px">Еда и зелья не имеют уровней зачарования.</div>';
          tierField.after(enchantField);

          const tier = byId('tier');
          let catalog = [];
          let filterBusy = false;

          function labels() {
            const ru = byId('langBtn') && byId('langBtn').textContent.trim() === 'EN';
            byId('tierLabel').textContent = ru ? 'Тир' : 'Tier';
            byId('enchantLabel').textContent = ru ? 'Зачарование' : 'Enchantment';
            byId('enchantHint').textContent = ru
              ? 'Еда и зелья не имеют уровней зачарования.'
              : 'Food and potions do not have enchantment levels.';
            const first = tier.options[0];
            first.textContent = ru ? 'Все тиры' : 'All tiers';
          }

          function captureCatalog() {
            catalog = Array.from(itemSelect.options).map(o => ({ value: o.value, text: o.textContent }));
            applyTier();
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
            if (filtered.length) {
              itemSelect.value = filtered.some(o => o.value === previous) ? previous : filtered[0].value;
            }
            localStorage.setItem('albionTierFilter', wanted);
            filterBusy = false;
            if (itemSelect.value !== previous || filtered.length) {
              itemSelect.dispatchEvent(new Event('change', { bubbles: true }));
            }
          }

          const savedTier = localStorage.getItem('albionTierFilter') || 'all';
          if (Array.from(tier.options).some(o => o.value === savedTier)) tier.value = savedTier;
          captureCatalog();
          tier.addEventListener('change', applyTier);
          categorySelect.addEventListener('change', captureCatalog);
          itemSelect.addEventListener('change', function () {
            const match = itemSelect.value.match(/^T([2-8])_/);
            if (match && tier.value !== 'all' && tier.value !== match[1]) {
              tier.value = match[1];
              localStorage.setItem('albionTierFilter', tier.value);
            }
          });
          if (byId('langBtn')) byId('langBtn').addEventListener('click', function () {
            window.setTimeout(labels, 50);
          });
          labels();

          // Make all product and ingredient icons lazy-loaded, with a graceful fallback.
          function prepareImages(root) {
            (root || document).querySelectorAll('img').forEach(img => {
              if (img.dataset.albionPrepared) return;
              img.dataset.albionPrepared = '1';
              img.loading = 'lazy';
              img.referrerPolicy = 'no-referrer';
              img.onerror = function () {
                this.onerror = null;
                const itemId = this.closest('.ingredient') && this.closest('.ingredient').querySelector('small')
                  ? this.closest('.ingredient').querySelector('small').textContent.split(' ')[0]
                  : '';
                if (itemId && this.src.indexOf('/' + itemId + '.png') === -1) {
                  this.src = 'https://render.albiononline.com/v1/item/' + itemId + '.png?size=64';
                } else {
                  this.style.visibility = 'hidden';
                }
              };
            });
          }
          prepareImages(document);
          new MutationObserver(records => records.forEach(record => record.addedNodes.forEach(node => {
            if (node.nodeType === 1) prepareImages(node);
          }))).observe(document.body, { childList: true, subtree: true });

          // AODP market refresh: clear obsolete rows for the queried city/item pairs,
          // persist successful observations, and expose missing/stale quote diagnostics.
          const refreshButton = byId('refresh');
          const status = byId('apiStatus');
          const stamp = byId('priceStamp');
          let requestTimer = null;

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
            const recipe = current();
            if (!recipe) return { missing: [], ages: [] };
            const buyCity = byId('buyCity').value;
            const sellCity = byId('sellCity').value;
            const buyField = byId('buyMode').value === 'instant' ? 'sell_price_min' : 'buy_price_max';
            const sellField = byId('saleMode').value === 'order' ? 'sell_price_min' : 'buy_price_max';
            const required = recipe.ingredients.map(i => ({ id: i.id, city: buyCity, field: buyField }))
              .concat([{ id: recipe.id, city: sellCity, field: sellField }]);
            const missing = [];
            const ages = [];
            required.forEach(q => {
              const row = prices[q.id + '|' + q.city];
              if (!selectedPrice(row, q.field)) missing.push(q.id + ' (' + q.city + ')');
              const date = row && validDate(row[q.field + '_date']);
              if (date) ages.push(Date.now() - date.getTime());
            });
            return { missing: missing, ages: ages };
          }

          function updateQuoteStatus(prefix) {
            const q = currentQuotes();
            const stale = q.ages.some(age => age > 24 * 60 * 60 * 1000);
            if (q.missing.length) {
              status.textContent = prefix + ' ' + (byId('langBtn').textContent.trim() === 'EN'
                ? 'Нет котировок для: ' : 'Missing quotes: ') + q.missing.join(', ');
            } else if (stale) {
              status.textContent = prefix + ' ' + (byId('langBtn').textContent.trim() === 'EN'
                ? 'Есть котировки старше 24 часов — проверь время наблюдений.'
                : 'Some quotes are older than 24 hours — check observation times.');
            } else {
              status.textContent = prefix + ' ' + (byId('langBtn').textContent.trim() === 'EN'
                ? 'Все нужные котировки найдены; время наблюдений не старше 24 часов.'
                : 'All required quotes found; observations are no older than 24 hours.');
            }
            stamp.textContent = stale
              ? (byId('langBtn').textContent.trim() === 'EN' ? 'Старые котировки' : 'Stale quotes')
              : (q.missing.length ? (byId('langBtn').textContent.trim() === 'EN' ? 'Не все цены найдены' : 'Missing quotes')
                : (q.ages.length ? (byId('langBtn').textContent.trim() === 'EN' ? 'Цены получены' : 'Quotes loaded')
                  : (byId('langBtn').textContent.trim() === 'EN' ? 'Нет цен' : 'No quotes')));
          }

          async function refreshQuotes() {
            const recipe = current();
            if (!recipe) return;
            const ids = Array.from(new Set([recipe.id].concat(recipe.ingredients.map(i => i.id))));
            const buyCity = byId('buyCity').value;
            const sellCity = byId('sellCity').value;
            const cities = Array.from(new Set([buyCity, sellCity]));
            const host = byId('server').value;
            const url = 'https://' + host + '.albion-online-data.com/api/v2/stats/prices/'
              + ids.map(encodeURIComponent).join(',')
              + '.json?locations=' + encodeURIComponent(cities.join(',')) + '&qualities=1';
            const ru = byId('langBtn').textContent.trim() === 'EN';
            refreshButton.disabled = true;
            status.textContent = ru ? 'Запрашиваю котировки AODP…' : 'Requesting AODP market quotes…';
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
              const q = currentQuotes();
              const valid = data.filter(row => row && (
                Number(row.sell_price_min || 0) > 0 || Number(row.buy_price_max || 0) > 0
              )).length;
              const prefix = (ru ? 'AODP ответил: ' : 'AODP response: ')
                + accepted + ' ' + (ru ? 'строк, рабочих котировок: ' : 'rows, usable quotes: ')
                + valid + '.';
              updateQuoteStatus(prefix);
            } catch (error) {
              const message = (ru ? 'Ошибка загрузки AODP: ' : 'AODP request failed: ') + error.message
                + (ru ? '. Проверь интернет и повтори запрос.' : '. Check the internet connection and retry.');
              render();
              status.textContent = message;
              stamp.textContent = ru ? 'Ошибка API' : 'API error';
            } finally {
              refreshButton.disabled = false;
            }
          }

          if (refreshButton) refreshButton.onclick = refreshQuotes;
          ['item', 'server', 'buyCity', 'sellCity', 'buyMode', 'saleMode', 'category'].forEach(id => {
            const el = byId(id);
            if (el) el.addEventListener('change', function () {
              window.clearTimeout(requestTimer);
              requestTimer = window.setTimeout(refreshQuotes, 900);
              window.setTimeout(function () { updateQuoteStatus(''); }, 1000);
            });
          });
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
                    view?.evaluateJavascript(enhancements, null)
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
