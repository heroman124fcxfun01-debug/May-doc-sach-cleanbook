package com.example.wde

/**
 * Các đoạn JavaScript gọn nhẹ được tiêm trực tiếp vào WebView gốc thông qua `evaluateJavascript`:
 * 1. `ANALYZE_AND_EXTRACT_JS`:
 *    - Phát hiện sự cố cản trở (Captcha / Cloudflare / Popup quảng cáo che màn hình / Nút "Bỏ qua quảng cáo").
 *    - Tự động xác định tên truyện, tiêu đề chương và khối DOM chứa nội dung truyện chính (ưu tiên bộ chọn các trang truyện phổ biến + chấm điểm mật độ văn bản kiểu Readability).
 *    - Tự động nhận diện và gắn thẻ `data-wde-next="1"` cho nút/liên kết sang chương tiếp theo ("Chương tiếp", "Chương sau", "Tiếp theo", "Next", "→", "»", ...).
 * 2. `CLICK_NEXT_CHAPTER_JS`:
 *    - Kích hoạt nút/liên kết chuyển chương đã tìm thấy (hỗ trợ cả thẻ `<a>` thường lẫn nút SPA/JS).
 */
object WdeDomExtractorJs {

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

            // 2. Detect blocking Ad Overlay / "Bỏ qua quảng cáo" / Skip Ad button
            function isVisible(el) {
              if (!el) return false;
              var style = window.getComputedStyle(el);
              if (!style || style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') < 0.1) {
                return false;
              }
              var r = el.getBoundingClientRect();
              return r.width > 10 && r.height > 10;
            }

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
                if (cLen >= 180) {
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
                if (rawTxt.length < 220) continue;
                var links = blk.querySelectorAll('a');
                var linkLen = 0;
                for (var li = 0; li < links.length; li++) {
                  linkLen += (links[li].innerText || '').trim().length;
                }
                var linkRatio = linkLen / Math.max(1, rawTxt.length);
                if (linkRatio > 0.35) continue;
                var pCount = blk.querySelectorAll('p, br').length;
                var score = rawTxt.length * (1 - linkRatio) + pCount * 45;
                // Slightly prefer tighter containers over full-page wrappers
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

            // 6. Find Next Chapter Button / Link and mark with data-wde-next="1"
            var oldMarked = doc.querySelectorAll('[data-wde-next]');
            for (var om = 0; om < oldMarked.length; om++) {
              oldMarked[om].removeAttribute('data-wde-next');
            }

            var nextHref = '';
            var nextLabel = '';
            var nextElement = null;
            var nextDisabled = false;

            function isElementDisabled(el) {
              if (!el) return true;
              if (el.disabled) return true;
              var cls = (el.className || '').toString().toLowerCase();
              if (cls.indexOf('disabled') !== -1 || cls.indexOf('btn-disabled') !== -1 || cls.indexOf('inactive') !== -1) return true;
              if ((el.getAttribute('aria-disabled') || '').toLowerCase() === 'true') return true;
              var href = (el.getAttribute('href') || '').trim().toLowerCase();
              if (el.tagName.toLowerCase() === 'a' && (href === '' || href === '#' || href === 'javascript:void(0)' || href === 'javascript:void(0);' || href === 'javascript:;')) {
                // Only consider disabled if it has no onclick handler and class hints disabled/no-next
                if (!el.onclick && !el.getAttribute('onclick') && !el.getAttribute('data-url') && !el.getAttribute('data-href')) {
                  return true;
                }
              }
              return false;
            }

            function resolveHref(el) {
              if (!el) return '';
              var raw = el.getAttribute('href') || el.getAttribute('data-href') || el.getAttribute('data-url') || '';
              raw = raw.trim();
              if (!raw || raw === '#' || raw.toLowerCase().indexOf('javascript:') === 0) return '';
              try {
                var resolved = new URL(raw, curUrl).href;
                if (resolved === curUrl) return '';
                return resolved;
              } catch (e) {
                return '';
              }
            }

            // 6a. High-priority known Vietnamese/global next-chapter selectors
            var nextSelectors = [
              'a#next_chap', 'a#next-chap', 'a#nextChap', 'a#btn-next', 'a#next_chapter',
              'a.next-chap', 'a.btn-next', 'a.chap-next', 'a.next_chap', 'a[rel="next"]',
              'button#next_chap', 'button#next-chap', 'button.next-chap', 'button.btn-next',
              'a[id*="next"][id*="chap"]', 'a[class*="next"][class*="chap"]',
              'a[title*="Chương tiếp"]', 'a[title*="Chương sau"]', 'a[title*="Next"]'
            ];
            for (var ns = 0; ns < nextSelectors.length; ns++) {
              var nEl = doc.querySelector(nextSelectors[ns]);
              if (!nEl) continue;
              if (isElementDisabled(nEl)) {
                nextDisabled = true;
                continue;
              }
              nextElement = nEl;
              nextHref = resolveHref(nEl);
              nextLabel = (nEl.innerText || nEl.getAttribute('title') || 'Chương tiếp').trim();
              break;
            }

            // 6b. Heuristic text/icon scan across visible links & buttons
            if (!nextElement) {
              var prevReject = /chương\s*trước|trang\s*trước|tập\s*trước|prev|previous|quay\s*lại|trở\s*lại|back|mục\s*lục|danh\s*sách|báo\s*lỗi|bình\s*luận|comment|đăng\s*nhập|chia\s*sẻ/i;
              var exactNextPhrases = [
                'chương tiếp theo', 'chương tiếp', 'chương sau', 'chương kế tiếp', 'chương kế',
                'tập tiếp theo', 'tập tiếp', 'tập sau', 'phần tiếp theo', 'phần sau',
                'trang tiếp theo', 'trang tiếp', 'trang sau', 'tiếp theo', 'đọc tiếp', 'xem tiếp',
                'next chapter', 'next page', 'next', 'sau', 'tiếp'
              ];
              var arrowPhrases = ['→', '»', '›', '>>', '>', 'next →', 'tiếp →', 'sau →'];
              var candidates = doc.querySelectorAll('a, button, [role="button"]');
              var bestNextScore = 0;
              for (var ci = 0; ci < candidates.length; ci++) {
                var c = candidates[ci];
                if (!isVisible(c)) continue;
                var cText = (c.innerText || c.textContent || c.getAttribute('title') || c.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim();
                if (!cText || cText.length > 42) continue;
                var low = cText.toLowerCase();
                if (prevReject.test(low)) continue;

                var sc = 0;
                for (var ep = 0; ep < exactNextPhrases.length; ep++) {
                  var phrase = exactNextPhrases[ep];
                  if (low === phrase) {
                    sc = 120 - ep;
                    break;
                  } else if (low.indexOf(phrase) !== -1 && low.length <= phrase.length + 14) {
                    sc = Math.max(sc, 85 - ep);
                  }
                }
                if (sc === 0) {
                  for (var ap = 0; ap < arrowPhrases.length; ap++) {
                    if (low === arrowPhrases[ap]) {
                      sc = 55;
                      break;
                    }
                  }
                }
                if (sc === 0) continue;

                if (isElementDisabled(c)) {
                  if (sc >= 80) nextDisabled = true;
                  continue;
                }

                var candHref = resolveHref(c);
                var cIdCls = ((c.id || '') + ' ' + (c.className || '')).toLowerCase();
                if (/next|sau|tiep|chap/.test(cIdCls)) sc += 25;
                if (candHref && candHref !== curUrl) sc += 15;

                if (sc > bestNextScore) {
                  bestNextScore = sc;
                  nextElement = c;
                  nextHref = candHref;
                  nextLabel = cText;
                }
              }
            }

            // 6c. Fallback <link rel="next"> in <head>
            if (!nextElement && !nextHref) {
              var linkNext = doc.querySelector('link[rel="next"]');
              if (linkNext) {
                var lh = resolveHref(linkNext);
                if (lh) {
                  nextHref = lh;
                  nextLabel = 'Trang tiếp';
                }
              }
            }

            if (nextElement) {
              nextElement.setAttribute('data-wde-next', '1');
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
              nextHref: nextHref,
              nextLabel: nextLabel,
              nextDisabled: nextDisabled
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
            if (!el) return 'NOT_FOUND';
            el.scrollIntoView({ behavior: 'instant', block: 'center' });
            el.click();
            return 'CLICKED';
          } catch (e) {
            return 'ERROR:' + (e && e.message ? e.message : String(e));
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
