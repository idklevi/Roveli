(function () {
  'use strict';
  if (window.roveliLineGuide) return;
  var state = { enabled: false, dim: 75, lines: 1, follow: true, animate: true, safeTop: 0, safeBottom: 0, bg: '#000000', anchor: null, anchorVersion: 0, region: null, maskTop: 0, maskBottom: 0, lastFollowReason: 'initial', nodeStarts: new WeakMap(), cachedLines: [], lastScrollY: 0, lastObservedScrollY: 0, diagnostics: false, diagnosticFrames: [], timer: 0, dragging: false, navigating: false, queuedSteps: [] };
  var mask, scrollFrame = 0;
  function recordDiagnostic(event) {
    if (!state.diagnostics || state.diagnosticFrames.length >= 420) return;
    if (event.t == null) event.t = Math.round(performance.now());
    event.y = Math.round(scrollY * 100) / 100;
    event.a = lineIdentifier(state.anchor);
    event.v = state.anchorVersion;
    event.navigating = state.navigating;
    event.queued = state.queuedSteps.length;
    state.diagnosticFrames.push(event);
  }
  function setAnchor(point, reason) {
    if (!point) return false;
    var previous = lineIdentifier(state.anchor), next = lineIdentifier(point);
    state.anchor = point;
    state.anchorVersion++;
    recordDiagnostic({ type: 'anchor', p: previous, c: next, reason: reason || 'unspecified', mode: state.dragging ? 'drag' : state.navigating ? 'auto-scroll' : 'explicit-or-init' });
    return true;
  }
  function cancelPendingScrollFrame() {
    if (!scrollFrame) return;
    cancelAnimationFrame(scrollFrame);
    scrollFrame = 0;
    state.lastObservedScrollY = scrollY;
    recordDiagnostic({ type: 'follow-frame-cancelled', reason: 'explicit-input' });
  }
  function excluded(node) {
    var p = node && node.parentElement;
    return !p || !node.nodeValue || !node.nodeValue.trim() || p.closest('#roveli-line-guide-overlay,#roveli-chapter-start-spacer,.kotatsu-chapter-end,script,style,noscript,[hidden],[aria-hidden="true"]');
  }
  function allText() {
    var nodes = [], total = 0, walk = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT), n;
    while ((n = walk.nextNode())) if (!excluded(n)) { nodes.push({ node: n, start: total }); total += n.length; }
    return { nodes: nodes, total: total };
  }
  function rangeFor(node, start, end) { var r = document.createRange(); r.setStart(node, start); r.setEnd(node, end); return r; }
  function intersectsViewport(node) {
    var p = node.parentElement;
    while (p && p !== document.body) {
      var b = p.getBoundingClientRect();
      if (b.width > 0 && b.height > 0) return b.bottom >= -80 && b.top <= innerHeight + 80 && b.right >= 0 && b.left <= innerWidth;
      p = p.parentElement;
    }
    return true;
  }
  function lineAt(x, y) {
    var r = document.caretRangeFromPoint ? document.caretRangeFromPoint(x, y) : null;
    if (!r || r.startContainer.nodeType !== 3 || excluded(r.startContainer)) return null;
    var box = rangeFor(r.startContainer, r.startOffset, Math.min(r.startOffset + 1, r.startContainer.length)).getBoundingClientRect();
    if (!box || box.width <= 0 || box.height <= 0) box = r.getBoundingClientRect();
    if (!box || box.height <= 0) return null;
    var start = state.nodeStarts.get(r.startContainer);
    if (start === undefined) {
      var flat = allText();
      for (var i = 0; i < flat.nodes.length; i++) {
        state.nodeStarts.set(flat.nodes[i].node, flat.nodes[i].start);
        if (flat.nodes[i].node === r.startContainer) start = flat.nodes[i].start;
      }
    }
    return { top: box.top, bottom: box.bottom, left: box.left, right: box.right, offset: (start || 0) + r.startOffset, node: r.startContainer, local: r.startOffset };
  }
  function ensureMasks() {
    if (mask && mask.isConnected) return;
    mask = document.createElement('div');
    mask.id = 'roveli-line-guide-overlay';
    mask.style.cssText = 'position:fixed;inset:0;z-index:2147483000;pointer-events:none;background:transparent;';
    document.documentElement.appendChild(mask);
  }
  function setMask(regionTop, regionBottom) {
    var rgb = state.bg.match(/^#([0-9a-f]{3}|[0-9a-f]{4}|[0-9a-f]{6}|[0-9a-f]{8})$/i), channels;
    if (rgb) {
      var hex = rgb[1];
      if (hex.length < 5) hex = hex.split('').map(function (c) { return c + c; }).join('');
      channels = [parseInt(hex.slice(0, 2), 16), parseInt(hex.slice(2, 4), 16), parseInt(hex.slice(4, 6), 16), hex.length === 8 ? parseInt(hex.slice(6, 8), 16) / 255 : 1];
    } else {
      var parsed = state.bg.match(/^rgba?\(\s*([\d.]+)[, ]+([\d.]+)[, ]+([\d.]+)(?:\s*[,/]\s*([\d.]+)%?\s*)?\)$/i);
      channels = parsed ? [Number(parsed[1]), Number(parsed[2]), Number(parsed[3]), parsed[4] === undefined ? 1 : Number(parsed[4]) * (parsed[4].indexOf('%') >= 0 ? .01 : 1)] : [0, 0, 0, 1];
    }
    var color = 'rgba(' + channels[0] + ',' + channels[1] + ',' + channels[2] + ',' + (channels[3] * Math.max(0, Math.min(95, state.dim)) / 100) + ')';
    var top = Math.max(0, Math.min(innerHeight, regionTop));
    var bottom = Math.max(top, Math.min(innerHeight, regionBottom));
    state.maskTop = top;
    state.maskBottom = bottom;
    mask.style.backgroundImage = 'linear-gradient(to bottom,' + color + ' 0px,' + color + ' ' + top + 'px,transparent ' + top + 'px,transparent ' + bottom + 'px,' + color + ' ' + bottom + 'px,' + color + ' 100%)';
  }
  function render(fast) {
    ensureMasks();
    if (!state.enabled || !state.anchor) { mask.style.backgroundImage = 'none'; return; }
    var flat = null, anchor = Math.max(0, state.anchor.offset | 0), node = state.anchor.node, local = state.anchor.local | 0;
    if (!node || !node.isConnected) {
      flat = allText(); state.nodeStarts = new WeakMap(); node = null; local = 0;
      for (var i = 0; i < flat.nodes.length; i++) {
        state.nodeStarts.set(flat.nodes[i].node, flat.nodes[i].start);
        if (anchor <= flat.nodes[i].start + flat.nodes[i].node.length) { node = flat.nodes[i].node; local = anchor - flat.nodes[i].start; break; }
      }
      if (node) setAnchor({ offset: anchor, node: node, local: local }, 'detached-anchor-recovery');
    }
    if (!node) { mask.style.backgroundImage = 'none'; return; }
    var range = rangeFor(node, Math.min(local, node.length), Math.min(local + 1, node.length)), rect = range.getBoundingClientRect();
    if (!rect || !rect.height) { state.region = null; mask.style.backgroundImage = 'none'; return; }
    state.anchor.top = rect.top; state.anchor.bottom = rect.bottom; state.anchor.left = rect.left; state.anchor.right = rect.right;
    var anchorVisible = rect.bottom > 0 && rect.top < innerHeight;
    if (!fast) {
      if (!flat) flat = allText();
      state.nodeStarts = new WeakMap();
      for (var n = 0; n < flat.nodes.length; n++) state.nodeStarts.set(flat.nodes[n].node, flat.nodes[n].start);
      var seen = {}, lines = [];
      for (var j = 0; j < flat.nodes.length; j++) {
        if (!intersectsViewport(flat.nodes[j].node)) continue;
        var rs = rangeFor(flat.nodes[j].node, 0, flat.nodes[j].node.length).getClientRects();
        for (var k = 0; k < rs.length; k++) {
          var q = rs[k], cy = (q.top + q.bottom) / 2, key = Math.round(cy * 2);
          if (q.width <= 0 || q.height <= 0 || q.top < state.safeTop || q.bottom > innerHeight - state.safeBottom || seen[key]) continue;
          var point = lineAt(q.left + 1, cy) || lineAt((q.left + q.right) / 2, cy) || lineAt(q.right - 1, cy);
          if (point) { seen[key] = true; lines.push({ top: q.top, bottom: q.bottom, center: cy, left: q.left, right: q.right, node: point.node, local: point.local, offset: point.offset }); }
        }
      }
      lines.sort(function (a, b) { return a.center - b.center; });
      state.cachedLines = lines;
      state.lastScrollY = scrollY;
    } else if (state.lastScrollY !== scrollY) {
      var delta = state.lastScrollY - scrollY;
      state.cachedLines.forEach(function (line) { line.top += delta; line.bottom += delta; line.center += delta; });
      state.lastScrollY = scrollY;
    }
    if (!anchorVisible) {
      state.region = { top: rect.top, bottom: rect.bottom, lineTop: rect.top, lineBottom: rect.bottom };
      mask.style.backgroundImage = 'none';
      return;
    }
    var center = (rect.top + rect.bottom) / 2;
    var before = state.cachedLines.filter(function (line) { return line.center < center; }).reverse();
    var after = state.cachedLines.filter(function (line) { return line.center >= center; });
    var count = Math.max(1, Math.min(3, state.lines | 0)), regionTop = rect.top, regionBottom = rect.bottom;
    for (var m = 1; m < count; m++) {
      var up = before[m - 1], down = after[m - 1];
      if (up) regionTop = Math.min(regionTop, up.top);
      if (down) regionBottom = Math.max(regionBottom, down.bottom);
    }
    state.region = { top: regionTop, bottom: regionBottom, lineTop: rect.top, lineBottom: rect.bottom };
    setMask(regionTop, regionBottom);
  }
  function lineIdentifier(point) {
    if (!point || point.offset == null || !state.cachedLines.length) return point && point.offset;
    var best = null, distance = Infinity;
    state.cachedLines.forEach(function (line) {
      var delta = Number(point.offset) - line.offset;
      if (delta >= 0 && delta < distance) { distance = delta; best = line; }
    });
    return best ? best.offset : point.offset;
  }
  function refreshLines() {
    if (!state.enabled) return;
    if (!state.anchor && !state.dragging && !state.navigating) setAnchor(lineAt(innerWidth * .5, innerHeight * .42) || lineAt(innerWidth * .5, innerHeight * .5), 'initial-follow-position');
    render(false);
  }
  function followLine(direction) {
    if (!state.anchor) { state.lastFollowReason = 'no-anchor'; return lineAt(innerWidth * .5, innerHeight * .42) || lineAt(innerWidth * .5, innerHeight * .5); }
    if (!direction) { state.lastFollowReason = 'no-scroll'; return null; }
    if (!state.anchor.node || !state.anchor.node.isConnected) { state.lastFollowReason = 'anchor-recovery'; return lineAt(innerWidth * .5, innerHeight * .42) || lineAt(innerWidth * .5, innerHeight * .5); }
    var rect = rangeFor(state.anchor.node, Math.min(state.anchor.local, state.anchor.node.length), Math.min(state.anchor.local + 1, state.anchor.node.length)).getBoundingClientRect();
    if (!rect || rect.height <= 0) { state.lastFollowReason = 'invalid-geometry'; return null; }
    var focusY = innerHeight * .42, hysteresis = rect.height * .25;
    var crossed = direction > 0 ? rect.bottom < focusY - hysteresis : rect.top > focusY + hysteresis;
    state.lastFollowReason = crossed ? (direction > 0 ? 'forward-threshold' : 'reverse-threshold') : 'inside-hysteresis';
    if (!crossed) return null;
    var candidate = lineAt(innerWidth * .5, focusY) || lineAt(innerWidth * .5, innerHeight * .5);
    var currentId = lineIdentifier(state.anchor), candidateId = lineIdentifier(candidate);
    if (!candidate || (direction > 0 ? candidateId <= currentId : candidateId >= currentId)) { state.lastFollowReason = 'candidate-not-ahead'; return null; }
    return candidate;
  }
  function schedule() { clearTimeout(state.timer); state.timer = setTimeout(refreshLines, 140); }
  function selectAt(x, y) { var line = lineAt(x, y); if (!line) return false; setAnchor(line, state.dragging ? 'direct-drag' : 'explicit-line-selection'); render(true); return true; }
  function currentLineIndex() {
    if (!state.anchor || !state.cachedLines.length) return -1;
    var activeId = lineIdentifier(state.anchor), best = -1, distance = Infinity;
    for (var i = 0; i < state.cachedLines.length; i++) {
      if (state.cachedLines[i].offset === activeId) return i;
      var d = Math.abs(state.cachedLines[i].offset - activeId);
      if (d < distance) { distance = d; best = i; }
    }
    return best;
  }
  function stepVisible(direction) {
    render(false);
    var center = state.anchor ? (state.anchor.top + state.anchor.bottom) / 2 : innerHeight / 2;
    var current = currentLineIndex(), target = current + direction;
    if (center < 0) target = direction > 0 ? state.cachedLines.findIndex(function (line) { return line.offset > state.anchor.offset; }) : -1;
    else if (center > innerHeight) {
      target = -1;
      if (direction < 0) for (var i = 0; i < state.cachedLines.length; i++) if (state.cachedLines[i].offset < state.anchor.offset) target = i;
    }
    if (target < 0 || target >= state.cachedLines.length) return false;
    var line = state.cachedLines[target];
    setAnchor({ offset: line.offset, node: line.node, local: line.local }, 'explicit-step-' + (direction > 0 ? 'down' : 'up'));
    render(false);
    return true;
  }
  function canScroll(direction) {
    var maxScroll = Math.max(0, Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0) - innerHeight);
    return direction < 0 ? scrollY > 0 : scrollY < maxScroll - 1;
  }
  function finishNavigation() {
    state.navigating = false;
    while (state.queuedSteps.length) {
      var next = state.queuedSteps.shift();
      if (stepVisible(next)) continue;
      if (canScroll(next)) { scrollForStep(next, 0); return; }
    }
  }
  function scrollForStep(direction, attempt) {
    if (!canScroll(direction) || attempt > 24) { finishNavigation(); return; }
    render(false);
    var safeTop = Math.max(0, Math.min(innerHeight - 1, state.safeTop));
    var safeBottom = Math.max(safeTop + 1, Math.min(innerHeight, innerHeight - state.safeBottom));
    var focusCenter = state.region ? (state.region.top + state.region.bottom) / 2 : innerHeight / 2;
    var desired = safeTop + (safeBottom - safeTop) * .5;
    var delta = focusCenter - desired;
    if ((direction > 0 && delta < innerHeight * .2) || (direction < 0 && delta > -innerHeight * .2)) delta = direction * Math.min(innerHeight * .45, (safeBottom - safeTop) * .7);
    state.navigating = true;
    var before = scrollY;
    window.scrollBy({ top: delta, behavior: state.animate ? 'smooth' : 'auto' });
    var last = scrollY, stable = 0, checks = 0;
    function wait() {
      if (scrollY === last) stable++; else { last = scrollY; stable = 0; }
      if (stable >= 3 || checks++ >= 40) {
        render(false);
        if (stepVisible(direction)) finishNavigation();
        else if (scrollY !== before && canScroll(direction)) scrollForStep(direction, attempt + 1);
        else finishNavigation();
      } else setTimeout(wait, 50);
    }
    setTimeout(wait, 50);
  }
  function navigateAt(x, y) {
    if (!state.enabled || !state.anchor || !state.region) return 'none';
    if (!state.navigating) cancelPendingScrollFrame();
    render(true);
    if (y >= state.region.top && y <= state.region.bottom) {
      recordDiagnostic({ type: 'tap', mode: 'immersive-toggle', result: 'focused', requestedDirection: 0 });
      return 'focused';
    }
    var direction = y < state.region.top ? -1 : 1;
    var before = lineIdentifier(state.anchor);
    if (state.navigating) {
      state.queuedSteps.push(direction);
      recordDiagnostic({ type: 'tap', mode: 'queued-explicit-navigation', requestedDirection: direction, p: before, result: 'scrolling', hysteresis: 'bypassed' });
      return 'scrolling';
    }
    if (stepVisible(direction)) {
      recordDiagnostic({ type: 'tap', mode: 'explicit-navigation', requestedDirection: direction, p: before, target: lineIdentifier(state.anchor), result: 'moved', hysteresis: 'bypassed' });
      return 'moved';
    }
    if (!canScroll(direction)) {
      recordDiagnostic({ type: 'tap', mode: 'explicit-navigation', requestedDirection: direction, p: before, result: 'edge', hysteresis: 'bypassed' });
      return 'edge';
    }
    scrollForStep(direction, 0);
    recordDiagnostic({ type: 'tap', mode: 'explicit-auto-scroll', requestedDirection: direction, p: before, result: 'scrolling', hysteresis: 'bypassed' });
    return 'scrolling';
  }
  var touchY = 0, touchStartedAt = 0, dragCandidate = false, moved = false;
  document.addEventListener('touchstart', function (e) {
    if (!state.enabled || e.touches.length !== 1) return;
    var t = e.touches[0], active = state.anchor && Math.abs(t.clientY - ((state.anchor.top + state.anchor.bottom) / 2)) < 24;
    if (active && lineAt(t.clientX, t.clientY)) { dragCandidate = true; touchStartedAt = Date.now(); touchY = t.clientY; moved = false; }
  }, { passive: true });
  document.addEventListener('touchmove', function (e) {
    if ((!dragCandidate && !state.dragging) || e.touches.length !== 1) return;
    if (Date.now() - touchStartedAt >= 500) { dragCandidate = false; return; }
    var t = e.touches[0];
    if (Math.abs(t.clientY - touchY) > 7) {
      state.dragging = true; dragCandidate = false; moved = true; e.preventDefault(); selectAt(t.clientX, t.clientY);
      var safeTop = Math.max(0, state.safeTop), safeBottom = Math.max(safeTop, innerHeight - state.safeBottom);
      var edge = (safeBottom - safeTop) * .08, step = Math.max(8, (safeBottom - safeTop) * .02);
      if (t.clientY < safeTop + edge) window.scrollBy(0, -step);
      else if (t.clientY > safeBottom - edge) window.scrollBy(0, step);
    }
  }, { passive: false });
  document.addEventListener('touchend', function () { state.dragging = false; dragCandidate = false; }, { passive: true });
  document.addEventListener('touchcancel', function () { state.dragging = false; dragCandidate = false; }, { passive: true });
  window.addEventListener('scroll', function () {
    var followAtEvent = state.enabled && state.follow && !state.navigating && !state.dragging;
    var anchorVersionAtEvent = state.anchorVersion;
    if (!scrollFrame) scrollFrame = requestAnimationFrame(function (timestamp) {
      scrollFrame = 0;
      var previousLine = lineIdentifier(state.anchor);
      var previousScrollY = state.lastObservedScrollY;
      var direction = scrollY > previousScrollY ? 1 : scrollY < previousScrollY ? -1 : 0;
      var following = followAtEvent && anchorVersionAtEvent === state.anchorVersion && state.enabled && state.follow && !state.navigating && !state.dragging;
      var line = following ? followLine(direction) : null;
      if (line) setAnchor(line, state.lastFollowReason);
      render(true);
      state.lastObservedScrollY = scrollY;
      recordDiagnostic({ type: 'scroll-frame', t: Math.round(timestamp), mode: following ? 'passive-follow' : 'follow-paused', d: direction, p: previousLine, c: line && lineIdentifier(line), r: following ? state.lastFollowReason : 'follow-paused', anchorVersionAtEvent: anchorVersionAtEvent, anchorVersionAtFrame: state.anchorVersion, top: state.region && Math.round(state.region.top * 100) / 100, bottom: state.region && Math.round(state.region.bottom * 100) / 100 });
    });
    if (!state.navigating) schedule();
  }, { passive: true });
  window.addEventListener('resize', function () { requestAnimationFrame(render); }, { passive: true });
  window.roveliLineGuide = {
    configure: function (enabled, dim, lines, follow, bg, animate, safeTop, safeBottom) { state.enabled = !!enabled; state.dim = Number(dim); state.lines = Number(lines); state.follow = !!follow; state.animate = animate !== false; state.safeTop = Number(safeTop) || 0; state.safeBottom = Number(safeBottom) || 0; state.bg = bg || '#000000'; state.lastObservedScrollY = scrollY; if (state.enabled && !state.anchor) refreshLines(); else render(); },
    selectAt: selectAt,
    navigateAt: navigateAt,
    isNavigating: function () { return state.navigating || state.queuedSteps.length > 0; },
    getAnchor: function () { return state.anchor ? JSON.stringify({ offset: state.anchor.offset, top: state.anchor.top }) : null; },
    geometry: function () { return JSON.stringify({ enabled: state.enabled, dim: state.dim, lines: state.lines, region: state.region, offset: state.anchor && state.anchor.offset, activeLineId: lineIdentifier(state.anchor), visibleLineOffsets: state.cachedLines.map(function (line) { return line.offset; }), visibleLineRects: state.cachedLines.map(function (line) { return { left: line.left, right: line.right, center: line.center }; }), topMask: state.region ? Math.max(0, state.region.top) + 'px' : '0px', bottomMask: state.region ? Math.max(0, innerHeight - state.region.bottom) + 'px' : '0px', maskTop: state.maskTop, maskBottom: state.maskBottom, overlay: mask.style.backgroundImage, overlayCount: document.querySelectorAll('#roveli-line-guide-overlay').length }); },
    restore: function (offset) { setAnchor({ offset: Number(offset) || 0, top: 0, bottom: 0 }, 'position-restoration'); requestAnimationFrame(render); },
    diagnostics: function (enabled) { state.diagnostics = !!enabled; state.diagnosticFrames = []; state.lastObservedScrollY = scrollY; return 'ok'; },
    diagnosticFrames: function () { return JSON.stringify(state.diagnosticFrames); },
    relayout: function () { requestAnimationFrame(render); },
    refresh: function () { refreshLines(); }
  };
  ensureMasks();
})();
