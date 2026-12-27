/*
 * 阅读页脚本。
 *
 * 页面外壳（index.html / reader.css）由宿主的 HTTP 服务以静态文件提供；正文数据从
 * `{当前地址}/data` 以 JSON 取回：
 *   { html, css[], style{}, topBlankVh, endBlankVh, anchorBottom, startFraction }
 * 脚本负责渲染正文、套用阅读样式、初始落点、边界翻页，以及给 Kotlin 调的 __yg* 接口。
 *
 * 与 Kotlin 的约定：
 * - 正文渲染并落好初始位置后调 YGBridge.ready()，Kotlin 才把这一页当成可交互；
 * - 翻到正文边界外继续拽，调 YGBridge.edge(±1) 请求换话，Kotlin 只管换话本身；
 * - 样式变化由 Kotlin 调 window.__ygApplyStyle(style, live) 原地更新。
 */
(function () {
  'use strict';

  var root = document.documentElement;
  var textBox, topBlank, endBlank, statusEl;
  var batteryEl, batteryFillEl, timeEl, pageEl, percentEl;

  // 由 /data 的 JSON 填入
  var ANCHOR_BOTTOM = false;
  var START_FRAC = -1;
  var TOP_VH = 0;
  var END_VH = 0;
  var CHAPTER_INDEX = 0;
  var CHAPTER_COUNT = 0;

  // pageReady：正文已经渲染并落好初始位置
  // fired：已经通知过 Kotlin 换话，等新页面来解锁
  // armed：进页 600ms 后才允许翻话，免得新页加载初期的抖动被误判成手势
  var pageReady = false, fired = false, touched = false, armed = false;
  var placed = false, stopped = false, driftLogged = false;
  var lastY = null, lastTop = 0, lastDir = 0, settle = null;
  var pageStartedAt = 0;
  var programmaticUntil = 0;
  // 音量键翻页的平滑滚动目标：连按时从目标位置接着走，不等动画完全停下
  var pageTurnTarget = null, pageTurnAt = 0;

  function el(id) { return document.getElementById(id); }
  function viewH() { return window.innerHeight || root.clientHeight || 1; }

  // 留白直接用像素写死：不赌 vh 在各家 WebView 的解释，也保证「看得见、滚得进」
  function sizeBlanks() {
    var h = viewH();
    if (topBlank) topBlank.style.height = Math.round(h * TOP_VH / 100) + 'px';
    if (endBlank) endBlank.style.height = Math.round(h * END_VH / 100) + 'px';
  }

  // 整篇文档高度：多来源取最大值，免得某个属性把留白漏算
  function contentH() {
    var h = Math.max(root.scrollHeight, document.body ? document.body.scrollHeight : 0);
    if (endBlank) h = Math.max(h, endBlank.offsetTop + endBlank.offsetHeight);
    return h;
  }
  function maxScroll() { return Math.max(0, contentH() - viewH()); }

  function two(n) { return n < 10 ? '0' + n : String(n); }

  // 右下角：这一话在全书的位置 + 全书进度（话内按滚动比例折算）
  function updateReadingFooter() {
    if (!pageEl || !percentEl) return;
    if (CHAPTER_COUNT <= 0) {
      pageEl.textContent = '--/--';
      percentEl.textContent = '--';
      return;
    }
    var pageText = Math.min(CHAPTER_COUNT, CHAPTER_INDEX + 1) + '/' + CHAPTER_COUNT;
    if (pageEl.textContent !== pageText) pageEl.textContent = pageText;

    var m = maxScroll();
    var f = m > 0 ? window.scrollY / m : 0;
    f = Math.max(0, Math.min(1, f));
    var pct = Math.round((CHAPTER_INDEX + f) / CHAPTER_COUNT * 100);
    var pctText = Math.max(0, Math.min(100, pct)) + '%';
    if (percentEl.textContent !== pctText) percentEl.textContent = pctText;
  }

  function updateClock() {
    if (!timeEl) return;
    var now = new Date();
    timeEl.textContent = two(now.getHours()) + ':' + two(now.getMinutes());
  }

  function updateBattery() {
    if (!batteryEl || !batteryFillEl) return;
    var level = -1;
    try {
      if (window.YGBridge && typeof YGBridge.batteryLevel === 'function') {
        level = YGBridge.batteryLevel();
      }
    } catch (e) {}
    if (typeof level !== 'number' || level < 0) {
      batteryEl.style.visibility = 'hidden';
      return;
    }
    batteryEl.style.visibility = '';
    batteryFillEl.style.width = Math.max(0, Math.min(100, level)) + '%';
  }

  // 时间和电量不用每秒刷：十几秒 / 一分钟一次就够；切回前台时补一次
  function startFooter() {
    updateClock();
    updateBattery();
    updateReadingFooter();
    setInterval(updateClock, 15000);
    setInterval(updateBattery, 60000);
    document.addEventListener('visibilitychange', function () {
      if (!document.hidden) {
        updateClock();
        updateBattery();
        updateReadingFooter();
      }
    });
  }

  // 「已经翻到 HTML 边界」：视口底已经追平文档底 / 视口顶已经贴住文档顶
  function atHtmlEnd() { return window.scrollY + viewH() >= contentH() - 4; }
  function atHtmlStart() { return window.scrollY <= 4; }

  // 元素到文档顶的绝对距离（offsetParent 可能不是 body）
  function absTop(e) {
    var y = 0;
    while (e) { y += e.offsetTop; e = e.offsetParent; }
    return y;
  }

  // 正文里第一个「有效内容」的纵坐标：有字的块，或者有插图 —— 空 p、br、hr 都跳过
  function firstContentTop() {
    if (!textBox) return 0;
    var kids = textBox.getElementsByTagName('*');
    for (var i = 0; i < kids.length; i++) {
      var e = kids[i];
      if (e.offsetHeight < 8) continue;
      var hasImg = !!e.querySelector('img, image, svg');
      var hasText = e.textContent && e.textContent.replace(/\s/g, '').length > 0;
      if (!hasImg && !hasText) continue;
      // 图片本身：直接停在它上沿，别被父级的内边距推下去
      if (e.tagName === 'IMG') return absTop(e);
      if (hasImg || hasText) return absTop(e);
    }
    return textBox.offsetTop;
  }

  // 落点：新一话停在正文第一个有效内容（可能是插图）的开始；从下一话翻回来则停在正文结尾。
  function place() {
    if (!textBox) return;
    if (ANCHOR_BOTTOM) {
      window.scrollTo(0, Math.max(0, textBox.offsetTop + textBox.offsetHeight - viewH() + 1));
    } else if (START_FRAC >= 0) {
      // 重进这本书：还原到上次离开时的位置（图片加载撑高后每帧重算）
      window.scrollTo(0, Math.round(maxScroll() * START_FRAC));
    } else {
      window.scrollTo(0, Math.max(0, firstContentTop()));
    }
    placed = true;
  }

  function diag(tag) {
    try {
      if (!window.YGBridge || !YGBridge.state) return;
      YGBridge.state(tag +
        ' vh=' + viewH() + ' ch=' + contentH() + ' max=' + Math.round(maxScroll()) +
        ' y=' + Math.round(window.scrollY) +
        ' top=' + (textBox ? textBox.offsetTop : -1) + ' th=' + (textBox ? textBox.offsetHeight : -1) +
        ' endTop=' + (endBlank ? endBlank.offsetTop : -1) + ' endH=' + (endBlank ? endBlank.offsetHeight : -1) +
        ' frac=' + (Math.round(window.scrollY / Math.max(1, maxScroll()) * 1000) / 1000) +
        ' atEnd=' + atHtmlEnd() + ' atStart=' + atHtmlStart());
    } catch (e) {}
  }
  window.__ygDiag = diag;

  // ---- 文字着色：标点 / 数字，以及引号、括号括起来的整段文字 ----
  // 只在阅读页脚本里改 DOM，不动 Kotlin 侧解析出的正文 HTML。DOM 操作走 jQuery：
  // 标点 / 数字包进 .yg-ink，引号括号内的整段文字包进 .yg-quote，颜色由
  // #yg-live-style 里的 !important 规则盖过原书样式。
  var COLOR_ONE = /[0-9０-９「」『』【】〖〗〘〙〚〛（）()［］\[\]｛｝{}〈〉《》<>“”‘’＂＇"'，。！？；：、,.!?;:…‥·～~—–―％%‰・•]/;
  var COLOR_ALL = new RegExp(COLOR_ONE.source, 'g');
  var COLOR_SKIP = {
    SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, TEXTAREA: 1, TITLE: 1,
    SVG: 1, MATH: 1, RT: 1, RP: 1
  };
  // 成对出现的引号 / 括号；直双引号自己跟自己配对
  var QUOTE_OPEN = {
    '“': '”', '‘': '’', '「': '」', '『': '』',
    '（': '）', '(': ')', '【': '】', '[': ']', '［': '］',
    '《': '》', '〈': '〉', '〔': '〕', '{': '}', '｛': '｝',
    '"': '"'
  };
  var QUOTE_CLOSE = {};
  for (var quoteOpenChar in QUOTE_OPEN) {
    if (QUOTE_OPEN.hasOwnProperty(quoteOpenChar)) {
      QUOTE_CLOSE[QUOTE_OPEN[quoteOpenChar]] = quoteOpenChar;
    }
  }
  var textDecorationKey = null;

  function isHexColor(value) {
    return typeof value === 'string' && /^#[0-9a-fA-F]{6}$/.test(value);
  }

  // 设置里的强调色缺省时按底色亮度兜底：浅底赭橙、深底暖金
  function autoInkColor(background) {
    if (!isHexColor(background)) return '#B4551E';
    var n = parseInt(background.slice(1), 16);
    var r = (n >> 16) & 255, g = (n >> 8) & 255, b = n & 255;
    var luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255;
    return luminance < 0.48 ? '#E3A75E' : '#B4551E';
  }

  // 引号 / 括号内文字色：浅底青蓝、深底浅青，跟标点色错开
  function autoQuoteColor(background) {
    if (!isHexColor(background)) return '#2F6B7A';
    var n = parseInt(background.slice(1), 16);
    var r = (n >> 16) & 255, g = (n >> 8) & 255, b = n & 255;
    var luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255;
    return luminance < 0.48 ? '#8FC7C0' : '#2F6B7A';
  }

  // 这些元素里的字不参与着色：脚本 / 样式、图片里的文字、注音，以及已包过的 span
  function skippedByDecorations(element) {
    var tag = element.tagName ? element.tagName.toUpperCase() : '';
    if (COLOR_SKIP[tag]) return true;
    return $(element).hasClass('yg-ink') || $(element).hasClass('yg-quote');
  }

  // 按文档顺序取 #yg-text 里的文本节点；已有着色 span 的整棵子树跳过
  function collectTextNodes() {
    var nodes = [];
    (function visit(element) {
      $(element).contents().each(function () {
        if (this.nodeType === 3) {
          if (this.nodeValue) nodes.push(this);
        } else if (this.nodeType === 1 && !skippedByDecorations(this)) {
          visit(this);
        }
      });
    })(textBox);
    return nodes;
  }

  // 把文本节点里的 [from, to) 片段换成 span，文字内容原样保留
  function wrapTextParts(textNode, parts, className) {
    if (!parts.length) return;
    var value = textNode.nodeValue || '';
    var pieces = [];
    var cursor = 0;
    for (var i = 0; i < parts.length; i++) {
      var from = parts[i].from;
      var to = parts[i].to;
      if (from > cursor) pieces.push(document.createTextNode(value.slice(cursor, from)));
      pieces.push($('<span>').addClass(className).text(value.slice(from, to))[0]);
      cursor = to;
    }
    if (cursor < value.length) pieces.push(document.createTextNode(value.slice(cursor)));
    $(textNode).replaceWith(pieces);
  }

  function wrapPunctuationColoring() {
    var nodes = collectTextNodes();
    for (var i = 0; i < nodes.length; i++) {
      var node = nodes[i];
      var value = node.nodeValue || '';
      if (!COLOR_ONE.test(value)) continue;
      var parts = [];
      var match;
      COLOR_ALL.lastIndex = 0;
      while ((match = COLOR_ALL.exec(value))) {
        parts.push({ from: match.index, to: match.index + match[0].length });
      }
      wrapTextParts(node, parts, 'yg-ink');
    }
  }

  // 只给最外层成对引号 / 括号里的内容上色；嵌套的引号跟着外层一起着色
  function wrapQuoteContent() {
    var nodes = collectTextNodes();
    if (!nodes.length) return;
    var stack = [];
    var ranges = [];
    var pos = 0;
    for (var ni = 0; ni < nodes.length; ni++) {
      var value = nodes[ni].nodeValue || '';
      for (var ci = 0; ci < value.length; ci++) {
        var ch = value.charAt(ci);
        var canOpen = QUOTE_OPEN.hasOwnProperty(ch);
        var canClose = QUOTE_CLOSE.hasOwnProperty(ch);
        if (canClose) {
          var expectedOpen = QUOTE_CLOSE[ch];
          var at = -1;
          for (var si = stack.length - 1; si >= 0; si--) {
            if (stack[si].open === expectedOpen) {
              at = si;
              break;
            }
          }
          if (at >= 0) {
            if (at === 0) ranges.push({ from: stack[0].start, to: pos });
            stack.length = at;
            pos++;
            continue;
          }
        }
        if (canOpen) stack.push({ open: ch, start: pos + 1 });
        pos++;
      }
    }
    if (!ranges.length) return;

    var offset = 0;
    var ri = 0;
    for (var ti = 0; ti < nodes.length; ti++) {
      var textNode = nodes[ti];
      var text = textNode.nodeValue || '';
      var nodeStart = offset;
      var nodeEnd = offset + text.length;
      offset = nodeEnd;
      while (ri < ranges.length && ranges[ri].to <= nodeStart) ri++;
      var local = [];
      for (var r = ri; r < ranges.length && ranges[r].from < nodeEnd; r++) {
        var from = Math.max(ranges[r].from, nodeStart) - nodeStart;
        var to = Math.min(ranges[r].to, nodeEnd) - nodeStart;
        if (to > from) local.push({ from: from, to: to });
      }
      if (local.length) wrapTextParts(textNode, local, 'yg-quote');
      while (ri < ranges.length && ranges[ri].to <= nodeEnd) ri++;
    }
    ttsMapCache = null;
  }

  function unwrapTextDecorations() {
    if (!textBox) return;
    $(textBox).find('span.yg-quote, span.yg-ink').each(function () {
      if (this.parentNode) {
        $(this).replaceWith(document.createTextNode(this.textContent || ''));
      }
    });
    $(textBox).get(0).normalize();
    ttsMapCache = null;
  }

  // 两种着色都从干净正文重新包，避免打开 / 关闭开关后残留旧 span
  function applyTextDecorations(punctuation, quote) {
    var key = (punctuation ? '1' : '0') + (quote ? '1' : '0');
    if (key === textDecorationKey) return;
    unwrapTextDecorations();
    if (quote) wrapQuoteContent();
    if (punctuation) wrapPunctuationColoring();
    textDecorationKey = key;
    ttsMapCache = null;
  }

  // 阅读设置实时生效：不重载正文，只把新样式盖上去；滚动位置按比例保留
  function applyStyle(s, live) {
    if (!s) return;
    try {
      var keep = 0;
      if (live) {
        var max = maxScroll();
        if (touched) keep = max > 0 ? window.scrollY / max : 0;
        else if (START_FRAC >= 0) keep = START_FRAC;
        else keep = max > 0 ? Math.min(1, firstContentTop() / max) : 0;
      }

      // CSS 变量给 reader.css 里的兜底规则用
      if (s.backgroundColor) root.style.setProperty('--yg-bg', s.backgroundColor);
      if (s.color) root.style.setProperty('--yg-fg', s.color);
      if (s.fontSizePx) root.style.setProperty('--yg-font-size', s.fontSizePx + 'px');
      if (s.lineHeight) root.style.setProperty('--yg-line-height', String(s.lineHeight));
      if (s.fontFamily) root.style.setProperty('--yg-font-family', s.fontFamily);
      if (s.paddingH !== undefined && s.paddingH !== null) {
        root.style.setProperty('--yg-padding-h', s.paddingH + 'px');
      }
      root.style.setProperty('--yg-text-indent', s.textIndent ? '2em' : '0');

      // 原书 CSS 可能直接给 body / p 定死字号、颜色；用 !important 压过它
      var $liveStyle = $('#yg-live-style');
      if (!$liveStyle.length) {
        $liveStyle = $('<style id="yg-live-style"></style>').appendTo(document.head || root);
      }
      var css = '';
      if (s.backgroundColor) css += 'html,body{background:' + s.backgroundColor + ' !important;}';
      var bodyCss = '';
      if (s.color) bodyCss += 'color:' + s.color + ' !important;';
      if (s.fontSizePx) bodyCss += 'font-size:' + s.fontSizePx + 'px !important;';
      if (s.lineHeight) bodyCss += 'line-height:' + s.lineHeight + ' !important;';
      if (s.fontFamily) bodyCss += 'font-family:' + s.fontFamily + ' !important;';
      if (s.paddingH !== undefined && s.paddingH !== null) {
        bodyCss += 'padding-left:' + s.paddingH + 'px !important;padding-right:' + s.paddingH + 'px !important;';
      }
      if (bodyCss) css += 'html body{' + bodyCss + '}';
      if (s.color) {
        css += 'html body #yg-text, html body #yg-text *{color:' + s.color + ' !important;}';
      }
      var punctuationColoring = !!s.textColoring;
      if (punctuationColoring) {
        var inkColor = isHexColor(s.textColoringColor)
          ? s.textColoringColor
          : autoInkColor(s.backgroundColor);
        css += 'html body #yg-text .yg-ink{color:' + inkColor + ' !important;}';
      }
      var quoteColoring = !!s.textQuoteColoring;
      if (quoteColoring) {
        var quoteColor = isHexColor(s.textQuoteColoringColor)
          ? s.textQuoteColoringColor
          : autoQuoteColor(s.backgroundColor);
        css += 'html body #yg-text .yg-quote{color:' + quoteColor + ' !important;}';
      }
      css += 'html body p{text-indent:' + (s.textIndent ? '2em' : '0') + ' !important;}';
      $liveStyle.text(css);
      applyTextDecorations(punctuationColoring, quoteColoring);

      sizeBlanks();
      if (live) {
        stopped = true;
        requestAnimationFrame(function () {
          window.scrollTo(0, Math.max(0, Math.round(maxScroll() * keep)));
          updateReadingFooter();
        });
      }
    } catch (e) {}
  }
  window.__ygApplyStyle = function (s, live) { applyStyle(s, live); };

  // 目录 / 书签 / 搜索命中点跳转：直接滚到指定比例，别让这次程序化滚动被当成翻页
  window.__ygJumpTo = function (f) {
    if (!pageReady) return;
    try {
      stopped = true; touched = true; armed = true;
      pageTurnTarget = null;
      var m = maxScroll();
      window.scrollTo(0, Math.max(0, Math.round(m * Math.max(0, Math.min(1, f)))));
      lastTop = window.scrollY; lastDir = 0;
    } catch (e) {}
  };

  window.__ygScrollToStart = function () {
    if (!pageReady) return;
    try {
      stopped = true; touched = true; armed = true;
      pageTurnTarget = null;
      window.scrollTo(0, Math.max(0, firstContentTop()));
      lastTop = window.scrollY; lastDir = 0;
    } catch (e) {}
  };

  // 音量键翻页：一次一屏（90% 视口高度）。到正文头 / 尾再按才换话，
  // 章首章尾那段给手势用的留白直接跳过，不用多按一下。
  window.__ygTurnPage = function (dir) {
    if (!pageReady || !textBox || fired) return;
    try {
      stopped = true; touched = true; armed = true;
      var step = Math.max(1, Math.round(viewH() * 0.9));
      var startTop = firstContentTop();
      var endTop = textBox.offsetTop + textBox.offsetHeight;
      var y = (pageTurnTarget !== null && Date.now() < pageTurnAt) ? pageTurnTarget : window.scrollY;
      if (dir > 0) {
        var target = Math.min(endTop - viewH(), y + step);
        if (y + viewH() >= endTop - 4 || target <= y + 1) {
          lastDir = 1;
          notifyChapter(1);
          return;
        }
        scrollPage(target, 1);
      } else if (dir < 0) {
        if (y <= startTop + 4) {
          lastDir = -1;
          notifyChapter(-1);
          return;
        }
        scrollPage(Math.max(startTop, y - step), -1);
      }
    } catch (e) {}
  };

  function scrollPage(target, dir) {
    if (settle) { clearTimeout(settle); settle = null; }
    var at = Date.now();
    pageTurnTarget = target;
    pageTurnAt = at + 480;
    // 平滑滚动期间不能被 scroll 监听当成手势再补一次翻话
    programmaticUntil = at + 800;
    if ('scrollBehavior' in root.style) {
      window.scrollTo({ top: Math.max(0, target), behavior: 'smooth' });
    } else {
      window.scrollTo(0, Math.max(0, target));
    }
    lastDir = dir;
    updateReadingFooter();
  }

  function notifyChapter(dir) {
    if (settle) { clearTimeout(settle); settle = null; }
    pageTurnTarget = null;
    programmaticUntil = Date.now() + 800;
    notify(dir);
  }

  // 搜索命中点：按正文字符位置找对应的文本节点，再滚到它的纵坐标
  window.__ygJumpToText = function (f) {
    if (!pageReady) return;
    try {
      var box = textBox;
      if (!box) return;
      var total = (box.textContent || '').length;
      var target = Math.max(0, Math.min(total, Math.floor(total * Math.max(0, Math.min(1, f)))));
      var walker = document.createTreeWalker(box, NodeFilter.SHOW_TEXT, null, false);
      var seen = 0;
      var node = walker.nextNode();
      while (node) {
        var len = (node.nodeValue || '').length;
        if (seen + len >= target) {
          var start = Math.max(0, target - seen);
          var range = document.createRange();
          range.setStart(node, start);
          range.setEnd(node, start);
          var rect = range.getBoundingClientRect();
          stopped = true; touched = true; armed = true;
          pageTurnTarget = null;
          window.scrollTo(0, Math.max(0, window.scrollY + rect.top - 28));
          lastTop = window.scrollY; lastDir = 0;
          return;
        }
        seen += len;
        node = walker.nextNode();
      }
      stopped = true; touched = true; armed = true;
      pageTurnTarget = null;
      window.scrollTo(0, Math.max(0, firstContentTop()));
      lastTop = window.scrollY; lastDir = 0;
    } catch (e) {}
  };

  // ---- 朗读跟随：按句高亮正文并滚动 ----
  var ttsMapCache = null;
  var TTS_BLOCK_TAGS = {
    P: 1, DIV: 1, H1: 1, H2: 1, H3: 1, H4: 1, H5: 1, H6: 1,
    LI: 1, TR: 1, BLOCKQUOTE: 1, SECTION: 1, ARTICLE: 1, BR: 1
  };

  // 把 #yg-text 的 DOM 文本规整成和 Kotlin 侧 splitLines 接近的字符串，
  // 同时记下每个字对应的文本节点 / 偏移，方便直接建 Range 高亮。
  function buildTtsMap() {
    if (!textBox) return { text: '', positions: [] };
    var chars = [];
    var positions = [];
    var pending = true;
    var lastPos = null;
    function pushSpace() {
      if (!pending && chars.length) {
        chars.push(' ');
        positions.push(lastPos ? { node: lastPos.node, offset: lastPos.offset + 1 } : null);
        pending = true;
      }
    }
    function walk(node) {
      if (node.nodeType === 3) {
        var value = node.nodeValue || '';
        for (var i = 0; i < value.length; i++) {
          var ch = value.charAt(i);
          if (/\s/.test(ch)) {
            if (!pending && chars.length) {
              chars.push(' ');
              positions.push({ node: node, offset: i });
              pending = true;
            }
          } else {
            chars.push(ch);
            positions.push({ node: node, offset: i });
            pending = false;
            lastPos = { node: node, offset: i };
          }
        }
        return;
      }
      if (node.nodeType !== 1) return;
      var tag = node.tagName ? node.tagName.toUpperCase() : '';
      if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT') return;
      var block = !!TTS_BLOCK_TAGS[tag];
      if (block) pushSpace();
      for (var child = node.firstChild; child; child = child.nextSibling) walk(child);
      if (block) pushSpace();
    }
    for (var child = textBox.firstChild; child; child = child.nextSibling) walk(child);
    if (chars.length && chars[chars.length - 1] === ' ') {
      chars.pop();
      positions.pop();
    }
    return { text: chars.join(''), positions: positions };
  }

  function getTtsMap() {
    if (!ttsMapCache) ttsMapCache = buildTtsMap();
    return ttsMapCache;
  }

  function clearTtsHighlight() {
    try {
      if (window.CSS && CSS.highlights) CSS.highlights.delete('yg-reading');
    } catch (e) {}
    var layer = document.getElementById('yg-tts-highlight');
    if (layer && layer.parentNode) layer.parentNode.removeChild(layer);
  }

  function applyTtsHighlight(range) {
    clearTtsHighlight();
    try {
      if (window.CSS && CSS.highlights && typeof window.Highlight === 'function') {
        var highlight = new window.Highlight();
        highlight.add(range);
        CSS.highlights.set('yg-reading', highlight);
        return;
      }
    } catch (e) {}
    // 老内核兜底：把 Range 的每一行矩形盖成半透明色块
    try {
      var rects = range.getClientRects();
      var layer = document.createElement('div');
      layer.id = 'yg-tts-highlight';
      layer.style.cssText = 'position:absolute;left:0;top:0;width:0;height:0;pointer-events:none;z-index:1;';
      for (var i = 0; i < rects.length; i++) {
        var r = rects[i];
        if (!r || r.width <= 0 || r.height <= 0) continue;
        var block = document.createElement('div');
        block.style.cssText = 'position:absolute;left:' + (r.left + window.scrollX) + 'px;top:' +
          (r.top + window.scrollY) + 'px;width:' + r.width + 'px;height:' + r.height +
          'px;background:rgba(255,200,0,.36);border-radius:3px;';
        layer.appendChild(block);
      }
      if (layer.firstChild) document.body.appendChild(layer);
    } catch (e) {}
  }

  function findTtsRange(text, fraction) {
    var map = getTtsMap();
    var hay = map.text || '';
    if (!hay) return null;
    var target = String(text || '').replace(/\s+/g, ' ').trim();
    if (!target) return null;
    var expected = Math.round(Math.max(0, Math.min(1, fraction)) * hay.length);
    var best = -1;
    var bestDist = Infinity;
    var from = 0;
    while (from <= hay.length) {
      var index = hay.indexOf(target, from);
      if (index < 0) break;
      var dist = Math.abs(index - expected);
      if (dist < bestDist) {
        best = index;
        bestDist = dist;
      }
      from = index + 1;
    }
    var length = target.length;
    if (best < 0) {
      // 文本节点结构有差异时按比例位置兜底，至少别把高亮丢在别处
      best = Math.max(0, Math.min(hay.length - 1, expected));
      length = Math.max(1, Math.min(target.length, hay.length - best));
    }
    var startPos = map.positions[best];
    var endPos = map.positions[best + length - 1];
    if (!startPos || !endPos) return null;
    try {
      var range = document.createRange();
      var startLen = (startPos.node.nodeValue || '').length;
      var endLen = (endPos.node.nodeValue || '').length;
      range.setStart(startPos.node, Math.min(startPos.offset, startLen));
      range.setEnd(endPos.node, Math.min(endPos.offset + 1, endLen));
      return range;
    } catch (e) {
      return null;
    }
  }

  function scrollToTtsRange(range) {
    try {
      var rect = range.getBoundingClientRect();
      var target = window.scrollY + rect.top - viewH() * 0.32;
      target = Math.max(0, Math.min(maxScroll(), target));
      stopped = true;
      pageTurnTarget = null;
      // 程序化滚动不能被当成手势翻页；用户一碰就恢复
      programmaticUntil = Date.now() + 2000;
      if (settle) { clearTimeout(settle); settle = null; }
      if ('scrollBehavior' in root.style) {
        window.scrollTo({ top: target, behavior: 'smooth' });
      } else {
        window.scrollTo(0, target);
      }
    } catch (e) {}
  }

  window.__ygTtsHighlight = function (text, fraction) {
    if (!pageReady || !textBox) return;
    stopped = true;
    var range = findTtsRange(text, fraction);
    if (!range) {
      clearTtsHighlight();
      return;
    }
    applyTtsHighlight(range);
    scrollToTtsRange(range);
  };

  window.__ygTtsClearHighlight = function () {
    clearTtsHighlight();
  };

  function notify(dir) {
    if (fired) return;
    fired = true;
    diag('notify ' + dir);
    try { YGBridge.edge(dir); } catch (e) {}
    // 到了书的头/尾（或这一下没走成）时 Kotlin 不会换页：本页得自己把锁放掉，
    // 不然这一页之后再滑到边界也再不会翻话了。
    setTimeout(function () { fired = false; lastTop = window.scrollY; }, 900);
  }

  // 用户接管、边界翻话、落点校正都要等正文渲染完成后再挂
  function bindGestures() {
    pageStartedAt = Date.now();

    // 插图陆续解码会改布局：头 6 秒内持续校正落点，用户一动手就停。
    // 用户没碰之前每一帧都钉回落点，残留惯性抢不过它。
    document.addEventListener('touchstart', function () {
      stopped = true; touched = true; armed = true;
      programmaticUntil = 0;
      pageTurnTarget = null;
    }, true);
    (function loop() {
      if (stopped || Date.now() - pageStartedAt > 6000) return;
      if (!touched) place();
      requestAnimationFrame(loop);
    })();

    setTimeout(function () { armed = true; diag('load'); }, 600);

    window.addEventListener('resize', function () { sizeBlanks(); });

    // 滚到 HTML 边界就自动翻，不用再补一次拖动。
    // 方向只在位置真的变了才更新：滚到边界被钳住后还可能来几条位移不变的 scroll，
    // 若把「没动」当成反向，就会把这一次翻页吞掉（滑到底了没反应）。
    document.addEventListener('scroll', function () {
      updateReadingFooter();
      var top = window.scrollY;
      if (top > lastTop) lastDir = 1;
      else if (top < lastTop) lastDir = -1;
      lastTop = top;
      if (!touched) {
        // 还没被用户碰过：这是上一页的惯性在推本页，记一笔，不翻话
        if (!driftLogged) { driftLogged = true; diag('drift'); }
        return;
      }
      if (Date.now() < programmaticUntil) return;
      if (!armed || fired) return;
      if (settle) clearTimeout(settle);
      settle = setTimeout(function () {
        if (fired || !armed || !touched) return;
        if (atHtmlEnd() && lastDir > 0) notify(1);
        else if (atHtmlStart() && lastDir < 0) notify(-1);
      }, 140);
    }, { passive: true });

    document.addEventListener('touchstart', function (e) {
      if (e.touches.length !== 1) { lastY = null; return; }
      lastY = e.touches[0].clientY;
    }, { passive: true });

    document.addEventListener('touchmove', function (e) {
      if (e.touches.length !== 1) { lastY = null; return; }
      var y = e.touches[0].clientY;
      // 手指在翻页前就按着，新页不会再来一次 touchstart：看到 move 就当用户接管
      if (!touched) { touched = true; stopped = true; armed = true; }
      if (lastY === null) { lastY = y; return; }
      var dy = y - lastY;
      lastY = y;
      if (fired) return;
      if (dy < 0 && atHtmlEnd()) notify(1);
      else if (dy > 0 && atHtmlStart()) notify(-1);
    }, { passive: true });

    document.addEventListener('touchend', function () { lastY = null; }, { passive: true });
  }

  function render(data) {
    ANCHOR_BOTTOM = !!data.anchorBottom;
    START_FRAC = (typeof data.startFraction === 'number') ? data.startFraction : -1;
    TOP_VH = data.topBlankVh || 0;
    END_VH = data.endBlankVh || 0;
    CHAPTER_INDEX = (typeof data.chapterIndex === 'number') ? data.chapterIndex : 0;
    CHAPTER_COUNT = (typeof data.chapterCount === 'number') ? data.chapterCount : 0;

    // 原书样式排在 reader.css 之后，和旧的整页 HTML 保持同样的层叠顺序
    var cssList = data.css || [];
    for (var i = 0; i < cssList.length; i++) {
      $('<style></style>')
        .addClass('yg-book-style')
        .text(cssList[i] || '')
        .appendTo(document.head);
    }

    $(textBox).html(data.html || '');
    // 正文整块换过了：上一轮的着色 / 朗读定位缓存都作废
    textDecorationKey = null;
    ttsMapCache = null;

    applyStyle(data.style, false);
    sizeBlanks();
    place();
    updateReadingFooter();

    pageReady = true;
    bindGestures();
    try { YGBridge.ready(); } catch (e) {}
  }

  function fail(message) {
    pageReady = true;
    if (statusEl) {
      statusEl.className = 'yg-error';
      statusEl.textContent = '正文加载失败：' + message;
    }
    // 正文取不到也让页面能继续往前后翻，别把用户困在这一页
    bindGestures();
    try { if (window.YGBridge && YGBridge.error) YGBridge.error(String(message)); } catch (e) {}
    try { YGBridge.ready(); } catch (e) {}
  }

  function boot() {
    textBox = el('yg-text');
    topBlank = el('yg-top');
    endBlank = el('yg-end');
    statusEl = el('yg-status');
    batteryEl = el('yg-battery');
    batteryFillEl = el('yg-battery-fill');
    timeEl = el('yg-time');
    pageEl = el('yg-page');
    percentEl = el('yg-percent');
    startFooter();

    if (!window.fetch) {
      fail('当前 WebView 不支持 fetch');
      return;
    }
    // 页面地址是 /book/{id}/chapter/{index}?参数……，正文数据就在它下面的 /data
    var url = location.pathname.replace(/\/+$/, '') + '/data' + location.search;
    fetch(url, { cache: 'no-store' }).then(function (res) {
      if (!res.ok) throw new Error('HTTP ' + res.status);
      return res.json();
    }).then(render).catch(function (e) {
      fail(e && e.message ? e.message : String(e));
    });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
