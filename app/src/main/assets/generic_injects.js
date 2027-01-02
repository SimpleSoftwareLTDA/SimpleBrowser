(function() {
    "use strict";

    var MAX_BLOB_BYTES = 12 * 1024 * 1024;

    function deepTarget(e) {
        if (e && typeof e.composedPath === "function") {
            var path = e.composedPath();
            if (path && path.length > 0) return path[0];
        }
        return e ? e.target : null;
    }

    function deepActiveElement() {
        var el = document.activeElement;
        while (el && el.shadowRoot && el.shadowRoot.activeElement) {
            el = el.shadowRoot.activeElement;
        }
        return el;
    }

    function findBlobLink(node) {
        if (!node) return null;
        if (typeof node.closest === "function") {
            return node.closest("a[href]");
        }
        var cur = node;
        while (cur) {
            if (cur.tagName && cur.tagName.toUpperCase() === "A" && cur.attributes && cur.attributes.href) {
                return cur;
            }
            cur = cur.parentNode;
        }
        return null;
    }

    // Blob downloads: WebView cannot hand a blob: URL to the download listener, so a click on a blob link reads the blob and passes its data to the app.
    if (!window.tvBroClicksListener && typeof location !== "undefined" && /^https?:$/.test(location.protocol)) {
        window.tvBroClicksListener = function(e) {
            if (!e || e.defaultPrevented || (typeof e.button === "number" && e.button !== 0)) return;
            var link = findBlobLink(deepTarget(e));
            if (!link || !link.attributes || !link.attributes.href) return;
            var url = link.attributes.href.value;
            if (!url || !url.toLowerCase().startsWith("blob:")) return;
            if (!window.TVBroBlobDownload || typeof window.TVBroBlobDownload.postMessage !== "function") return;
            var fileName = link.download;
            var xhr = new XMLHttpRequest();
            xhr.open("GET", url, true);
            xhr.responseType = "blob";
            xhr.onload = function() {
                if (this.status !== 200) return;
                var blob = this.response;
                if (!blob || blob.size > MAX_BLOB_BYTES) return;
                var reader = new FileReader();
                reader.onloadend = function() {
                    const base64data = reader.result;
                    if (typeof base64data === "string" &&
                        window.TVBroBlobDownload && typeof window.TVBroBlobDownload.postMessage === "function") {
                        window.TVBroBlobDownload.postMessage(JSON.stringify({
                            base64: base64data,
                            fileName: fileName,
                            url: url,
                            mimeType: blob.type
                        }));
                    }
                };
                reader.readAsDataURL(blob);
            };
            xhr.onerror = function() {};
            xhr.onabort = function() {};
            xhr.send();
            e.stopPropagation();
            e.preventDefault();
        };
        document.addEventListener("click", window.tvBroClicksListener);
    }

    // Context menu: remember the element under a touch or the virtual cursor, so a long press can open a menu for it.
    if (window.tvBroTvUi !== false && !window.tvBroPointerListener) {
        window.tvBroPointerListener = true;
        window.addEventListener("touchstart", function(e) {
            window.TVBRO_activeElement = deepTarget(e);
        }, {passive: true});
        // the virtual cursor is a mouse for pages in the desktop view: its long press touches nothing
        window.addEventListener("mousemove", function(e) {
            window.TVBRO_activeElement = deepTarget(e);
        }, {capture: true, passive: true});
    }

    // Virtual keyboard and IME support for TV remote navigation
    if (window.tvBroTvUi !== false && !window.tvBroImeListener) {
        window.tvBroImeListener = true;
        var softInputRequested = false;
        var lastFocusedEditable = null;
        var lastFocusInTime = 0;

        function isEditableElement(el) {
            if (!el || el.disabled || el.readOnly) return false;
            var tag = el.tagName ? el.tagName.toUpperCase() : "";
            if (tag === "INPUT") {
                var type = (el.type || "").toLowerCase();
                return type !== "button" && type !== "submit" && type !== "reset" &&
                       type !== "checkbox" && type !== "radio" && type !== "image" &&
                       type !== "file" && type !== "range" && type !== "color" && type !== "hidden";
            }
            if (tag === "TEXTAREA") return true;
            if (el.isContentEditable) return true;
            if (el.getAttribute) {
                var contentEditable = el.getAttribute("contenteditable");
                if (contentEditable !== null && contentEditable !== undefined) {
                    var lowered = String(contentEditable).toLowerCase();
                    if (lowered === "" || lowered === "true" || lowered === "plaintext-only") return true;
                }
            }
            return false;
        }

        function requestSoftInput(el) {
            if (window.SimpleBrowser && window.SimpleBrowser.requestSoftInput) {
                softInputRequested = true;
                lastFocusedEditable = el;
                window.SimpleBrowser.requestSoftInput();
            }
        }

        document.addEventListener("focusin", function(e) {
            var target = deepTarget(e);
            if (isEditableElement(target)) {
                lastFocusInTime = Date.now();
                requestSoftInput(target);
            }
        }, true);

        document.addEventListener("click", function(e) {
            var target = deepTarget(e);
            if (!isEditableElement(target)) return;
            // Skip the synthetic click that immediately follows focusin on the same editable element
            if (target === lastFocusedEditable && softInputRequested && (Date.now() - lastFocusInTime) < 500) {
                return;
            }
            requestSoftInput(target);
        }, true);

        document.addEventListener("focusout", function(e) {
            var target = deepTarget(e);
            if (!softInputRequested || !isEditableElement(target)) return;
            if (e.relatedTarget && isEditableElement(e.relatedTarget)) return;
            setTimeout(function() {
                if (!isEditableElement(deepActiveElement())) {
                    softInputRequested = false;
                    lastFocusedEditable = null;
                    if (window.SimpleBrowser && window.SimpleBrowser.onInputBlurred) {
                        window.SimpleBrowser.onInputBlurred();
                    }
                }
            }, 100);
        }, true);

        // The keyboard covers the bottom of the page: a field focused by the page itself can be behind it
        if (window.visualViewport) {
            var lastViewportHeight = window.visualViewport.height;
            window.visualViewport.addEventListener("resize", function() {
                var viewport = window.visualViewport;
                var shrunk = viewport.height < lastViewportHeight;
                lastViewportHeight = viewport.height;
                if (!shrunk || viewport.height >= window.innerHeight - 1) return;
                var field = deepActiveElement();
                if (!isEditableElement(field) || !field.scrollIntoView) return;
                if (field.getBoundingClientRect().bottom > viewport.offsetTop + viewport.height) {
                    field.scrollIntoView({block: "nearest"});
                }
            });
        }
    }

    // Embedded video iframes: let the player go fullscreen. A player inside an iframe can only enter fullscreen
    // when the iframe allows it, with the allowfullscreen attribute or with fullscreen in its allow list.
    if (window.simpleBrowserVideoIframeFullscreen) return;
    window.simpleBrowserVideoIframeFullscreen = true;

    var VIDEO_HOSTS = [
        "youtube.com", "youtube-nocookie.com", "youtu.be", "vimeo.com", "dailymotion.com", "dai.ly",
        "twitch.tv", "vk.com", "vkvideo.ru", "rutube.ru", "ok.ru", "coub.com", "kinescope.io",
        "streamable.com", "wistia.com", "wistia.net", "loom.com", "bilibili.com"
    ];
    var PLAYER_PATH = /(^|\/)(embed|embeds|player|video|videos)(\/|$)/i;

    function hostIsVideoSite(host) {
        host = host.toLowerCase();
        for (var i = 0; i < VIDEO_HOSTS.length; i++) {
            var known = VIDEO_HOSTS[i];
            if (host === known || host.slice(-(known.length + 1)) === "." + known) return true;
        }
        return false;
    }

    function isVideoIframe(frame) {
        var src = (frame.getAttribute("src") || "").trim();
        // a lazy loaded iframe keeps a placeholder in src and the real address in data-src
        if (!src || src === "about:blank" || src.slice(0, 5).toLowerCase() === "data:") {
            src = (frame.getAttribute("data-src") || "").trim();
        }
        if (!src || src === "about:blank") return false;
        var url;
        try {
            url = new URL(src, document.baseURI);
        } catch (e) {
            return false;
        }
        return hostIsVideoSite(url.hostname) || PLAYER_PATH.test(url.pathname);
    }

    function featureName(directive) {
        return directive.replace(/^\s+|\s+$/g, "").split(/\s+/)[0].toLowerCase();
    }

    function allowVideoFullscreen(frame) {
        if (!isVideoIframe(frame)) return;
        if (!frame.hasAttribute("allowfullscreen")) frame.setAttribute("allowfullscreen", "");
        var allow = frame.getAttribute("allow") || "";
        var directives = [];
        var names = Object.create(null);
        var parts = allow.split(";");
        for (var i = 0; i < parts.length; i++) {
            var directive = parts[i].replace(/^\s+|\s+$/g, "");
            if (!directive) continue;
            directives.push(directive);
            names[featureName(directive)] = true;
        }
        var missing = [];
        if (!names["fullscreen"]) missing.push("fullscreen");
        if (!names["autoplay"]) missing.push("autoplay");
        // rewrite only when something is missing, so a patched iframe is left as it is
        if (missing.length) frame.setAttribute("allow", directives.concat(missing).join("; "));
    }

    function applyTo(node) {
        // the document itself (nodeType 9) is scanned for the iframes already in the page
        if (!node || (node.nodeType !== 1 && node.nodeType !== 9)) return;
        if (node.tagName === "IFRAME") allowVideoFullscreen(node);
        // leaf elements cannot contain nested iframes; avoid querySelectorAll on every DOM insert
        if (node.nodeType === 1 && node.childElementCount === 0) return;
        if (!node.querySelectorAll) return;
        var frames = node.querySelectorAll("iframe");
        for (var i = 0; i < frames.length; i++) allowVideoFullscreen(frames[i]);
    }

    if (document.documentElement) applyTo(document);

    if (!window.simpleBrowserVideoIframeObserver && typeof MutationObserver !== "undefined") {
        // only src and data-src changes are watched besides inserted nodes: the attributes written above
        // never trigger this observer again
        window.simpleBrowserVideoIframeObserver = new MutationObserver(function(records) {
            for (var i = 0; i < records.length; i++) {
                var record = records[i];
                if (record.type === "attributes") {
                    if (record.target.tagName === "IFRAME") allowVideoFullscreen(record.target);
                    continue;
                }
                var added = record.addedNodes;
                for (var j = 0; j < added.length; j++) {
                    var node = added[j];
                    if (node.nodeType !== 1) continue;
                    if (node.tagName === "IFRAME") {
                        allowVideoFullscreen(node);
                    } else if (node.childElementCount !== 0) {
                        applyTo(node);
                    }
                }
            }
        });
        window.simpleBrowserVideoIframeObserver.observe(document, {
            childList: true, subtree: true, attributes: true, attributeFilter: ["src", "data-src"]
        });
    }
})();
