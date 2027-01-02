const byId = id => document.getElementById(id);
const slides = Array.from(document.querySelectorAll('article'));
const links = document.querySelectorAll('nav a, ol a');
const language = byId('switch');
const destination = language.getAttribute('href');
const picker = byId('jump');
slides.forEach((slide, i) => picker.add(new Option((i + 1) + ' / ' + slides.length + ' · ' +
  slide.querySelector('h2').textContent, slide.id)));
picker.onchange = () => jump(byId(picker.value));
let current = 0;

function show() {
  current = Math.max(0, slides.findIndex(slide => '#' + slide.id === location.hash));
  const slide = slides[current];
  slides.forEach(item => item.classList.toggle('selected', item === slide));
  links.forEach(link => {
    const target = link.closest('nav') ? slide.dataset.chapter : slide.id;
    if (link.hash === '#' + target) link.setAttribute('aria-current', 'step');
    else link.removeAttribute('aria-current');
  });
  picker.value = slide.id;
  language.href = destination + '#' + slide.id;
  byId('original').href = slide.querySelector('.frame').href;
  byId('prev').disabled = current === 0;
  byId('next').disabled = current === slides.length - 1;
  slide.querySelector('img').loading = 'eager';
  if (slides[current + 1]) slides[current + 1].querySelector('img').loading = 'eager';
  document.body.classList.add('reader');
  window.scrollTo(0, 0);
}

function jump(slide) {
  if (!slide) return;
  if (location.hash !== '#' + slide.id) history.pushState(null, '', '#' + slide.id);
  show();
}

links.forEach(link => link.addEventListener('click', event => {
  if (event.ctrlKey || event.shiftKey || event.altKey || event.metaKey) return;
  event.preventDefault();
  jump(byId(link.hash.slice(1)));
}));
byId('prev').onclick = () => jump(slides[current - 1]);
byId('next').onclick = () => jump(slides[current + 1]);
byId('focus').onchange = event => document.body.classList.toggle('plain', !event.target.checked);
function loadAll() {
  for (const image of document.images) image.loading = 'eager';
}
addEventListener('beforeprint', loadAll);
byId('print').onclick = async () => {
  loadAll();
  await Promise.all(Array.from(document.images, image => image.decode()));
  window.print();
};
language.addEventListener('click', () => {
  try { localStorage.setItem('laevateinn.web.language', language.hreflang); } catch {}
});
addEventListener('keydown', event => {
  if (event.altKey || event.metaKey || event.ctrlKey || event.shiftKey) return;
  if (event.key === 'ArrowLeft') jump(slides[current - 1]);
  if (event.key === 'ArrowRight') jump(slides[current + 1]);
});
addEventListener('popstate', show);
addEventListener('hashchange', show);
show();
