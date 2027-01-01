// Render the existing game scene and a typographic title in Steam's exact page sizes.
// Run on Windows with Georgia, KaiTi and Playwright Chromium. See docs/release-channels.md.
import { createRequire } from 'node:module';
import { mkdir, readFile } from 'node:fs/promises';
import { resolve } from 'node:path';

const { chromium } = createRequire(resolve('package.json'))('playwright-core');
const output = resolve(process.argv[2]);
const scene = 'data:image/png;base64,' + await readFile(new URL('../../src/laevateinn-math-research/src/main/resources/art/studio.png', import.meta.url), 'base64');
const formats = {
  header: [920,430], small: [462,174], main: [1232,706], vertical: [748,896],
  library: [600,900], hero: [3840,1240], logo: [1280,720]
};
const browser = await chromium.launch({ chromiumSandbox: true });
try {
  const page = await browser.newPage();
  await mkdir(output, { recursive: true });
  for (const [name, [width,height]] of Object.entries(formats)) {
    for (const language of name === 'hero' ? ['english'] : ['english','schinese']) {
      const cn = language === 'schinese', tall = height > width, logo = name === 'logo';
      const hero = name === 'hero', small = name === 'small';
      const panel = logo ? (cn ? 84 : 93) : tall ? 88 : small ? 51 : 49;
      const u = panel / 100;
      const title = cn
        ? '<i>与莱雯婷博士一起的</i><strong>快乐数学</strong><b>研究时光</b>'
        : '<strong>Mathematical</strong><b>Days</b><i>with Dr. Lævateinn</i>';
      await page.setViewportSize({width,height});
      await page.setContent(`<!doctype html><meta charset="utf-8"><style>
        *{box-sizing:border-box}body{margin:0;overflow:hidden}
        img,aside{position:absolute;inset:0;width:100%;height:100%;object-fit:cover;
          object-position:${tall?'83% center':hero?'center 32%':small?'center 32%':'center 38%'}}
        aside{background:${tall?'linear-gradient(0deg,#092325 2%,#092325ed 18%,#102627c4 32%,transparent 57%)':
          'linear-gradient(90deg,#071e21bf,#0a1e1f4f 44%,transparent 58%)'}}
        main{width:${panel}vw;position:absolute;left:${tall||logo?50:26.3}%;top:${tall?76:50}%;
          transform:translate(-50%,-50%);text-align:center;color:#fff6da;
          font-family:${cn?'KaiTi':'Georgia'},serif;line-height:1;
          filter:drop-shadow(0 .32vw .32vw #001e20) drop-shadow(0 0 .46vw #001e20)}
        main>*{display:block;font-weight:normal;white-space:nowrap}
        strong{font-size:${(cn?21.2:13.5)*u}vw;letter-spacing:${cn?'.04em':'-.045em'};font-weight:${cn?700:400}}
        b{font-size:${(cn?19.4:21)*u}vw;letter-spacing:${cn?'.13em':'-.025em'};
          margin:.05em 0;color:#ffdb91;font-style:${cn?'normal':'italic'}}
        i{font-size:${(cn?10:9.5)*u}vw;color:#ffefcd;font-style:${cn?'normal':'italic'};margin:${cn?'0 0 .23em':'.22em 0 0'}}
        footer{margin:${2.4*u}vw auto 0;width:76%;display:flex;align-items:center;justify-content:center;gap:3%}
        footer:before,footer:after{content:'';height:max(1px,.11vw);flex:1;background:linear-gradient(90deg,transparent,#eec678)}
        footer:after{transform:rotate(180deg)}span{color:#ffe3a0;font-size:${u*6}vw;line-height:.7}
        </style>${logo?'':`<img src="${scene}">`}${hero||logo?'':'<aside></aside>'}
        ${hero?'':`<main>${title}${(small||logo)?'':'<footer><span>∞</span></footer>'}</main>`}`);
      await page.evaluate(async () => {
        await document.fonts.ready;
        for (const image of document.images) await image.decode();
        for (const el of document.querySelectorAll('main > *')) {
          const bounds = el.getBoundingClientRect();
          if (bounds.top < 0 || bounds.bottom > innerHeight) throw Error('Vertical overflow: ' + el.textContent);
          if (el.scrollWidth > el.clientWidth + 1) throw Error('Overflow: ' + el.textContent);
        }
      });
      await page.screenshot({ path: resolve(output, name+'_'+language+'.png'), omitBackground: logo });
    }
  }
} finally { await browser.close(); }
