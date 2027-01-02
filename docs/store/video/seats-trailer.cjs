// Localized trailer. Use the unmodified PNGs produced by the game's MCP smoke journey.
// node seats-trailer.cjs <path to playwright-core> <en|zh-CN> <journey dir> <output dir>
const fs = require('node:fs');
const path = require('node:path');
const {pathToFileURL} = require('node:url');
const {once} = require('node:events');
const {spawn} = require('node:child_process');

const [pw, language, shots, out] = process.argv.slice(2);
if (!['en','zh-CN'].includes(language)) throw Error('Pass en or zh-CN');
const {chromium} = require(path.resolve(pw));
const zh = language === 'zh-CN';
const pick = (en, cn) => zh ? cn : en;
const game = path.resolve('src/laevateinn-math-research/src/main/resources');
const name = pick('Mathematical Days<br><i>with Dr. Lævateinn</i>', '与莱雯婷博士一起的<br><i>快乐数学研究时光</i>');
const file = f => pathToFileURL(f).href;
const strip = [
  [0,'03-pool','A theatre has<br>fifty rows.','剧院里有<br>五十排座位。','One seat in the first row. Two in the next.','第一排一把椅子，第二排两把。'],
  [3.6,'03a-card','How many<br>seats in all?','一共需要<br>几把椅子？','Start small. Four rows will do.','先试试只有四排的情形。'],
  [7,'04-draft','Turn a copy<br>upside down.','再画一份，<br>倒过来。','Slide the two triangles together.','把两个三角形拼起来。'],
  [11,'04a-reader','A rectangle.','一个长方形。','Four rows of five. Half of twenty is ten.','四排，每排五把。二十的一半，就是十。'],
  [14.4,'06-library','Now try fifty.','再试五十排。','Keep the argument on your shelf.','把证明收进书架。'],
  [18,'01j-moment','Coffee break?','歇一会儿？','The doctor has a question of her own.','博士也有个问题想问你。'],
  [21.3,'01j-bookmark-reply','Stay a while.','再坐一会儿。','Ten bookmark stories by the window.','十则窗边书签，等你翻开。'],
  [24.6,'01-room','A study by<br>the window.','窗边的<br>研究室。','Pick another question tomorrow.','明天，再选一道题。'],
  [26.5,null]
];
const studio=file(path.join(game,'art/studio.png'));
const pageSource=`<!doctype html><html lang="${language}"><meta charset="utf-8"><style>
*{box-sizing:border-box}
body{margin:0;width:1920px;height:1080px;color:#fff0cc;background:#102f2e;font:30px/1.5 "Segoe UI","Microsoft Yahei",sans-serif;overflow:hidden}
#room{position:absolute;top:90px;left:32px;width:1440px;height:900px;box-shadow:0 12px 52px #021a1abc;outline:1px solid #c19c62}
#number, #foot{color:#d5e3d4;position:absolute;left:36px;font:600 24px "Segoe UI","Microsoft Yahei";letter-spacing:3px}
#number{top:28px}#foot{top:1014px;font-size:22px;letter-spacing:1px}
aside{position:absolute;left:1520px;right:32px;top:165px}
#headline, #result,#final{font-family:Georgia,"SimSun",serif}
#headline{color:#ffde98;font-size:51px;line-height:1.24;letter-spacing:-1px}
#copy{height:169px;color:#faf2dc;margin-top:34px;line-height:1.48}
#dots{display:grid;grid-template-columns:repeat(5,50px);gap:18px;margin:45px 0}
#dots b{width:41px;height:41px;border-radius:50%;background:#ffd28a}
#dots .b{background:#8ddabb}
#result{font-size:36px;color:#ffdf9d;white-space:nowrap;letter-spacing:-.5px}
#ornament{font-size:116px;color:#ffd591;font-family:"Segoe UI Symbol",serif;padding-top:28px}
#final{display:none;position:absolute;inset:0;background:linear-gradient(90deg,#081c1bfa 4%,#0d2929ed 25%,#0d292991 47%,transparent 72%),url("${studio}") center/cover}
#endcopy{position:absolute;top:320px;left:104px;font-size:${zh?84:98}px;line-height:1.23;letter-spacing:-2px}
i{color:#ffdc91;font-style:${zh?'normal':'italic'}}small{display:block;margin-top:55px;letter-spacing:2px;font:600 34px "Segoe UI","Microsoft Yahei";color:#e2f6ea}
#bar{position:absolute;left:0;bottom:0;height:5px;background:#d3ae6e;}
</style><body><div id="number"></div><img id="room">
<div id="foot">${pick('MATHEMATICAL DAYS WITH DR. LÆVATEINN','与莱雯婷博士一起的快乐数学研究时光')}　 /　 ${pick('IN-GAME CAPTURES','游戏实机画面')}</div>
<aside><div id="headline"></div><div id="copy"></div><div id="dots"></div><div id="result"></div><div id="ornament">☕︎</div></aside>
<div id="final"><div id="endcopy">${name}<small>${pick('PLAY FOR FREE','免费下载')}　·　Windows　/　Linux</small></div></div><div id="bar"></div></body></html>`;

async function run(){
  const scratch=fs.mkdtempSync(path.join(process.env.TEMP,'seats-'));
  const html=path.join(scratch,'trailer.html');
  fs.writeFileSync(html,pageSource);
  const browser=await chromium.launch({channel:'chrome',headless:true,args:['--disable-background-networking'],artifactsDir:scratch});
  const dest=path.resolve(out,'seats-30s.'+language+'.mp4');
  fs.mkdirSync(out,{recursive:true});
  const fps=30;
  const encoder=spawn('ffmpeg',['-nostdin','-loglevel','error','-y','-f','image2pipe','-vcodec','png','-framerate',String(fps),'-i','pipe:0',
    '-i',path.join(game,'laevateinn/music/office.ogg'),'-filter:v','fade=in:d=0.35,fade=out:st=29.55:d=0.45,format=yuv420p',
    '-af','afade=in:d=0.65,afade=out:st=27:d=3','-c:v','libx264','-crf','16','-preset','fast','-threads','5','-c:a','aac','-b:a','192k','-t','30','-movflags','+faststart',dest],
    {stdio:['pipe','ignore','inherit'],windowsHide:true});
  const finished=once(encoder,'close');
  try{
    const pg=await browser.newPage({viewport:{width:1920,height:1080},deviceScaleFactor:1});
    await pg.goto(file(html));
    let frame;
    for(let i=0;i<30*fps;i++){
      const sec=i/fps;
      const index=strip.findLastIndex(row=>row[0]<=sec);
      const [at,shot,en,cn,copy,desc]=strip[index];
      const label=pick('A QUESTION FOR TWO','一起想一道题')+'     /     '+String(index+1).padStart(2,'0');
      if (i===Math.round(at*fps)||i%3===0){
        await pg.evaluate(async arg=>{
          const {index,image,title,caption,sec,label,zh}=arg;
          const el=id=>document.getElementById(id);
          el('bar').style.width=(sec/30*100)+'%';
          if(!image){el('final').style.display='block';return}
          const room=el('room');
          if(room.src!==image){room.src=image;await room.decode()}
          el('number').textContent=label;
          el('headline').innerHTML=title;
          el('copy').textContent=caption;
          el('ornament').style.display=index>4?'block':'none';
          el('dots').style.display=index>4?'none':'grid';
          const sequence=['1 + 2 + …','1 + 2 + 3 + 4','4 × 5','4 × 5 ÷ 2 = 10','50 × 51 ÷ 2 = 1,275'];
          el('result').textContent=sequence[index]||'';
          const dots=[];
          for(let r=0;r<4;r++)for(let c=0;c<5;c++){
            const primary=c<=r;
            const t=primary ? .25+r*.57+c*.105:7.3+(3-r)*.48+(4-c)*.12;
            const amount=Math.max(0,Math.min(1,(sec-t)/.35));
            const b=document.createElement('b');
            if(!primary)b.className='b';
            b.style.opacity=amount;
            b.style.transform='translateY('+((primary?-20:34)*(1-amount))+'px)';
            dots.push(b);
          }
          el('dots').replaceChildren(...dots);
          for(const id of ['headline','result','copy'])if(el(id).scrollWidth>el(id).clientWidth+2)throw Error(id+' overflow '+index);
        },{index,image:shot?file(path.join(shots,shot+'.png')):null,title:pick(en,cn),caption:pick(copy,desc),sec,label,zh});
        frame=await pg.screenshot({type:'png'});
      }
      if (!encoder.stdin.write(frame))await once(encoder.stdin,'drain');
    }
  }finally{
    encoder.stdin.end();
    await browser.close();
    fs.unlinkSync(html);
    fs.rmdirSync(scratch);
  }
  const [status]=await finished;
  if(status)throw Error('ffmpeg failed '+status);
  console.log('Rendered',dest);
}
run().catch(e=>{console.error(e);process.exitCode=1;});
