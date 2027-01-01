/* Runs synchronously from <head> before first paint so there is no theme flash.
   External file (not inline) so the production CSP `script-src 'self'` allows it.
   Order: saved choice, then the system setting, then light. Keep in sync with ThemeContext. */
(function () {
  var theme = "light";
  try {
    var saved = localStorage.getItem("flyck_theme_choice");
    if (saved === "dark" || saved === "light") {
      theme = saved;
    } else if (window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches) {
      theme = "dark";
    }
  } catch (e) {
    /* storage blocked: fall through to light */
  }
  var root = document.documentElement;
  root.setAttribute("data-theme", theme);
  root.style.colorScheme = theme;
  var meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute("content", theme === "dark" ? "#0f1411" : "#f2f7f4");
})();
