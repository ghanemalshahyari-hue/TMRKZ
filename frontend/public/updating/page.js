// The waiting page (ADR-161). /updating/live.json is written by what does the work (start.sh, ops/local/workspace/backend-run.sh):
//   {"state":"running","step":"build","from":5,"to":65,"pace":180,"started":<epoch>,"at":<epoch>}
// The bar goes from «from» towards «to» at the step's usual pace and never reaches «to» before the step is done. Without the
// file (a restart, not an update) the page says only that the program is paused.
(function () {
  var inApp = window.parent !== window && /[?&]in=app\b/.test(location.search); // over an open screen: the screen decides when it goes
  try { if (localStorage.getItem('tmrkz-theme') === 'dark') document.documentElement.setAttribute('data-theme', 'dark'); } catch (e) { /* storage closed */ }
  var el = function (id) { return document.getElementById(id); };
  function since(min) {
    if (min < 1) return 'بدأ الآن';
    if (min === 1) return 'بدأ قبل دقيقة';
    if (min === 2) return 'بدأ قبل دقيقتين';
    return 'بدأ قبل ' + min + (min <= 10 ? ' دقائق' : ' دقيقة');
  }
  function show(d, now) {
    var on = d && d.state === 'running' && now - d.at < 3 * 3600;
    el('title').textContent = on ? 'جارٍ تحديث تمركز' : 'تمركز متوقف لحظات';
    el('bar').className = on ? 'bar known' : 'bar';
    if (!on) {
      el('fill').style.width = ''; el('bar').removeAttribute('aria-valuenow'); el('percent').textContent = ''; el('since').textContent = '';
      return;
    }
    var p = Math.round(d.from + (d.to - d.from) * 0.9 * (1 - Math.exp(-Math.max(0, now - d.at) / d.pace)));
    el('fill').style.width = Math.max(3, p) + '%';
    el('bar').setAttribute('aria-valuenow', String(p));
    el('percent').textContent = p + '٪';
    el('since').textContent = since(Math.floor(Math.max(0, now - d.started) / 60));
  }
  function ask(url, done) {
    var x = new XMLHttpRequest();
    x.open('GET', url, true); x.timeout = 5000;
    x.onload = function () { done(x); };
    x.onerror = x.ontimeout = function () { done(null); };
    x.send();
  }
  function progress() {
    ask('/updating/live.json', function (x) {
      if (!x) return; // no answer at all for a moment (the web server restarting): what is shown stays
      var d = null, clock = Date.parse(x.getResponseHeader('Date') || '');
      try { d = x.status === 200 ? JSON.parse(x.responseText) : null; } catch (e) { d = null; }
      show(d, (isNaN(clock) ? Date.now() : clock) / 1000); // the server's clock: a computer set to another time changes nothing
    });
  }
  function back() {
    ask('/api/v1/system/health', function (h) {
      if (!h || h.status !== 200) return;
      ask('/auth/realms/tmrkz/.well-known/openid-configuration', function (a) {
        if (!a || a.status !== 200) return;
        // a sign-in step interrupted by the update cannot be continued: the program is opened from its start
        if (/^\/(api|auth|updating)\//.test(location.pathname)) location.replace('/'); else location.reload();
      });
    });
  }
  progress(); setInterval(progress, 3000);
  if (!inApp) setInterval(back, 3000);
})();
