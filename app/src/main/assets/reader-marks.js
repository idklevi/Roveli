(function () {
  'use strict';

  // Highlights and the spoken paragraph are painted with the CSS Custom Highlight API, so the
  // chapter's own markup never changes. Offsets count the same text as the reading locator.
  var SKIP = '#roveli-line-guide-overlay,#roveli-chapter-start-spacer,.kotatsu-chapter-end,script,style,noscript,template';
  var COLORS = { yellow: '255,202,40', green: '102,187,106', blue: '66,165,245', pink: '236,96,144' };
  var canPaint = !!(window.CSS && CSS.highlights && window.Highlight);
  var cache = null;
  var items = [];
  var paragraphs = [];
  var spoken = -1;

  if (canPaint) {
    var style = document.createElement('style');
    style.textContent = Object.keys(COLORS).map(function (name) {
      return '::highlight(roveli-' + name + '){background-color:rgba(' + COLORS[name] + ',.42)}';
    }).join('') + '::highlight(roveli-speech){background-color:rgba(126,140,224,.30)}';
    (document.head || document.body).appendChild(style);
  }

  function text() {
    if (cache) return cache;
    var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT), node, total = 0, nodes = [];
    while ((node = walker.nextNode())) {
      if (!node.length || !node.parentElement || node.parentElement.closest(SKIP)) continue;
      nodes.push({ node: node, start: total, end: total + node.length });
      total += node.length;
    }
    return (cache = { nodes: nodes, total: total });
  }

  function entryAt(offset, isEnd) {
    var nodes = text().nodes, low = 0, high = nodes.length - 1;
    while (low < high) {
      var middle = (low + high) >> 1;
      if (isEnd ? nodes[middle].end < offset : nodes[middle].end <= offset) low = middle + 1; else high = middle;
    }
    return nodes[low];
  }

  function rangeOf(start, end) {
    var first = entryAt(start, false), last = entryAt(end, true);
    if (!first || !last || start >= end) return null;
    var range = document.createRange();
    range.setStart(first.node, Math.max(0, Math.min(first.node.length, start - first.start)));
    range.setEnd(last.node, Math.max(0, Math.min(last.node.length, end - last.start)));
    return range;
  }

  function paint() {
    if (!canPaint) return;
    Object.keys(COLORS).forEach(function (name) {
      var ranges = items.filter(function (item) { return item.color === name; })
        .map(function (item) { return rangeOf(item.start, item.end); }).filter(Boolean);
      if (ranges.length) CSS.highlights.set('roveli-' + name, new Highlight(...ranges));
      else CSS.highlights.delete('roveli-' + name);
    });
    var current = paragraphs[spoken];
    var range = current && rangeOf(current.start, current.end);
    if (range) CSS.highlights.set('roveli-speech', new Highlight(range)); else CSS.highlights.delete('roveli-speech');
  }

  // Paged reading lays the chapter out sideways inside the body, which scrolls instead of the window.
  function isPaged() { return getComputedStyle(document.body).overflowY === 'hidden'; }

  function reveal(start, end, onlyIfNeeded) {
    var range = rangeOf(start, end);
    if (!range) return false;
    var first = range.getClientRects()[0] || range.getBoundingClientRect();
    if (isPaged()) {
      var body = document.body, page = Math.floor((first.left + body.scrollLeft + 1) / innerWidth);
      if (!onlyIfNeeded || Math.round(body.scrollLeft / innerWidth) !== page) body.scrollLeft = page * innerWidth;
      return true;
    }
    var bottom = range.getBoundingClientRect().bottom;
    if (onlyIfNeeded && first.top >= innerHeight * .08 && bottom <= innerHeight * .8) return true;
    window.scrollTo(0, Math.max(0, first.top + scrollY - innerHeight * .2));
    return true;
  }

  document.addEventListener('roveli-text-changed', function () { cache = null; paint(); });

  window.roveliMarks = {
    set: function (value) { items = value || []; paint(); },

    selection: function () {
      var selected = window.getSelection();
      if (!selected || !selected.rangeCount || selected.isCollapsed) return null;
      var range = selected.getRangeAt(0), start = -1, end = -1;
      text().nodes.forEach(function (entry) {
        if (!range.intersectsNode(entry.node)) return;
        var from = entry.node === range.startContainer ? range.startOffset : 0;
        var to = entry.node === range.endContainer ? range.endOffset : entry.node.length;
        if (from >= to) return;
        if (start < 0) start = entry.start + from;
        end = entry.start + to;
      });
      if (start < 0) return null;
      return { start: start, end: end, text: selected.toString().replace(/\s+/g, ' ').trim() };
    },

    clearSelection: function () { var selected = window.getSelection(); if (selected) selected.removeAllRanges(); },

    /** Id of the newest highlight under a point, or null. */
    at: function (x, y) {
      for (var i = items.length - 1; i >= 0; i--) {
        var range = rangeOf(items[i].start, items[i].end);
        var rects = range ? range.getClientRects() : [];
        for (var j = 0; j < rects.length; j++) {
          if (x >= rects[j].left - 2 && x <= rects[j].right + 2 && y >= rects[j].top - 4 && y <= rects[j].bottom + 4) return String(items[i].id);
        }
      }
      return null;
    },

    reveal: function (start, end) { return reveal(start, end, false); },

    /** Finds each spoken paragraph on the page, ignoring white space, which the page and the parser treat differently. */
    setParagraphs: function (values) {
      var plain = '', map = [];
      text().nodes.forEach(function (entry) {
        var value = entry.node.nodeValue;
        for (var i = 0; i < value.length; i++) if (!/\s/.test(value[i])) { plain += value[i]; map.push(entry.start + i); }
      });
      var cursor = 0;
      paragraphs = values.map(function (value) {
        var needle = value.replace(/\s+/g, '');
        var found = needle ? plain.indexOf(needle, cursor) : -1;
        if (found < 0) return null;
        cursor = found + needle.length;
        return { start: map[found], end: map[cursor - 1] + 1 };
      });
      spoken = -1;
      return paragraphs.length;
    },

    firstVisibleParagraph: function () {
      return paragraphs.findIndex(function (paragraph) {
        var range = paragraph && rangeOf(paragraph.start, paragraph.end);
        if (!range) return false;
        return Array.prototype.some.call(range.getClientRects(), function (rect) {
          return isPaged() ? rect.right > 1 : rect.bottom > innerHeight * .06;
        });
      });
    },

    paragraphAt: function (offset) {
      return paragraphs.findIndex(function (paragraph) { return paragraph && paragraph.end > offset; });
    },

    speak: function (index, follow) {
      spoken = index;
      paint();
      var paragraph = paragraphs[index];
      return !!paragraph && (!follow || reveal(paragraph.start, paragraph.end, true));
    }
  };
}());
