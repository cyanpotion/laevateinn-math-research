const toggle = document.getElementById('switch');
const target = toggle.hreflang;
const dest = toggle.getAttribute('href');
function updateLink() {
  toggle.href = dest + location.hash;
}
updateLink();
addEventListener('hashchange', updateLink);
toggle.addEventListener('click', event => {
  try {
    localStorage.setItem('laevateinn.web.language', target);
  } catch {}
  // Local files may each have separate storage. Save the choice on the entry page.
  if (location.protocol === 'file:' && !event.ctrlKey && !event.metaKey && !event.shiftKey) {
    event.preventDefault();
    location.assign('../index.html?lang=' + encodeURIComponent(target) + location.hash);
  }
});
