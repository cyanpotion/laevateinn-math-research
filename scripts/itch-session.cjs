// One explicitly started local connection. Never read cookies, launch a browser, start a debug port,
// activate windows or reconnect. All editing is confined to the already-open game page or its draft.
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const readline = require('node:readline');
const {execFileSync} = require('node:child_process');
const log = require('./itch-devlog.cjs');
const read = name => fs.readFileSync(name, 'utf8');

function receipt(folder, live) {
  const info = JSON.parse(read(path.join(folder, 'verified.json')));
  const stage = JSON.parse(read(path.join(folder, 'depots', 'stage.json')));
  assert.ok(info.draft && !info.published, 'Expected a verified GitHub draft');
  assert.match(info.tag, /^v\d+\.\d+\.\d+$/);
  assert.match(info.commit, /^[a-f0-9]{40}$/);
  assert.equal(info.tag, stage.tag);
  assert.equal(info.commit, stage.commit);
  if (live) {
    for (const os of ['windows', 'linux']) {
      assert.equal(stage.butler?.[os]?.version, info.tag.slice(1));
      assert.equal(stage.butler[os].channel, os + '-x64');
      assert.match(stage.itch_downloads?.[os] || '', /^[a-f0-9]{64}$/);
    }
  }
  const root = path.dirname(__dirname);
  const tagCommit = execFileSync('git', ['rev-parse', info.tag + '^{commit}'], {cwd:root, encoding:'utf8'}).trim();
  assert.equal(tagCommit, info.commit);
  const text = read(path.join(folder,'notes','itch.md')).replaceAll('\r\n','\n');
  const generated = execFileSync(process.platform === 'win32' ? 'py' : 'python3', [
    ...(process.platform === 'win32' ? ['-3.13'] : []), '-I','-B','-X','utf8','-c',
    'import sys;sys.path.insert(0,"scripts");import release_notes as n;print(n.render(*n.load(sys.argv[1],sys.argv[2]))["itch.md"],end="")',
    info.tag, info.commit
  ],{cwd:root,encoding:'utf8'}).replaceAll('\r\n','\n');
  assert.equal(text, generated, 'Devlog differs from the tag');
  assert.equal(log.compose(text).version, info.tag.slice(1));
  return text;
}

async function command(ctx, action, folder) {
  const pages = ctx.pages();
  const unique = match => {
    const found=pages.filter(page=>match(page.url()));
    assert.equal(found.length,1,'Open exactly one matching project or draft tab');
    return found[0];
  };
  if(action==='draft'){
    const notes=receipt(folder,false);
    const page=unique(url=>url===log.project+'new-devlog');
    const data=log.compose(notes);
    await log.fill(page,data);
    await log.submit(page,data,false);
    await page.waitForURL(url=>url.href.startsWith(log.publicPage+'/devlog/'),{timeout:30000});
    const uri=new URL(page.url());
    return uri.origin+uri.pathname;
  }
  if(action==='publish'){
    const notes=receipt(folder,true);
    const title=log.compose(notes).title;
    const matches=[];
    for(const page of pages)if(page.url().startsWith(log.publicPage+'/devlog/') && (await page.title()).startsWith(title+' - '))matches.push(page);
    assert.equal(matches.length,1,'Open exactly one matching draft');
    return log.publishDraft(matches[0],notes);
  }
  throw Error('Choose draft, publish or quit');
}

async function main(){
  const [mod,activePort]=process.argv.slice(2);
  if(!mod || !activePort)throw Error('Pass playwright-core directory and DevToolsActivePort file');
  const {chromium}=require(path.resolve(mod));
  const [port,endpoint]=read(activePort).trim().split(/\r?\n/);
  if(!/^\d+$/.test(port)||!/^\/devtools\/browser\/[a-f0-9-]+$/.test(endpoint))throw Error('Invalid Chrome debugging endpoint');
  const browser=await chromium.connectOverCDP('ws://127.0.0.1:'+port+endpoint,{timeout:180000});
  const input=readline.createInterface({input:process.stdin});
  browser.once('disconnected',()=>input.close());
  console.log('Connected. Use draft <release directory>, publish <release directory> or quit.');
  for await(const line of input){
    if(line.trim()==='quit')break;
    const [act,...parts]=line.trim().split(' ');
    try{console.log(await command(browser.contexts()[0],act,path.resolve(parts.join(' '))))}
    catch{console.error('Step failed. Review the current page and receipt before retrying.')}
  }
}

module.exports={command,receipt};
if(require.main===module)main().then(()=>process.exit(0),()=>{console.error('Session ended. No automatic reconnect.');process.exit(1)});
