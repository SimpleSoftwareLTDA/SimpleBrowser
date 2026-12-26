package com.simplesoftware.browser.webengine.webview

object Scripts {
    /**
     * The URL of the link (or of the image or media) under the point ([x], [y]) of the cursor, in pixels of
     * the view whose size is [viewWidth] x [viewHeight]; null when there is none.
     *
     * The element is the one the page finds at that point, not the last one that received a mouse move:
     * some WebViews stop sending mouse moves to the page (for example after another window covered it),
     * and the remembered element is then stale.
     *
     * The point is mapped to CSS pixels of the layout viewport through the visual viewport, which covers
     * the view: this accounts for the device pixel ratio and for pinch zoom, and needs no scale from the app.
     */
    fun longPressScript(x: Int, y: Int, viewWidth: Int, viewHeight: Int): String = """
(function() {
  var pointX = ${x}, pointY = ${y}, viewWidth = ${viewWidth}, viewHeight = ${viewHeight};
  function findTarget() {
    if (viewWidth > 0 && viewHeight > 0 && typeof document.elementFromPoint === 'function') {
      var cssX, cssY;
      var viewport = window.visualViewport;
      if (viewport && viewport.width > 0 && viewport.height > 0) {
        cssX = viewport.offsetLeft + pointX * viewport.width / viewWidth;
        cssY = viewport.offsetTop + pointY * viewport.height / viewHeight;
      } else {
        cssX = pointX * window.innerWidth / viewWidth;
        cssY = pointY * window.innerHeight / viewHeight;
      }
      return document.elementFromPoint(cssX, cssY);
    }
    // no usable point: the element remembered by the last touch or mouse move
    return window.TVBRO_activeElement;
  }
  var element = findTarget();
  if (!element || element.nodeType !== 1) return null;
  var link = element.closest ? element.closest('a[href]') : null;
  if (link) return link.href;
  // an image or a media element outside a link: its source, as before. Other elements with a src, such as
  // an iframe, are not a link
  var tag = element.tagName ? String(element.tagName).toUpperCase() : '';
  if (tag === 'IMG' || tag === 'VIDEO' || tag === 'AUDIO' || tag === 'SOURCE') {
    var src = element.currentSrc || element.src;
    if (typeof src === 'string' && src !== '') return src;
  }
  return null;
})()"""
}
