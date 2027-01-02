(function() {
    "use strict";

    var MESSAGE = "WebRTC is disabled while a proxy is enabled.";
    var root = typeof globalThis !== "undefined" ? globalThis : window;

    function BlockedRTCPeerConnection() {
        if (typeof DOMException === "function") {
            throw new DOMException(MESSAGE, "NotAllowedError");
        }
        throw new Error(MESSAGE);
    }

    var NAMES = ["RTCPeerConnection", "webkitRTCPeerConnection", "mozRTCPeerConnection"];
    for (var i = 0; i < NAMES.length; i++) {
        var name = NAMES[i];
        try {
            Object.defineProperty(root, name, {
                value: BlockedRTCPeerConnection,
                writable: false,
                configurable: false,
                enumerable: false
            });
        } catch (e) {
            try {
                root[name] = BlockedRTCPeerConnection;
            } catch (_) {}
        }
    }
})();
