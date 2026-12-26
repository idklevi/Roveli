(function () {
  'use strict';

  var root = document.body;
  var query = '';
  var matches = [];
  var active = -1;
  var inline = new Set(['A', 'ABBR', 'B', 'BDI', 'BDO', 'CITE', 'CODE', 'DATA', 'DFN', 'EM', 'I', 'KBD', 'MARK', 'Q', 'RP', 'RT', 'RUBY', 'S', 'SAMP', 'SMALL', 'SPAN', 'STRONG', 'SUB', 'SUP', 'TIME', 'U', 'VAR', 'WBR']);
  var blocks = new Set(['ADDRESS', 'ARTICLE', 'ASIDE', 'BLOCKQUOTE', 'DD', 'DIV', 'DL', 'DT', 'FIGCAPTION', 'FIGURE', 'FOOTER', 'H1', 'H2', 'H3', 'H4', 'H5', 'H6', 'HEADER', 'LI', 'MAIN', 'OL', 'P', 'PRE', 'SECTION', 'TABLE', 'TD', 'TH', 'TR', 'UL']);

  var style = document.createElement('style');
  style.textContent = 'mark.roveli-search-match{background:#ffe082!important;color:#111!important;border-radius:.12em!important}mark.roveli-search-match-active{background:#ffb300!important;color:#111!important}';
  (document.head || root).appendChild(style);

  function removeHighlights() {
    Array.prototype.forEach.call(document.querySelectorAll('mark.roveli-search-match'), function (mark) {
      var parent = mark.parentNode;
      if (!parent) return;
      while (mark.firstChild) parent.insertBefore(mark.firstChild, mark);
      parent.removeChild(mark);
      parent.normalize();
    });
    matches = [];
    active = -1;
  }

  function textBlock(node) {
    var element = node.parentElement;
    while (element && element !== root && !blocks.has(element.tagName)) element = element.parentElement;
    return element || root;
  }

  function segments() {
    var out = [];
    var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
      acceptNode: function (node) {
        if (!node.nodeValue || !node.nodeValue.trim()) return NodeFilter.FILTER_REJECT;
        if (node.parentElement.closest('script,style,noscript,template,[hidden],[aria-hidden="true"],.kotatsu-chapter-end,mark.roveli-search-match')) return NodeFilter.FILTER_REJECT;
        return NodeFilter.FILTER_ACCEPT;
      }
    });
    var node;
    while ((node = walker.nextNode())) {
      var block = textBlock(node);
      var segment = out[out.length - 1];
      if (!segment || segment.block !== block) {
        segment = { block: block, entries: [], text: '' };
        out.push(segment);
      }
      var start = segment.text.length;
      var value = node.nodeValue;
      segment.entries.push({ node: node, start: start, end: start + value.length });
      segment.text += value;
    }
    return out;
  }

  // Search splits and joins text nodes, so highlights have to find their text again.
  function textChanged() { document.dispatchEvent(new Event('roveli-text-changed')); }

  function result() {
    return { query: query, current: active < 0 ? 0 : active + 1, total: matches.length };
  }

  function paintActive() {
    Array.prototype.forEach.call(document.querySelectorAll('mark.roveli-search-match'), function (mark) {
      var isActive = Number(mark.dataset.match) === active;
      mark.classList.toggle('roveli-search-match-active', isActive);
      mark.style.setProperty('background-color', isActive ? '#ffb300' : '#ffe082', 'important');
      mark.style.setProperty('color', '#111', 'important');
    });
  }

  function reveal() {
    if (active >= 0 && matches[active]) {
      var mark = matches[active];
      if (getComputedStyle(root).overflowY === 'hidden') {
        // Paged reading lays the chapter out sideways inside the body, which scrolls instead of the window.
        var page = Math.floor((mark.getBoundingClientRect().left + root.scrollLeft + 1) / window.innerWidth);
        root.scrollLeft = page * window.innerWidth;
        return;
      }
      var top = mark.getBoundingClientRect().top + (window.pageYOffset || document.documentElement.scrollTop) - window.innerHeight * 0.4;
      window.scrollTo({ top: Math.max(0, top), behavior: 'smooth' });
    }
  }

  function search(value) {
    query = String(value || '').trim();
    removeHighlights();
    if (!query) { textChanged(); return result(); }
    var needle = query.toLocaleLowerCase();
    var found = [];
    segments().forEach(function (segment) {
      var lower = segment.text.toLocaleLowerCase();
      var at = lower.indexOf(needle);
      while (at !== -1) {
        found.push({ segment: segment, start: at, end: at + needle.length, index: found.length, first: null });
        at = lower.indexOf(needle, at + needle.length);
      }
    });

    for (var i = found.length - 1; i >= 0; i--) {
      var match = found[i];
      for (var j = match.segment.entries.length - 1; j >= 0; j--) {
        var entry = match.segment.entries[j];
        var start = Math.max(match.start, entry.start);
        var end = Math.min(match.end, entry.end);
        if (start >= end) continue;
        var textNode = entry.node;
        var localStart = start - entry.start;
        var localEnd = end - entry.start;
        if (localEnd < textNode.length) textNode.splitText(localEnd);
        var selected = localStart ? textNode.splitText(localStart) : textNode;
        var mark = document.createElement('mark');
        mark.className = 'roveli-search-match';
        mark.dataset.match = String(match.index);
        selected.parentNode.replaceChild(mark, selected);
        mark.appendChild(selected);
        if (!match.first || start === match.start) match.first = mark;
      }
    }
    matches = found.map(function (match) { return match.first; }).filter(Boolean);
    active = matches.length ? 0 : -1;
    textChanged();
    paintActive();
    reveal();
    return result();
  }

  function move(direction) {
    if (!matches.length) return result();
    active = (active + direction + matches.length) % matches.length;
    paintActive();
    reveal();
    return result();
  }

  window.roveliChapterSearch = {
    search: search,
    move: move,
    refresh: paintActive,
    clear: function () { query = ''; removeHighlights(); textChanged(); return result(); }
  };
}());
