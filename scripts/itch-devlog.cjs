/* Operate only on the edit tab for this project. The caller owns the current browser connection. */
const assert = require('node:assert/strict');
const project = 'https://itch.io/dashboard/game/5876764/';
const site = 'https://cyanpotion.github.io/laevateinn-math-research/';
const publicPage = 'https://xenoamess.itch.io/laevateinn-math-research';
const escape = text => text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;');
const noMarkup = text => text.replace(/\*\*([\s\S]+?)\*\*/g, '$1').replaceAll('`', '');

function compose(markdown) {
  const [first, ...sections] = markdown.trim().replaceAll('\r\n','\n').split(/\n\n###? /g);
  const [header, menu] = first.split('\n\n');
  const match = header.match(/^## (\d+\.\d+\.\d+) · .+$/);
  assert.ok(match, 'Missing release title');
  const version = match[1], title = header.slice(3), fragment = '#v' + version;
  assert.equal(menu, '[简体中文](' + site + 'zh-CN/' + fragment + ') · [English](' + site + 'en/' + fragment + ')');
  const nodes = ['<p><a href="' + site + 'zh-CN/' + fragment + '">简体中文</a> · <a href="' +
    site + 'en/' + fragment + '">English</a></p>'];
  const expected = ['Added', 'Improved', 'Fixed', 'Compatibility', 'Known issues'];
  const bodies = sections;
  assert.equal(bodies.length, expected.length);
  const texts = [];
  for (const [i, body] of bodies.entries()) {
    const [heading, ...items] = body.split('\n').filter(Boolean);
    assert.equal(heading, expected[i]);
    assert.ok(items.length);
    nodes.push('<h2>' + heading + '</h2>', '<ul>');
    texts.push(heading);
    for (const item of items) {
      assert.match(item, /^- .+/);
      const text = noMarkup(item.slice(2));
      texts.push(text);
      nodes.push('<li>' + escape(text) + '</li>');
    }
    nodes.push('</ul>');
  }
  return {version, title, html:nodes.join(''), texts};
}

async function fill(page, article) {
  assert.equal(page.url().split('?')[0], project + 'new-devlog');
  return page.evaluate(({html,title}) => {
    const input = key => document.getElementsByName('post[' + key + ']')[0];
    const form = input('title').form;
    const region = input('body').closest('.redactor-box').querySelector('[contenteditable=true]');
    if (input('published').checked || input('title').value || region.textContent.replaceAll('\u200b','').trim() ||
        !document.title.includes('Mathematical Days with Dr. Lævateinn')) throw Error('Not an empty project draft');
    const update = (el, text) => {
      el.value = text;
      for (const name of ['input','change']) el.dispatchEvent(new Event(name, {bubbles:true}));
    };
    update(input('title'), title);
    form.querySelector('[value="general_update"]').click();
    region.innerHTML = html;
    region.dispatchEvent(new Event('input', {bubbles:true}));
    update(input('body'), html);
    input('languages').selectize.setValue(['en']);
    const data = new FormData(form);
    return [data.get('post[title]'), data.get('post[languages]'), input('published').checked, data.get('post[body]').length];
  }, article);
}

async function submit(page, article, publish, verifiedPostId) {
  const url = new URL(page.url());
  assert.equal(url.origin, 'https://itch.io');
  if (publish) {
    assert.match(verifiedPostId, /^\d+$/);
    assert.equal(url.pathname, '/dashboard/post/' + verifiedPostId + '/edit');
  } else {
    assert.equal(url.href, project + 'new-devlog');
  }
  return page.evaluate(({article,publish})=>{
    const field = key => document.getElementsByName('post[' + key + ']')[0];
    const form = field('title').form;
    const editor = field('body').closest('.redactor-box').querySelector('[contenteditable=true]');
    const text = editor.textContent;
    if(field('title').value !== article.title || field('published').checked ||
        !article.texts.every(t=>text.includes(t)) || !field('languages').selectize.items.includes('en') ||
        !editor.querySelector('a[href$="/zh-CN/#v'+article.version+'"]') ||
        !form.querySelector('[value="general_update"]:checked'))throw Error('Unexpected draft data');
    const buttons=[...form.querySelectorAll('button')].filter(b=>b.type==='submit'&&b.textContent.trim()==='Save');
    if(buttons.length!==1)throw Error('Check submit controls');
    if(publish)field('published').click();
    if(field('published').checked!==publish)throw Error('Wrong publish setting');
    buttons[0].click();
    return {version:article.version,publish};
  },{article,publish});
}


// Called only after Butler has delivered and the receipt was verified by ship.py.
// Start on this project's private DRAFT page. Always return the tab to the article.
async function publishDraft(page, markdown) {
  const article = compose(markdown);
  const draft = new URL(page.url());
  assert.ok(draft.href.startsWith(publicPage + '/devlog/'));
  const id = draft.pathname.match(/\/devlog\/(\d+)\//)?.[1];
  assert.ok(id && (await page.title()).startsWith(article.title + ' - '));
  const href = 'https://itch.io/dashboard/post/' + id + '/edit';
  const content = await page.locator('body').innerText();
  if (!content.split('\n').some(line=>line.trim()==='DRAFT')) throw Error('Only a draft can be promoted');
  const edit = await page.locator('a[href$="/dashboard/post/'+id+'/edit"]').first().evaluate(a=>a.href);
  assert.equal(edit, href);
  try {
    await page.goto(href,{waitUntil:'domcontentloaded',timeout:25000});
    await page.waitForSelector('.redactor-layer[contenteditable=true]',{state:'attached'});
    await submit(page, article, true, id);
    await page.waitForURL(u=>u.origin===draft.origin && u.pathname===draft.pathname,{timeout:30000});
    return draft.origin + draft.pathname;
  } finally {
    if(page.url().startsWith(href))await page.goto(draft.href,{waitUntil:'domcontentloaded',timeout:25000});
  }
}

module.exports={compose,fill,submit,publishDraft,project,publicPage};
