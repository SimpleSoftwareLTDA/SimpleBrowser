// The media keys of the remote and the video mode (MediaFrames.kt). WebView runs it in every frame (webview_media.js starts it).
// tvBroWatchMedia(send) reports the state of the media of the frame that the commands go to as a JSON
// string to send ({media: false} when it has none) and returns the function that runs a command; the app sends
// each command to the frame that shows a video in fullscreen, else to the one that plays. Without send (old
// WebViews: the main frame only) it reports nothing and only runs commands.
function tvBroWatchMedia(send) {
    var NO_MEDIA = '{"media":false}';
    var TIME_REPORT_INTERVAL_MS = 5000;
    var TIME_DRIFT_THRESHOLD_S = 1.5;
    var lastPlayed = null;
    var lastState = '';
    var lastTimeReport = 0;
    var lastReportedPos = -1;
    var lastReportedRate = 0;

    function isMediaElement(el) {
        return !!el && (el.tagName === 'VIDEO' || el.tagName === 'AUDIO');
    }

    function isAudible(m) {
        return !m.muted && m.volume !== 0;
    }

    function isPlaying(m) {
        return !m.paused && !m.ended;
    }

    function fullscreenElement() {
        var e = document.fullscreenElement || document.webkitFullscreenElement;
        // an ancestor frame sees the iframe as its fullscreen element: the frame inside holds the media
        return e && e.tagName != 'IFRAME' && e.tagName != 'FRAME' ? e : null;
    }

    function mediaIn(root) {
        if (isMediaElement(root)) return [root];
        return Array.prototype.slice.call(root.querySelectorAll('video, audio'));
    }

    function area(m) {
        var r = m.getBoundingClientRect();
        return r.width * r.height;
    }

    // the playing media, else the one played last, else the largest
    function pick(list) {
        if (!list.length) return null;
        var playing = [];
        for (var i = 0; i < list.length; i++) {
            if (isPlaying(list[i])) playing.push(list[i]);
        }
        if (playing.length) {
            list = playing;
        } else if (lastPlayed && list.indexOf(lastPlayed) >= 0) {
            return lastPlayed;
        }
        if (list.length === 1) return list[0];
        var best = list[0];
        var bestArea = area(best);
        for (var j = 1; j < list.length; j++) {
            var candidateArea = area(list[j]);
            if (candidateArea > bestArea) {
                best = list[j];
                bestArea = candidateArea;
            }
        }
        return best;
    }

    function target() {
        var fs = fullscreenElement();
        var m = fs && pick(mediaIn(fs));
        if (m) return m;
        if (lastPlayed && lastPlayed.isConnected && isPlaying(lastPlayed)) return lastPlayed;
        return pick(mediaIn(document)) || (lastPlayed && lastPlayed.isConnected ? lastPlayed : null);
    }

    function seek(m, position) {
        var end = isFinite(m.duration) ? m.duration : Infinity;
        m.currentTime = Math.max(0, Math.min(end, position));
    }

    // a command, or a command and its number of seconds: 'seekTo:42.5', 'seekBy:-10'
    function command(command) {
        var m = target();
        if (!m) return;
        var parts = String(command).split(':');
        var seconds = parseFloat(parts[1]);
        switch (parts[0]) {
            case 'toggle':
                if (m.paused || m.ended) {
                    var p = m.play();
                    if (p && p.catch) p.catch(function() {});
                } else {
                    m.pause();
                }
                break;
            case 'pause':
                m.pause();
                break;
            case 'stop':
                m.pause();
                m.currentTime = 0;
                break;
            case 'rewind':
                seek(m, m.currentTime - 10);
                break;
            case 'forward':
                seek(m, m.currentTime + 10);
                break;
            case 'seekTo':
                if (isFinite(seconds)) seek(m, seconds);
                break;
            case 'seekBy':
                if (isFinite(seconds)) seek(m, m.currentTime + seconds);
                break;
        }
    }

    function post(state) {
        if (state == lastState) return;
        lastState = state;
        send(state);
    }

    // the media the commands go to: whether it plays, where, how long it is (null: endless or unknown)
    function report() {
        var m = target();
        if (!m) {
            if (lastState === '') return;
            lastTimeReport = 0;
            lastReportedPos = -1;
            lastReportedRate = 0;
            post(NO_MEDIA);
            return;
        }
        var fs = fullscreenElement();
        var playing = isPlaying(m);
        // the position stands still while the media waits for data
        var rate = playing && m.readyState > 2 ? m.playbackRate : 0;
        var position = m.currentTime;
        var state = JSON.stringify({
            media: true,
            playing: playing,
            fullscreen: !!(fs && (fs == m || fs.contains(m))),
            position: position,
            duration: isFinite(m.duration) ? m.duration : null,
            rate: rate,
            // no sound: previews and ads mostly play muted
            muted: m.muted || m.volume === 0,
            // what it plays: its address, or a stream of the page (Media Source Extensions)
            src: /^https?:/i.test(m.currentSrc) ? m.currentSrc : null,
            mse: /^blob:/i.test(m.currentSrc)
        });
        if (state != lastState) {
            lastTimeReport = Date.now();
            lastReportedPos = position;
            lastReportedRate = rate;
            lastState = state;
            send(state);
        }
    }

    // the app moves the position on by itself while the media plays: only send periodic or meaningful drift corrections
    function reportTime() {
        if (lastState === '') {
            report();
            return;
        }
        var m = target();
        if (!m) {
            report();
            return;
        }
        var now = Date.now();
        var playing = isPlaying(m);
        var rate = playing && m.readyState > 2 ? m.playbackRate : 0;
        var elapsedS = (now - lastTimeReport) / 1000;
        var expected = lastReportedPos + elapsedS * lastReportedRate;
        var drifted = lastReportedPos < 0 || Math.abs(m.currentTime - expected) > TIME_DRIFT_THRESHOLD_S;
        if (now - lastTimeReport < TIME_REPORT_INTERVAL_MS && rate === lastReportedRate && !drifted) return;
        report();
    }

    if (!send) return command;
    // media events do not bubble, but the window gets them while they are captured
    ['play', 'pause', 'ended', 'emptied', 'seeked', 'playing', 'waiting', 'ratechange', 'durationchange',
            'loadedmetadata', 'volumechange', 'timeupdate'].forEach(function(type) {
        window.addEventListener(type, function(e) {
            if (!isMediaElement(e.target)) return;
            if (type == 'play') {
                // avoid letting a muted preview/ad hijack commands from an audible playing video
                if (isAudible(e.target) || !lastPlayed || !lastPlayed.isConnected || !isPlaying(lastPlayed) || !isAudible(lastPlayed)) {
                    lastPlayed = e.target;
                }
            } else if (type == 'emptied' && e.target === lastPlayed) {
                lastPlayed = null;
            }
            if (type == 'timeupdate') reportTime(); else report();
        }, true);
    });
    ['fullscreenchange', 'webkitfullscreenchange'].forEach(function(type) {
        window.addEventListener(type, report, true);
    });
    // a frame that goes away (or into the back-forward cache) has no media for the app
    window.addEventListener('pagehide', function() {
        lastPlayed = null;
        if (lastState === '') return;
        post(NO_MEDIA);
        lastState = '';
        lastTimeReport = 0;
        lastReportedPos = -1;
        lastReportedRate = 0;
    }, true);
    window.addEventListener('pageshow', function(e) {
        if (e.persisted) report();
    }, true);
    return command;
}
