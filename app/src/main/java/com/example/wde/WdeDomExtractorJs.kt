package com.example.wde

/**
 * Bộ công cụ JavaScript thông minh tiêm vào WebView gốc thông qua `evaluateJavascript`:
 * 1. `SCROLL_TO_BOTTOM_STEP_JS`: Lướt xuống cuối trang từng bước để kích hoạt tải lười (lazy-load)
 *    nội dung truyện và làm hiện thanh/nút chuyển chương ở chân trang.
 * 2. `ANALYZE_AND_EXTRACT_JS`:
 *    - Phát hiện sự cố cản trở (Captcha / Cloudflare / Popup quảng cáo che màn hình / "Bỏ qua quảng cáo").
 *    - Trích xuất tên truyện, tiêu đề chương và khối nội dung chính.
 *    - Quét toàn bộ trang qua 5 tầng thông minh để tìm chỗ chuyển chương/chuyển trang:
 *      (1) Bộ chọn chuyên dụng & `rel="next"`,
 *      (2) Chấm điểm toàn bộ phần tử bấm được (chữ, biểu tượng mũi tên, SVG, vị trí cuối trang & cụm nút cạnh "Chương trước"),
 *      (3) Thanh phân trang số (Trang N -> N+1),
 *      (4) Hộp chọn danh sách chương `<select>` (chương kế tiếp),
 *      (5) Quét toàn bộ liên kết & script trên trang theo quy luật số chương/trang +1 (`chuong-N` -> `chuong-(N+1)`).
 *    - Kiểm tra an toàn vùng cạnh phải màn hình (`rightEdgeSafe`) để sẵn sàng chạm lật trang nếu trang dùng cơ chế chạm cạnh phải.
 * 3. `CLICK_NEXT_CHAPTER_JS`: Kích hoạt nút chuyển chương hoặc đổi `<select>` danh sách chương.
 * 4. `TAP_RIGHT_EDGE_JS` & `PRESS_ARROW_RIGHT_JS`: Dự phòng chạm cạnh phải màn hình & phím mũi tên phải.
 */
object WdeDomExtractorJs {

    /**
     * Lướt mượt theo tỷ lệ chiều cao trang (ratio từ 0.0 đến 1.0), hỗ trợ cả `window` và khung cuộn nội bộ.
     */
    fun scrollToFractionJs(ratio: Float): String {
        val clamped = ratio.coerceIn(0f, 1f)
        return """
            (function() {
              try {
                var r = $clamped;
                var se = document.scrollingElement || document.documentElement || document.body;
                var docH = Math.max(
                  se ? se.scrollHeight : 0,
                  document.body ? document.body.scrollHeight : 0,
                  document.documentElement ? document.documentElement.scrollHeight : 0
                );
                var vh = window.innerHeight || 640;
                if (docH > vh + 40) {
                  var targetY = Math.max(0, Math.round((docH - vh) * r));
                  window.scrollTo(0, targetY);
                  if (se) se.scrollTop = targetY;
                } else {
                  // Trường hợp web đọc truyện đặt thanh cuộn trong 1 thẻ <div> / <main> riêng
                  var boxes = document.querySelectorAll('main, article, div, section');
                  var bestBox = null;
                  var bestOverflow = 0;
                  for (var i = 0; i < boxes.length; i++) {
                    var el = boxes[i];
                    var ov = el.scrollHeight - el.clientHeight;
                    if (ov > 120 && ov > bestOverflow) {
                      var st = window.getComputedStyle(el);
                      if (st && (st.overflowY === 'auto' || st.overflowY === 'scroll')) {
                        bestOverflow = ov;
                        bestBox = el;
                      }
                    }
                  }
                  if (bestBox) {
                    bestBox.scrollTop = Math.round(bestOverflow * r);
                  }
                }
                return 'OK';
              } catch (e) {
                return 'ERR';
              }
            })();
        """.trimIndent()
    }

    val ANALYZE_AND_EXTRACT_JS: String = """
        (function() {
          try {
            var doc = document;
            var body = doc.body;
            var curUrl = window.location.href || '';
            var docTitle = (doc.title || '').trim();
            if (!body) {
              return JSON.stringify({
                ok: false,
                obstacle: 'Trang chưa tải xong nội dung.',
                url: curUrl
              });
            }

            // 1. Detect Captcha / Cloudflare / Bot Verification obstacles
            var lowerTitle = docTitle.toLowerCase();
            var bodyTextSample = (body.innerText || '').slice(0, 1800).toLowerCase();
            var hasCaptchaIframe = !!doc.querySelector(
              'iframe[src*="recaptcha"], iframe[src*="hcaptcha"], iframe[src*="turnstile"], iframe[src*="cloudflare"], .g-recaptcha, .h-captcha, #cf-challenge-running, #challenge-running, #challenge-form, .cf-browser-verification'
            );
            var isCloudflareChallenge =
              lowerTitle.indexOf('just a moment') !== -1 ||
              lowerTitle.indexOf('attention required') !== -1 ||
              lowerTitle.indexOf('access denied') !== -1 ||
              bodyTextSample.indexOf('verify you are human') !== -1 ||
              bodyTextSample.indexOf('checking your browser') !== -1 ||
              bodyTextSample.indexOf('xác minh bạn là con người') !== -1 ||
              bodyTextSample.indexOf('vui lòng xác minh') !== -1 ||
              bodyTextSample.indexOf('chứng minh bạn không phải robot') !== -1;

            if (hasCaptchaIframe || isCloudflareChallenge) {
              return JSON.stringify({
                ok: false,
                obstacle: 'Trang yêu cầu xác minh Captcha hoặc bảo mật trình duyệt.',
                url: curUrl,
                pageTitle: docTitle
              });
            }

            function isVisible(el) {
              if (!el) return false;
              var style = window.getComputedStyle(el);
              if (!style || style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') < 0.08) {
                return false;
              }
              var r = el.getBoundingClientRect();
              return r.width > 6 && r.height > 6;
            }

            // 2. Detect blocking Ad Overlay / "Bỏ qua quảng cáo" / Skip Ad button
            var skipAdKeywords = [
              'bỏ qua quảng cáo', 'skip ad', 'skip ads', 'đóng quảng cáo',
              'close ad', 'tắt quảng cáo', 'bỏ qua sau', 'quảng cáo kết thúc'
            ];
            var interactiveEls = doc.querySelectorAll('a, button, div[role="button"], span[role="button"], .skip-ad, [id*="skip-ad"], [class*="skip-ad"]');
            for (var i = 0; i < interactiveEls.length; i++) {
              var el = interactiveEls[i];
              if (!isVisible(el)) continue;
              var txt = (el.innerText || el.textContent || '').trim().toLowerCase();
              if (txt.length > 0 && txt.length <= 45) {
                for (var k = 0; k < skipAdKeywords.length; k++) {
                  if (txt.indexOf(skipAdKeywords[k]) !== -1) {
                    return JSON.stringify({
                      ok: false,
                      obstacle: 'Phát hiện màn hình quảng cáo ("' + txt + '") đang che nội dung.',
                      url: curUrl,
                      pageTitle: docTitle
                    });
                  }
                }
              }
            }

            // Detect large fixed fullscreen modal/ad popup covering > 55% of viewport
            var vw = window.innerWidth || 360;
            var vh = window.innerHeight || 640;
            var fixedNodes = doc.querySelectorAll('div, section, aside, iframe');
            for (var f = 0; f < fixedNodes.length; f++) {
              var fn = fixedNodes[f];
              var st = window.getComputedStyle(fn);
              if (!st || (st.position !== 'fixed' && st.position !== 'sticky')) continue;
              var z = parseInt(st.zIndex || '0', 10);
              if (isNaN(z) || z < 900) continue;
              if (!isVisible(fn)) continue;
              var rect = fn.getBoundingClientRect();
              var areaRatio = (rect.width * rect.height) / Math.max(1, vw * vh);
              if (areaRatio >= 0.55) {
                var idCls = ((fn.id || '') + ' ' + (fn.className || '')).toLowerCase();
                var fnText = (fn.innerText || '').trim().toLowerCase();
                var looksLikeAdOrGate =
                  /ad|ads|popup|modal|overlay|interstitial|promo|banner|quangcao|sponsor|captcha|verify|login|signin|subscribe|paywall/.test(idCls) ||
                  fnText.indexOf('quảng cáo') !== -1 ||
                  fnText.indexOf('bỏ qua') !== -1 ||
                  fnText.indexOf('đăng nhập để tiếp tục') !== -1 ||
                  fn.tagName.toLowerCase() === 'iframe';
                if (looksLikeAdOrGate) {
                  return JSON.stringify({
                    ok: false,
                    obstacle: 'Phát hiện popup quảng cáo hoặc lớp phủ che toàn màn hình.',
                    url: curUrl,
                    pageTitle: docTitle
                  });
                }
              }
            }

            // 3. Extract Book Title
            var bookTitle = '';
            var bookSelectors = [
              'a.truyen-title', '.truyen-title', '.book-title', '.novel-title', '.story-title',
              '.breadcrumb li:nth-child(2) a', '.breadcrumbs a:nth-of-type(2)',
              'meta[property="og:site_name"]'
            ];
            for (var b = 0; b < bookSelectors.length; b++) {
              var bEl = doc.querySelector(bookSelectors[b]);
              if (bEl) {
                var bt = (bEl.getAttribute('content') || bEl.innerText || bEl.textContent || '').trim();
                if (bt.length >= 2 && bt.length <= 120) {
                  bookTitle = bt;
                  break;
                }
              }
            }
            if (!bookTitle) {
              bookTitle = docTitle;
            }

            // 4. Extract Chapter Title
            var chapterTitle = '';
            var chapTitleSelectors = [
              '.chapter-title', 'a.chapter-title', 'h1.chapter-title', 'h2.chapter-title',
              '.chap-title', '#chapter-title', '[class*="chapter-title"]', '[class*="chap-title"]',
              '[class*="chapter_title"]', 'h1', 'h2'
            ];
            for (var ct = 0; ct < chapTitleSelectors.length; ct++) {
              var cEl = doc.querySelector(chapTitleSelectors[ct]);
              if (cEl && isVisible(cEl)) {
                var cTxt = (cEl.innerText || cEl.textContent || '').trim();
                if (cTxt.length >= 2 && cTxt.length <= 180) {
                  chapterTitle = cTxt;
                  break;
                }
              }
            }
            if (!chapterTitle) {
              chapterTitle = docTitle;
            }

            // 5. Find Main Story Content Container
            var contentSelectors = [
              '#chapter-c', '#chapter-content', '.chapter-c', '.chapter-content', '.chapter-body',
              '#vung_doc', '#content_chap', '#chapter_content', '#js-truyenkk-read-content',
              '.reading-content', '.chapter-text', '.text-left.chapter-c', '.box-chap',
              '.nh-read__content', '#article', '.entry-content', '.post-content', '.story-content',
              '[id*="chapter"][id*="content"]', '[class*="chapter"][class*="content"]',
              '[id*="chap"][id*="content"]', '[class*="chap"][class*="content"]',
              'article', 'main'
            ];

            var bestContainer = null;
            for (var cs = 0; cs < contentSelectors.length; cs++) {
              var candidate = doc.querySelector(contentSelectors[cs]);
              if (candidate && isVisible(candidate)) {
                var cLen = (candidate.innerText || '').trim().length;
                if (cLen >= 160) {
                  bestContainer = candidate;
                  break;
                }
              }
            }

            // Fallback Readability-style scoring across <div>, <article>, <section>
            if (!bestContainer) {
              var blocks = doc.querySelectorAll('div, article, section');
              var bestScore = 0;
              var badPattern = /comment|sidebar|footer|header|nav|menu|popup|modal|ads|advert|banner|related|recommend|breadcrumb|social|share|login/i;
              for (var bi = 0; bi < blocks.length; bi++) {
                var blk = blocks[bi];
                if (!isVisible(blk)) continue;
                var metaStr = (blk.id || '') + ' ' + (blk.className || '');
                if (badPattern.test(metaStr)) continue;
                var rawTxt = (blk.innerText || '').trim();
                if (rawTxt.length < 180) continue;
                var links = blk.querySelectorAll('a');
                var linkLen = 0;
                for (var li = 0; li < links.length; li++) {
                  linkLen += (links[li].innerText || '').trim().length;
                }
                var linkRatio = linkLen / Math.max(1, rawTxt.length);
                if (linkRatio > 0.35) continue;
                var pCount = blk.querySelectorAll('p, br').length;
                var score = rawTxt.length * (1 - linkRatio) + pCount * 45;
                var childDivs = blk.querySelectorAll('div').length;
                if (childDivs > 35) score *= 0.65;
                if (score > bestScore) {
                  bestScore = score;
                  bestContainer = blk;
                }
              }
            }

            var contentHtml = '';
            var fallbackParagraphs = [];
            if (bestContainer) {
              var clone = bestContainer.cloneNode(true);
              var junkNodes = clone.querySelectorAll(
                'script, style, noscript, iframe, ins, form, button, input, select, nav, header, footer, aside, svg, canvas, [hidden], [aria-hidden="true"], .ads, .ad, .advert, .banner, .quangcao, .comment, .comments, .chapter-nav, .navigation, .pagination, .share, .social, .rating, .report'
              );
              for (var j = 0; j < junkNodes.length; j++) {
                if (junkNodes[j].parentNode) junkNodes[j].parentNode.removeChild(junkNodes[j]);
              }
              contentHtml = clone.innerHTML || '';
              var plainLines = (bestContainer.innerText || '').split(/\n+/);
              for (var pl = 0; pl < plainLines.length; pl++) {
                var line = plainLines[pl].trim();
                if (line.length > 0) fallbackParagraphs.push(line);
              }
            }

            // =================================================================
            // 6. MULTI-LAYER SMART FULL-PAGE NEXT-CHAPTER / NEXT-PAGE DISCOVERY
            // =================================================================
            var oldMarked = doc.querySelectorAll('[data-wde-next], [data-wde-next-select]');
            for (var om = 0; om < oldMarked.length; om++) {
              oldMarked[om].removeAttribute('data-wde-next');
              oldMarked[om].removeAttribute('data-wde-next-select');
            }

            var nextHref = '';
            var nextLabel = '';
            var nextElement = null;
            var nextSelectEl = null;
            var nextSelectIndex = -1;
            var nextDisabled = false;
            var nextStrategy = 'none';

            var curHost = '';
            try { curHost = (new URL(curUrl)).hostname.toLowerCase(); } catch (e) {}

            function isElementDisabled(el) {
              if (!el) return true;
              if (el.disabled) return true;
              var cls = (el.className || '').toString().toLowerCase();
              if (/\bdisabled\b|btn-disabled|is-disabled|inactive|no-next/.test(cls)) return true;
              if ((el.getAttribute('aria-disabled') || '').toLowerCase() === 'true') return true;
              var st = window.getComputedStyle(el);
              if (st && st.pointerEvents === 'none') return true;
              var tag = (el.tagName || '').toLowerCase();
              var href = (el.getAttribute('href') || '').trim().toLowerCase();
              if (tag === 'a' && (href === '' || href === '#' || href === 'javascript:void(0)' || href === 'javascript:void(0);' || href === 'javascript:;')) {
                var hasJsHook = !!(el.onclick || el.getAttribute('onclick') || el.getAttribute('data-url') || el.getAttribute('data-href') || el.getAttribute('data-next') || el.getAttribute('data-action'));
                if (!hasJsHook) return true;
              }
              return false;
            }

            function resolveHref(el) {
              if (!el) return '';
              var raw = el.getAttribute('href') || el.getAttribute('data-href') || el.getAttribute('data-url') || el.getAttribute('data-next') || el.getAttribute('data-link') || '';
              raw = raw.trim();
              if (!raw || raw === '#' || raw.toLowerCase().indexOf('javascript:') === 0 || raw.toLowerCase().indexOf('mailto:') === 0) return '';
              try {
                var resolved = new URL(raw, curUrl).href;
                if (resolved === curUrl || resolved.split('#')[0] === curUrl.split('#')[0]) return '';
                return resolved;
              } catch (e) {
                return '';
              }
            }

            function isSameHost(urlStr) {
              if (!urlStr || !curHost) return true;
              try {
                return (new URL(urlStr)).hostname.toLowerCase() === curHost;
              } catch (e) {
                return false;
              }
            }

            function getElementIconSignal(el) {
              var bits = [];
              bits.push((el.id || '') + ' ' + (el.className || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '') + ' ' + (el.getAttribute('data-action') || '') + ' ' + (el.getAttribute('onclick') || ''));
              var icons = el.querySelectorAll('i, span, svg, img');
              for (var ic = 0; ic < icons.length && ic < 4; ic++) {
                var node = icons[ic];
                bits.push((node.className && typeof node.className === 'string' ? node.className : '') + ' ' + (node.getAttribute('alt') || '') + ' ' + (node.getAttribute('title') || '') + ' ' + (node.getAttribute('aria-label') || '') + ' ' + (node.getAttribute('data-icon') || ''));
              }
              return bits.join(' ').toLowerCase();
            }

            var docTotalH = Math.max(
              doc.body ? doc.body.scrollHeight : 1,
              doc.documentElement ? doc.documentElement.scrollHeight : 1,
              vh
            );
            var scrollOffsetY = window.pageYOffset || doc.documentElement.scrollTop || 0;

            function getPageVerticalRatio(el) {
              try {
                var r = el.getBoundingClientRect();
                return (r.top + scrollOffsetY) / Math.max(1, docTotalH);
              } catch (e) {
                return 0.5;
              }
            }

            function hasPrevOrTocSibling(el) {
              var parent = el.parentElement;
              for (var depth = 0; depth < 2 && parent; depth++) {
                var pText = (parent.innerText || '').toLowerCase();
                if (/chương\s*trước|trang\s*trước|tập\s*trước|prev|previous|mục\s*lục|danh\s*sách\s*chương/.test(pText)) {
                  return true;
                }
                parent = parent.parentElement;
              }
              return false;
            }

            // --- Strategy 1: Explicit known Next-Chapter selectors (preferring bottom-most visible one) ---
            var nextSelectors = [
              'a#next_chap', 'a#next-chap', 'a#nextChap', 'a#btn-next', 'a#next_chapter', 'a#next-chapter',
              'a.next-chap', 'a.btn-next', 'a.chap-next', 'a.next_chap', 'a.next-chapter', 'a[rel="next"]',
              'button#next_chap', 'button#next-chap', 'button.next-chap', 'button.btn-next', 'button.next-chapter',
              '[data-action*="next" i]', '[data-dir="next"]', '[data-nav="next"]',
              'a[id*="next"][id*="chap"]', 'a[class*="next"][class*="chap"]',
              'a[id*="next"][id*="chapter"]', 'a[class*="next"][class*="chapter"]',
              'a[title*="Chương tiếp" i]', 'a[title*="Chương sau" i]', 'a[title*="Trang tiếp" i]', 'a[title*="Next" i]',
              'button[aria-label*="next" i]', 'a[aria-label*="next" i]'
            ];
            var selectorCandidates = [];
            for (var ns = 0; ns < nextSelectors.length; ns++) {
              var matchedNodes = doc.querySelectorAll(nextSelectors[ns]);
              for (var mn = 0; mn < matchedNodes.length; mn++) {
                var nEl = matchedNodes[mn];
                if (isElementDisabled(nEl)) {
                  nextDisabled = true;
                  continue;
                }
                var nHref = resolveHref(nEl);
                if (nHref && !isSameHost(nHref)) continue;
                var yRatio = getPageVerticalRatio(nEl);
                var visBonus = isVisible(nEl) ? 50 : 0;
                selectorCandidates.push({
                  el: nEl,
                  href: nHref,
                  score: 200 + visBonus + Math.round(yRatio * 30) + (hasPrevOrTocSibling(nEl) ? 30 : 0),
                  label: (nEl.innerText || nEl.getAttribute('title') || nEl.getAttribute('aria-label') || 'Chương tiếp').trim()
                });
              }
            }
            if (selectorCandidates.length > 0) {
              selectorCandidates.sort(function(a, b) { return b.score - a.score; });
              nextElement = selectorCandidates[0].el;
              nextHref = selectorCandidates[0].href;
              nextLabel = selectorCandidates[0].label;
              nextStrategy = 'selector';
            }

            // --- Strategy 2: Deep Full-Page Clickable Scan (Text + Icon/SVG + Footer + Sibling Context) ---
            if (!nextElement) {
              var prevReject = /chương\s*trước|trang\s*trước|tập\s*trước|phần\s*trước|prev|previous|quay\s*lại|trở\s*lại|back|mục\s*lục|danh\s*sách|báo\s*lỗi|bình\s*luận|comment|đăng\s*nhập|đăng\s*ký|chia\s*sẻ|share|quảng\s*cáo|sponsor|tải\s*app|theo\s*dõi|đánh\s*giá/i;
              var exactNextPhrases = [
                'chương tiếp theo', 'chương tiếp', 'chương sau', 'chương kế tiếp', 'chương kế',
                'chuyển chương', 'tập tiếp theo', 'tập tiếp', 'tập sau', 'phần tiếp theo', 'phần sau',
                'trang tiếp theo', 'trang tiếp', 'trang sau', 'tiếp theo', 'đọc tiếp', 'xem tiếp',
                'next chapter', 'next page', 'next', 'sau', 'tiếp'
              ];
              var arrowPhrases = ['→', '»', '›', '>>', '>', '▶', '❯', 'next →', 'tiếp →', 'sau →', 'chương sau →'];
              var iconRightRegex = /arrow[-_]?right|chevron[-_]?right|angle[-_]?right|caret[-_]?right|navigate[-_]?next|icon[-_]?next|fa-next|fa-forward|btn-next|chap-next|page-next/;

              var allClickable = doc.querySelectorAll('a, button, [role="button"], span[onclick], div[onclick], li[onclick], div[class*="next"], span[class*="next"]');
              var bestNextScore = 0;

              for (var ci = 0; ci < allClickable.length; ci++) {
                var c = allClickable[ci];
                if (!isVisible(c)) continue;
                var rawLabel = (c.innerText || c.textContent || c.getAttribute('title') || c.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim();
                var low = rawLabel.toLowerCase();
                var iconSig = getElementIconSignal(c);

                if (rawLabel.length > 48) continue;
                if (low && prevReject.test(low)) continue;
                if (/prev|left|back|comment|share|report|ad|ads|banner|promo/.test(iconSig) && !/next|sau|tiep/.test(low)) continue;

                var sc = 0;
                if (low) {
                  for (var ep = 0; ep < exactNextPhrases.length; ep++) {
                    var phrase = exactNextPhrases[ep];
                    if (low === phrase) {
                      sc = 140 - ep;
                      break;
                    } else if (low.indexOf(phrase) !== -1 && low.length <= phrase.length + 16) {
                      sc = Math.max(sc, 100 - ep);
                    }
                  }
                  if (sc === 0) {
                    for (var ap = 0; ap < arrowPhrases.length; ap++) {
                      if (low === arrowPhrases[ap]) {
                        sc = 72;
                        break;
                      }
                    }
                  }
                }

                // Icon-only button detection (e.g. <a class="btn"><i class="fa fa-chevron-right"></i></a>)
                if (sc === 0 && rawLabel.length <= 3 && iconRightRegex.test(iconSig)) {
                  sc = 78;
                }

                if (sc === 0) continue;

                if (isElementDisabled(c)) {
                  if (sc >= 95) nextDisabled = true;
                  continue;
                }

                var candHref = resolveHref(c);
                if (candHref && !isSameHost(candHref)) continue;

                if (/next|sau|tiep|chap|page/.test(iconSig)) sc += 25;
                if (candHref) sc += 20;
                if (hasPrevOrTocSibling(c)) sc += 55;
                // Prefer navigation buttons near the bottom of the chapter
                var vertRatio = getPageVerticalRatio(c);
                if (vertRatio >= 0.55) sc += Math.round(vertRatio * 25);

                if (sc > bestNextScore) {
                  bestNextScore = sc;
                  nextElement = c;
                  nextHref = candHref;
                  nextLabel = rawLabel || 'Trang tiếp';
                  nextStrategy = 'full_page_score';
                }
              }
            }

            // --- Strategy 3: Numeric Pagination Bar Detection (Active page N -> Page N+1) ---
            if (!nextElement && !nextHref) {
              var pagContainers = doc.querySelectorAll('.pagination, .paging, .page-nav, .pages, .page-numbers, nav[aria-label*="page" i], ul[class*="page"]');
              for (var pc = 0; pc < pagContainers.length && !nextElement; pc++) {
                var pBox = pagContainers[pc];
                if (!isVisible(pBox)) continue;
                var activeEl = pBox.querySelector('.active, .current, [aria-current="page"], strong, span.page-numbers.current');
                if (!activeEl) continue;
                var activeNum = parseInt((activeEl.innerText || '').trim(), 10);
                if (isNaN(activeNum)) continue;
                var targetNumStr = String(activeNum + 1);
                var pageLinks = pBox.querySelectorAll('a, button');
                for (var plIdx = 0; plIdx < pageLinks.length; plIdx++) {
                  var plEl = pageLinks[plIdx];
                  if (!isVisible(plEl) || isElementDisabled(plEl)) continue;
                  if ((plEl.innerText || '').trim() === targetNumStr) {
                    var ph = resolveHref(plEl);
                    if (!ph || isSameHost(ph)) {
                      nextElement = plEl;
                      nextHref = ph;
                      nextLabel = 'Trang ' + targetNumStr;
                      nextStrategy = 'pagination';
                      break;
                    }
                  }
                }
              }
            }

            // --- Strategy 4: Chapter Selector <select> Dropdown Auto-Advance ---
            if (!nextElement && !nextHref) {
              var selects = doc.querySelectorAll('select');
              for (var si = 0; si < selects.length; si++) {
                var sel = selects[si];
                if (!sel.options || sel.options.length < 3) continue;
                var selMeta = ((sel.id || '') + ' ' + (sel.name || '') + ' ' + (sel.className || '')).toLowerCase();
                var sampleOptText = ((sel.options[0].text || '') + ' ' + (sel.options[1].text || '')).toLowerCase();
                var isChapterSelect =
                  /chap|chuong|chapter|toc|episode|page/.test(selMeta) ||
                  /chương|chuong|chap|hồi|tập|trang\s*\d/.test(sampleOptText);
                if (!isChapterSelect) continue;

                var idx = sel.selectedIndex;
                if (idx < 0) continue;

                // Determine ascending vs descending order from first & last option numbers
                function extractFirstNum(str) {
                  var m = (str || '').match(/\d+/);
                  return m ? parseInt(m[0], 10) : -1;
                }
                var firstN = extractFirstNum(sel.options[0].text);
                var lastN = extractFirstNum(sel.options[sel.options.length - 1].text);
                var isDescending = (firstN > 0 && lastN > 0 && firstN > lastN);
                var targetIdx = isDescending ? (idx - 1) : (idx + 1);

                if (targetIdx >= 0 && targetIdx < sel.options.length) {
                  var opt = sel.options[targetIdx];
                  var optVal = (opt.value || '').trim();
                  if (optVal && (/^https?:\/\//i.test(optVal) || optVal.indexOf('/') === 0)) {
                    try {
                      var resolvedOptUrl = new URL(optVal, curUrl).href;
                      if (resolvedOptUrl !== curUrl && isSameHost(resolvedOptUrl)) {
                        nextHref = resolvedOptUrl;
                      }
                    } catch (e) {}
                  }
                  nextSelectEl = sel;
                  nextSelectIndex = targetIdx;
                  nextLabel = (opt.text || 'Chương tiếp').trim();
                  nextStrategy = 'select_dropdown';
                  break;
                } else {
                  nextDisabled = true;
                }
              }
            }

            // --- Strategy 5: Full-Page URL Pattern (+1) & Inline Script Next-URL Discovery ---
            if (!nextElement && !nextHref && !nextSelectEl) {
              // 5a. <link rel="next">
              var linkNext = doc.querySelector('link[rel="next"]');
              if (linkNext) {
                var lh = resolveHref(linkNext);
                if (lh && isSameHost(lh)) {
                  nextHref = lh;
                  nextLabel = 'Trang tiếp';
                  nextStrategy = 'link_rel_next';
                }
              }
            }

            if (!nextElement && !nextHref && !nextSelectEl) {
              // 5b. Scan EVERY <a> on the entire page matching current URL's chapter/page number + 1
              var urlNumRegex = /(chuong|chapter|chap|hoi|tap|trang|page|p|c)([\-_\/=])(\d+)/i;
              var curMatch = curUrl.match(urlNumRegex);
              if (curMatch) {
                var prefixKey = curMatch[1].toLowerCase();
                var curNum = parseInt(curMatch[3], 10);
                var targetNextNum = curNum + 1;
                var allAnchors = doc.querySelectorAll('a[href]');
                for (var ai = 0; ai < allAnchors.length; ai++) {
                  var aEl = allAnchors[ai];
                  var aHref = resolveHref(aEl);
                  if (!aHref || !isSameHost(aHref)) continue;
                  var am = aHref.match(urlNumRegex);
                  if (am && am[1].toLowerCase() === prefixKey && parseInt(am[3], 10) === targetNextNum) {
                    nextElement = aEl;
                    nextHref = aHref;
                    nextLabel = (aEl.innerText || ('Chương ' + targetNextNum)).trim().slice(0, 40);
                    nextStrategy = 'url_increment';
                    break;
                  }
                }
              }
            }

            if (!nextElement && !nextHref && !nextSelectEl) {
              // 5c. Scan inline scripts for JSON next-chapter URL fields (nextChapterUrl / next_url / urlNext)
              var scripts = doc.querySelectorAll('script:not([src])');
              var scriptNextRegex = /"(?:nextChapterUrl|next_chapter_url|next_url|nextUrl|nextPageUrl|urlNext|next_chap)"\s*:\s*"([^"]+)"/i;
              for (var sci = 0; sci < scripts.length; sci++) {
                var scTxt = scripts[sci].textContent || '';
                if (scTxt.length > 60000) continue;
                var sm = scTxt.match(scriptNextRegex);
                if (sm && sm[1]) {
                  var unescaped = sm[1].replace(/\\\//g, '/').trim();
                  try {
                    var resScUrl = new URL(unescaped, curUrl).href;
                    if (resScUrl !== curUrl && isSameHost(resScUrl)) {
                      nextHref = resScUrl;
                      nextLabel = 'Chương tiếp';
                      nextStrategy = 'script_json';
                      break;
                    }
                  } catch (e) {}
                }
              }
            }

            if (nextElement) {
              nextElement.setAttribute('data-wde-next', '1');
            }
            if (nextSelectEl) {
              nextSelectEl.setAttribute('data-wde-next-select', String(nextSelectIndex));
            }

            // 7. Check whether the right edge of the viewport is safe for a tap-to-turn fallback
            var rightEdgeSafe = false;
            try {
              var rx = Math.round(vw * 0.92);
              var ry = Math.round(vh * 0.50);
              var edgeEl = doc.elementFromPoint(rx, ry);
              if (edgeEl) {
                var edgeTag = (edgeEl.tagName || '').toLowerCase();
                var edgeMeta = ((edgeEl.id || '') + ' ' + (edgeEl.className || '')).toLowerCase();
                var edgeAnchor = edgeEl.closest ? edgeEl.closest('a') : null;
                var edgeHref = edgeAnchor ? resolveHref(edgeAnchor) : '';
                var isAdEdge = edgeTag === 'iframe' || /ad|ads|banner|promo|sponsor|quangcao/.test(edgeMeta);
                var isExternalLink = !!(edgeHref && !isSameHost(edgeHref));
                rightEdgeSafe = !isAdEdge && !isExternalLink;
              } else {
                rightEdgeSafe = true;
              }
            } catch (e) {
              rightEdgeSafe = true;
            }

            return JSON.stringify({
              ok: true,
              obstacle: '',
              url: curUrl,
              pageTitle: docTitle,
              bookTitle: bookTitle,
              chapterTitle: chapterTitle,
              contentHtml: contentHtml,
              fallbackParagraphs: fallbackParagraphs,
              hasNextElement: !!nextElement,
              hasNextSelect: !!nextSelectEl,
              nextSelectIndex: nextSelectIndex,
              nextHref: nextHref,
              nextLabel: nextLabel,
              nextStrategy: nextStrategy,
              nextDisabled: nextDisabled,
              rightEdgeSafe: rightEdgeSafe
            });
          } catch (err) {
            return JSON.stringify({
              ok: false,
              obstacle: 'Lỗi phân tích trang web: ' + (err && err.message ? err.message : String(err)),
              url: window.location.href || ''
            });
          }
        })();
    """.trimIndent()

    val CLICK_NEXT_CHAPTER_JS: String = """
        (function() {
          try {
            var el = document.querySelector('[data-wde-next="1"]');
            if (el) {
              el.scrollIntoView({ behavior: 'instant', block: 'center' });
              el.click();
              return 'CLICKED_EL';
            }
            var sel = document.querySelector('[data-wde-next-select]');
            if (sel) {
              var targetIdx = parseInt(sel.getAttribute('data-wde-next-select') || '-1', 10);
              if (targetIdx >= 0 && targetIdx < sel.options.length) {
                sel.selectedIndex = targetIdx;
                sel.dispatchEvent(new Event('change', { bubbles: true }));
                return 'CHANGED_SELECT';
              }
            }
            return 'NOT_FOUND';
          } catch (e) {
            return 'ERROR:' + (e && e.message ? e.message : String(e));
          }
        })();
    """.trimIndent()

    /**
     * Chạm tổng hợp vào vùng cạnh phải màn hình (92% chiều rộng, 50% chiều cao)
     * dành cho các web đọc truyện kiểu lật trang khi chạm cạnh phải (hoạt động cả khi chạy ẩn).
     */
    val TAP_RIGHT_EDGE_JS: String = """
        (function() {
          try {
            var vw = window.innerWidth || 360;
            var vh = window.innerHeight || 640;
            var x = Math.round(vw * 0.92);
            var y = Math.round(vh * 0.50);
            var target = document.elementFromPoint(x, y) || document.body;
            if (!target) return 'NO_TARGET';
            var opts = { bubbles: true, cancelable: true, view: window, clientX: x, clientY: y, screenX: x, screenY: y, button: 0 };
            try { target.dispatchEvent(new PointerEvent('pointerdown', opts)); } catch (e) {}
            try { target.dispatchEvent(new MouseEvent('mousedown', opts)); } catch (e) {}
            try { target.dispatchEvent(new PointerEvent('pointerup', opts)); } catch (e) {}
            try { target.dispatchEvent(new MouseEvent('mouseup', opts)); } catch (e) {}
            try { target.dispatchEvent(new MouseEvent('click', opts)); } catch (e) {}
            return 'TAPPED_JS';
          } catch (e) {
            return 'ERROR';
          }
        })();
    """.trimIndent()

    /**
     * Dự phòng gửi phím mũi tên phải (ArrowRight) — rất nhiều trang truyện hỗ trợ phím tắt `→` để sang chương sau.
     */
    val PRESS_ARROW_RIGHT_JS: String = """
        (function() {
          try {
            var evInit = { key: 'ArrowRight', code: 'ArrowRight', keyCode: 39, which: 39, bubbles: true, cancelable: true };
            document.dispatchEvent(new KeyboardEvent('keydown', evInit));
            window.dispatchEvent(new KeyboardEvent('keydown', evInit));
            document.dispatchEvent(new KeyboardEvent('keyup', evInit));
            return 'KEY_SENT';
          } catch (e) {
            return 'ERROR';
          }
        })();
    """.trimIndent()

    val CONTENT_HASH_PROBE_JS: String = """
        (function() {
          try {
            var selectors = ['#chapter-c', '#chapter-content', '.chapter-c', '.chapter-content', '.reading-content', 'article', 'main'];
            for (var i = 0; i < selectors.length; i++) {
              var el = document.querySelector(selectors[i]);
              if (el && (el.innerText || '').trim().length > 120) {
                var t = (el.innerText || '').trim();
                return t.slice(0, 180) + '|' + t.slice(-120) + '|' + t.length;
              }
            }
            var bt = (document.body ? document.body.innerText : '').trim();
            return bt.slice(0, 180) + '|' + bt.slice(-120) + '|' + bt.length;
          } catch (e) {
            return '';
          }
        })();
    """.trimIndent()

    val QUICK_PAGE_META_JS: String = """
        (function() {
          try {
            var bookTitle = '';
            var selectors = ['a.truyen-title', '.truyen-title', '.book-title', '.novel-title', '.story-title', 'h1'];
            for (var i = 0; i < selectors.length; i++) {
              var el = document.querySelector(selectors[i]);
              if (el) {
                var t = (el.innerText || el.textContent || '').trim();
                if (t.length >= 2 && t.length <= 120) {
                  bookTitle = t;
                  break;
                }
              }
            }
            return JSON.stringify({
              url: window.location.href || '',
              title: document.title || '',
              bookTitle: bookTitle || document.title || ''
            });
          } catch (e) {
            return JSON.stringify({ url: '', title: '', bookTitle: '' });
          }
        })();
    """.trimIndent()
}
