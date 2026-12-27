// 试样使用固定的虚构研究问题。仅渲染本地资源，不接触存档。
const themes = [
  ["scene", "晨昏学院", "从钟楼到温室，每个选题都有一处风景。"],
  ["orbit", "星轨秘仪", "深色纸面上，以星盘和曲线勾出不同的数学问题。"],
  ["paper", "植物手札", "一页研究笔记，夹着一枚植物标本。"],
  ["print", "构形书系", "用大字、几何版画和留白，排成一套数学丛书。"],
  ["ink","山水尺素","题名沿纸边竖排，山川和云气留给画心。"],
  ["glass","流光花窗","每扇拱窗都是一枚纹章，等级嵌在窗下。"],
  ["folded","纸间来客","折纸小动物落在一张寄给研究室的邮票上。"],
  ["plan","几何蓝图","深蓝网格、细线和投影几何组成一页制图稿。"],
  ["crystal","棱光标本","从黑暗中显露的晶体和折射光。"],
  ["chalk","午后黑板","白粉笔留下小图与公式，彩色粉笔标出等级。"]
];
const topics = [
  ["A", "集券的胜负次序", "公平集券机制的任意概率|反转与指定胜负次序", "能否指定任意胜负排序？", "概率论"],
  ["B", "随机树的高度", "带指定路径的随机树|高度及其极限分布", "最长路径会如何增长？", "组合数学"],
  ["C", "稀疏图的团覆盖", "带边权限制的稀疏图|最小团覆盖及其稳定性", "最少需要多少个团？", "图论"],
  ["D", "格点计数的余项", "凸区域内整格点计数|的余项与边界曲率", "暂缓 · 缺少边界估计", "再议 · 补齐上界"],
  ["F", "偶环的顶点着色", "给定颜色限制的偶环|顶点着色与最小色数", "最少需要几种颜色？", "图论"],
  ["X", "潮汐中的对称性", "非周期观测下潮汐序列|的平移对称性与重构", "有限观测能否还原周期？", "手录 · 待评"]
];
const palette = [
  ["#302018","#ffdb85","#854809","#ffc53e","#211e1a"],
  ["#152338","#d8edff","#364c68","#c3d5ed","#131e32"],
  ["#38211c","#f5b389","#953d23","#de865a","#28180f"],
  ["#171c25","#bdc7d2","#393d49","#30343e","#faf4e7"],
  ["#092e33","#8efbe2","#066955","#8ce6cb","#0b322d"]
];
const main = document.querySelector("main"), dialog = document.querySelector("dialog");
const repeat = (n,fn) => Array.from({length:n},(_,i)=>fn(i)).join("");
const path = (d,attrs="") => `<path d="${d}" ${attrs}/>`;
const ring = (r,attrs="") => `<circle r="${r}" ${attrs}/>`;
const group = (at,s,attrs="") => `<g transform="${at}" ${attrs}>${s}</g>`;
const around = (n,s) => repeat(n,i=>group(`rotate(${360*i/n})`,s));
const ellipse = (x,y) => `<ellipse rx="${x}" ry="${y}"/>`;
const spark = (x,y,s) => group(`translate(${x} ${y}) scale(${s})`,
    path("M0 -1 Q.08 -.08 .75 0 Q.08 .08 0 1 Q-.08 .08 -.75 0 Q-.08 -.08 0 -1Z",'fill="currentColor" stroke="none"'));
function divider(y) {
  return group(`translate(112 ${y})`,path("M-48 0H-9 M9 0H48")+spark(0,0,6));
}
function gilded(i,back) {
  const rim = '<rect x="2" y="2" width="220" height="274" rx="9" stroke-width="2"/>' +
    '<rect x="6" y="6" width="212" height="266" rx="6" opacity=".65"/>';
  const edge = path("M0 -28 V-10 Q0 0 10 0 H30 M0 -19 Q2 -3 21 0 M5 -5 Q6 -14 17 -17 Q14 -6 5 -5Z");
  const corners = group("translate(7 271)",edge)+group("translate(217 271) scale(-1 1)",edge)+
    group("translate(217 7) scale(-1)",edge);
  if (back) return rim+corners+group("translate(7 7) scale(1 -1)",edge)+
    group("translate(112 139)",ring(40,'fill="#102132d9"')+ring(35)+around(7,ellipse(14,28))+spark(0,0,20));
  const tint = i===0 ? '<path d="M62 6 H162 M82 9 H142"/>'+spark(112,8,6) : "";
  return rim+corners+tint+divider(231)+
    path("M10 1H50V45L30 58L10 45Z",'fill="var(--d)"')+
    path("M13 1H47V43L30 54L13 43Z",'fill="var(--l)"');
}
function constellation(i,back) {
  const rim = path("M12 3H212L221 12V266L212 275H12L3 266V12Z")+
    path("M9 35V257L21 269H203L215 257V21L203 9H42",'opacity=".5"');
  const ornament = path("M14 245V259H28 M210 245V259H196")+spark(16,260,6)+spark(208,260,6);
  const dust = repeat(52,k=>{
    const x = (k*53)%189+17, y = (k*k*41+86*k)%113+21;
    if (x<47 && y<58) return "";
    return group(`translate(${x} ${y})`,ring(.4+k%5/6,'fill="currentColor" stroke="none"'));
  });
  const ticks = around(60,path("M0 -55V-58"))+around(12,path("M0 -52V-59"));
  const shapes = [
    ring(49)+around(6,ellipse(20,44))+ring(33)+ring(10,'fill="var(--d)"')+spark(0,0,9),
    ring(42)+around(3,ellipse(24,48))+around(3,group("translate(0 -42)",ring(4,'fill="currentColor"')))+spark(0,0,18),
    around(7,path("M0 -47L20 42L-46 -10L37 -29Z"))+around(7,group("translate(0 -47)",ring(2,'fill="currentColor"'))),
    repeat(11,k=>path(`M-52 ${k*4-19} C-20 -72 20 66 52 ${k*4-20}`))+ring(42),
    around(9,group("rotate(17)",ellipse(21,46)))+ring(33)+spark(0,0,18)
  ];
  const dial = ring(58)+ticks+shapes[back?0:i]+group("rotate(-25)",ellipse(81,23))+
    spark(63,-37,8)+spark(-60,38,5)+spark(0,-58,10)+spark(0,58,8);
  if (back) return rim+ornament+group("translate(112 139)",dial+ring(90)+ring(98)+around(6,ellipse(93,54)))+
    spark(112,25,11)+spark(112,253,11);
  return rim+ornament+dust+group("translate(112 77)",dial)+divider(231);
}

// Specimens share the same paper and engraved vein marks, with individual silhouettes.
function herbarium(i,back) {
  const stock = repeat(13,k=>path(`M10 ${14+k*20}h204`,'opacity=".1"'))+
    repeat(10,k=>path(`M${22+k*20} 9v260`,'opacity=".08"'))+
    path("M10 6H214V272H10Z M6 10H218V268H6Z",'opacity=".56"');
  const style = 'stroke="#314638" stroke-width=".65"';
  function leaf(x,y,a,s,fill) {
    return group(`translate(${x} ${y}) rotate(${a}) scale(${s})`,
      path("M0 0Q-18 -18 2 -42Q14 -21 0 0Z",`fill="${fill}"`)+
      path("M0 2Q-4 -14 2 -42 M-1 -9l7 -10 M-2 -17l-6 -9 M-1 -21l5 -8",'opacity=".78"'));
  }
  function fan(x,y,a,s,fill) {
    const d = "M0 0Q-2 -26 -34 -34Q-35 -43 -26 -44Q-26 -47 -23 -47Q-16 -54 -6 -51L-3 -37L-1 -52"+
      "Q9 -56 16 -49Q23 -51 27 -43Q33 -42 35 -35Q11 -25 0 0Z";
    return group(`translate(${x} ${y}) rotate(${a}) scale(${s})`,path(d,`fill="${fill}"`)+
      repeat(19,k=>{
        const u=(k-9)/9;
        return path(`M0 0 Q${u*9} -25 ${u*32} ${-50+15*u*u}`,'stroke="#804017" opacity=".48"');
      }));
  }
  function bloom(x,y,a,s,fill) {
    return group(`translate(${x} ${y}) rotate(${a}) scale(${s})`,
      around(5,path("M0 0C-15 -6 -16 -19 -4 -23L0 -20L4 -24C17 -20 14 -7 0 0Z",`fill="${fill}"`)+
        path("M0 -2L-4 -18M2 -4L6 -16M1 -3V-14",'opacity=".35"'))+
        ring(6,'fill="#e5aa4a"')+around(8,group("translate(0 -5)",ring(1.2,'fill="#452813"'))));
  }
  const twig = path("M75 133Q91 95 154 35M112 80Q91 62 84 53M95 103Q121 101 143 87",'stroke-width="1.6"');
  const sketches = [
    twig+fan(105,74,-50,.93,"#cb781f")+fan(130,92,55,.93,"#eeb53b")+
      fan(128,62,27,1.09,"#ffca37")+fan(101,87,-17,1.04,"#f5af28"),
    twig+leaf(87,111,-34,1.3,"#7e947e")+leaf(90,109,78,1.2,"#546962")+
      leaf(132,58,-12,.76,"#73928a")+bloom(88,53,32,1.2,"#c2d9ed")+
      bloom(147,40,20,.94,"#96acc8")+bloom(145,87,-43,1.27,"#d2e1eb"),
    path("M77 131L107 83",'stroke-width="2"')+group("translate(107 83) rotate(27)",
      repeat(7,k=>group(`rotate(${(k-3)*37}) scale(${1-Math.abs(k-3)*.147})`,
        path("M0 0L-14 -25L-11 -23L-17 -45L-10 -39L-8 -55L-5 -52L0 -71L5 -50L11 -56L8 -38L16 -44L10 -24L13 -26Z",
          `fill="${["#b95128","#d86728","#dc7833"][k%3]}"`)+
        path("M0 0V-70M0 -17L-10 -37M0 -23L8 -40M0 -38L-6 -51",'stroke="#6d2b14"')))),
    twig+leaf(96,99,-60,1.3,"#667166")+leaf(98,99,92,1.4,"#717e72")+
      leaf(119,75,67,1.46,"#465650")+leaf(119,72,-24,1.2,"#85908a")+
      leaf(137,51,31,.99,"#495455")+
      [[83,52],[71,64],[67,47],[142,95],[156,89],[155,104],[153,36],[163,45]].map(([x,y])=>
        group(`translate(${x} ${y})`,ring(8,'fill="#384251"')+group("translate(-2 -3)",ring(2,'fill="#bbc5c4"')))).join(""),
    path("M80 131Q86 -9 155 43M78 132Q56 85 74 47M82 129Q123 60 163 95",'stroke-width="1.6"')+
      leaf(76,126,-10,1.85,"#56a48c")+leaf(80,130,59,1.85,"#598f68")+
      repeat(5,k=>group(`translate(${107+k*13} ${36+1.65*(k-2)**2}) rotate(${31-k*12})`,
        path("M0 -1V8 M0 8C-11 9 -5 20 -12 24L-6 23L-2 27L3 23L9 25Q5 8 0 8Z",'fill="#cff3e9"')+
        path("M-5 22L-2 11M0 23V13",'stroke="#459887"')))
  ];
  const seal = group("translate(28 36)",ring(19)+ring(21,'stroke-dasharray="2 3"'));
  if (back) return stock+group("translate(112 139)",ring(73)+ring(69)+
    around(8,leaf(0,-25,-12,.9,"#8a9b73"))+spark(0,0,28));
  const tape = path("M57 103L102 119L96 134L51 118Z",'fill="currentColor" opacity=".32" stroke="none"');
  return stock+seal+group("translate(13 9) scale(.91)",sketches[i],style)+tape+divider(232);
}
function printArt(i,back) {
  const forms = [
    repeat(23,k=>group(`rotate(${k*7.826})`,ellipse(71,29))),
    repeat(21,k=>group(`translate(${k*3-35} ${22-k*1.7}) skewX(-20)`,
      path(`M-50 30 L0 ${-44+k} L50 30Z`))),
    repeat(16,k=>group(`rotate(${k*11.25})`,path("M-39 -39H39V39H-39Z"))),
    repeat(24,k=>path(`M-83 ${56-k*3} Q-40 -58 0 ${22-k*3} T85 ${5-k*3}`)),
    repeat(30,k=>group(`rotate(${k*12}) translate(23 0)`,ellipse(47,20)))
  ];
  if (back) return group("translate(112 139) scale(1.4)",forms[0],'stroke-width="1.5"');
  return group("translate(144 67) scale(.84) rotate(-22)",forms[i],'stroke-width="1.6"')+
    path("M16 139H208M16 232H208",'stroke-width="1.2"')+
    repeat(4,k=>path(`M${185+k*6} 248v13`,`stroke-width="${1+k%3}"`));
}

function landscape(i,back) {
  const edge = path("M7 38V7H38 M186 271H217V240 M7 250V271H28 M196 7H217V28");
  if (back) return edge + group("translate(112 135)", ring(97,'stroke-width="3"')+ring(93));
  return edge+path("M169 7H205V49H169Z",'fill="var(--h)"')+path("M16 230H208",'opacity=".35"')+
    path("M17 241H36V260H17Z M21 248V245H32V250H22V256H31V254H26 M28 245V249 M34 254V257",
        'stroke="#b43d2a" stroke-width="1.6"');
}
function glassWindow(i,back) {
  const frame = path("M4 274V103Q4 36 112 3Q220 36 220 103V274Z",'stroke-width="2"')+
    path("M9 269V103Q9 39 112 8Q215 39 215 103V269Z")+
    group("translate(112 261)",path("M-23 0H23 M-38 -4L-28 0L-38 4 M38 -4L28 0L38 4")+spark(0,0,7));
  if (back) return frame;
  return frame+path("M8 107Q56 109 112 136Q168 109 216 107V260H8Z",'fill="#111a26" stroke="none"')+
    path("M9 107Q56 109 112 136Q168 109 215 107 M10 111Q56 113 112 140Q168 113 214 111")+
    group("translate(112 130) rotate(45)",'<rect x="-20" y="-20" width="40" height="40" rx="5" fill="#111a26"/>'+
      '<rect x="-17" y="-17" width="34" height="34" rx="4" fill="currentColor"/>');
}
function origami(i,back) {
  const edge = path("M15 8H209Q209 15 216 15V263Q209 263 209 270H15Q15 263 8 263V15Q15 15 15 8Z",
    'stroke-width="2" stroke-dasharray="3 2"');
  if (back) return edge+path("M24 207H200 M64 218H160");
  return edge+ring(16,'transform="translate(33 34)" fill="currentColor"')+
    path("M9 226H215",'stroke-dasharray="5 4"')+
    group("translate(180 41) rotate(13)",ring(21)+ring(18)+repeat(3,k=>path(`M-26 ${k*4-5}q8 -4 18 0t18 0t18 0`)),
      'opacity=".62"')+spark(28,248,5)+spark(196,248,5);
}
// Elevation, hidden edges and dimension lines are drawn on a shared scale.
function blueprint(i,back) {
  const graph = repeat(23,k=>path(`M${k*10} 0V278`))+repeat(28,k=>path(`M0 ${k*10}H224`));
  const edge = '<rect x="6" y="6" width="212" height="266"/>';
  const grid = group("translate(2 4)",graph,'opacity=".14" stroke-width=".5"') + edge;
  const base = path("M-57 -3L0 -32L57 -3L0 26ZM-57 -3V13L0 42L57 13V-3M0 26V42");
  const dashed = path("M-57 13L0 -16L57 13M0 -16V-32",'stroke-dasharray="3 4" opacity=".7"');
  const shapes = [
    group("translate(0 -20)",base+dashed)+group("translate(0 9)",base+dashed)+
      path("M-57 -9V8 M0 15V38 M57 -9V8",'stroke-dasharray="3 4"'),
    path("M0 -53L-52 28H52L0 -53L7 48L52 28M7 48L-52 28")+
      path("M0 -53L-8 7L52 28M-8 7L-52 28",'stroke-dasharray="3 4"'),
    repeat(6,k=>group(`rotate(${60*k})`,path("M0 0L0 -53L46 -26.5L23 -13.25L0 -53")+
      ring(2.8,'cy="-53" fill="currentColor"')+ring(2,'cx="23" cy="-13.25" fill="currentColor"'))),
    ring(47)+group("rotate(-19)",ellipse(47,19)+ellipse(17,47)+ellipse(35,47)+ellipse(47,37)+
      path("M0 -57V57M-63 0H63",'stroke-dasharray="2 5"')),
    path("M-50 -32V35M50 -32V35")+group("translate(0 -32)",ellipse(50,17))+
      group("translate(0 35)",ellipse(50,17))+
      repeat(16,k=>path(`M-50 ${k*4-32} Q-20 ${k*4+14} 50 ${32-k*4}`,'opacity=".75"'))
  ];
  const dims = path("M-74 -53V50 M-80 -53H-58 M-80 50H-58 M-78 -49L-70 -57M-78 54L-70 46")+
    path("M-62 0H62M0 -60V56",'stroke-dasharray="5 3" opacity=".55"');
  if(back) return grid+group("translate(112 138) scale(1.55)",shapes[0]+ring(66));
  return grid+group("translate(128 76)",dims+shapes[i],'stroke-width="1.2"')+
    path("M6 6H46V46H6Z M6 144H218 M6 236H218 M160 236V272",'fill="currentColor" fill-rule="evenodd"')+
    path("M170 264L177 245L184 254L199 243L208 264Z M187 248V264");
}
function spectra(i,back) {
  if (back) return ring(87,'cx="112" cy="139" opacity=".5" stroke-dasharray="1 5"');
  return path("M12 38V12H48 M176 12H212V38 M12 240V266H48 M176 266H212V240",'stroke-width="1.9"')+
    path("M28 227H196",'opacity=".36"')+spark(112,227,7)+
    repeat(4,k=>path(`M${181+6*k} 21l-3 8`));
}
function chalk(i,back) {
  const border = '<rect x="3" y="3" width="218" height="272" rx="4" stroke="#b38c60" stroke-width="6"/>'+
    '<rect x="7" y="7" width="210" height="264" rx="2" stroke="#362a20" stroke-width="2"/>';
  const ledge = path("M169 266l21 -1 M146 266l13 0",'stroke-width="5" stroke-linecap="round"')+
    path("M12 132Q130 128 210 131 M20 134L115 131",'opacity=".64"');
  const colored = 'stroke-linecap="round" stroke-linejoin="round" stroke-width="2"';
  const notes = [
    path("M-71 4q10 -4 21 -3l-8 -6M-50 1l-8 7 M-17 4Q0 -19 20 1l-7 -11M20 1l-8 3 M47 4l21 -1l-9 -6M68 3l-9 7")+
      repeat(2,k=>ring(12,`cx="${k*68-34}" cy="2"`)),
    path("M-5 -23L-42 0L-60 24 M-42 0L-21 24 M-5 -23L36 0L21 24M36 0L58 24")+
      [[-5,-23],[-42,0],[36,0],[-60,24],[-21,24],[21,24],[58,24]].map(([x,y])=>ring(4,`cx="${x}" cy="${y}" fill="currentColor"`)).join(""),
    path("M-63 25L-44 -23L-4 20ZM-4 20L18 -19L58 23ZM18 -19L-44 -23")+
      [[-63,25],[-44,-23],[-4,20],[18,-19],[58,23]].map(([x,y])=>ring(4,`cx="${x}" cy="${y}" fill="currentColor"`)).join(""),
    ellipse(57,29)+repeat(45,k=>ring(1.3,`cx="${(k%9-4)*16}" cy="${Math.floor(k/9)*14-28}" fill="currentColor"`)),
    path("M-71 0H72 M0 -28V26 M-70 -1 q17 -44 35 0 t35 0t35 0t35 0")
  ];
  const formula = ["P(A &gt; B)","2ⁿ","G = (V, E)","N(r)","f(t + T) = f(t)"];
  if (back) return border+group("translate(112 139) rotate(-7)",ring(67)+around(5,ellipse(30,63))+spark(0,0,18));
  return border+ledge+path("M15 30Q29 7 49 20T51 49T16 48Q8 33 20 22")+
    group("translate(114 92) rotate(-4)",notes[i],colored)+
    `<text x="132" y="45" transform="rotate(-4 132 45)" text-anchor="middle" fill="#f5f0dc" stroke="none" font-family="Georgia" font-size="${i===4?20:24}" font-style="italic">${formula[i]}</text>`;
}
const flip = document.querySelector("#flip"), lengthToggle = document.querySelector("#length");
const pressed = button => button.getAttribute("aria-pressed")==="true";
function card(theme,index,back,full) {
  const [grade,name,longTitle,question,field] = topics[index];
  const [type] = themes[theme];
  const title = full ? longTitle.replace("|","<br>") : name;
  if (!back && grade === "F") {
    // Game assets already include the F mark and the transparent outer contour.
    const skin = type === "scene" ? "campus" : type;
    return `<button class="card discard" data-i="${index}" style="--order:${index}"
      aria-label="F 废牌 · ${longTitle.replace("|","")}">
      <img src="../../../src/main/resources/art/topic-cards/discard/${skin}.png" alt="" width="224" height="278">
      <b>${title}</b><span>F 废牌</span></button>`;
  }
  // The legacy atlases and procedural illustrations use ABCDX, then the common back.
  const i = "ABCDX".indexOf(grade);
  const [dark,light,hue,ink,paper] = palette[i];
  const source = {scene:"campus",ink:"ink",glass:"glass",folded:"folded",crystal:"crystal"}[type];
  const tile = back ? 5 : i;
  const bg = source ? `<i class="art" style="background-image:url('${source}.png');background-position:${tile%3*50}% ${tile>2?100:0}%"></i>` : "";
  const color = back ? (["paper","ink","folded"].includes(type) ? "#496657" : "#ffe2a0")
    : ["var(--l)","var(--l)","var(--h)","var(--fg)","var(--h)","var(--l)","var(--h)","var(--l)","var(--l)","var(--l)"][theme];
  const drawing = [gilded,constellation,herbarium,printArt,landscape,glassWindow,origami,blueprint,spectra,chalk][theme](i,back);
  const svg = `<svg viewBox="0 0 224 278" fill="none" stroke="currentColor" stroke-width=".85"
    style="color:${color}" aria-hidden="true">${drawing}</svg>`;
  const face = back ? "" : `<span class="letter">${grade}</span>
    <span class="copy"><b>${title}</b><em>${question}</em><span>${field}</span></span>`;
  return `<button class="card${back?" back":""}" data-i="${index}"
    style="--order:${index};${back?"":`--d:${dark};--l:${light};--h:${hue};--p:${ink};--fg:${paper}`}"
    aria-label="${back ? "揭开所有卡片" : grade+" · "+longTitle.replace("|","")}">${bg}${svg}${face}</button>`;
}
let focusGrade = Math.max(0,topics.findIndex(([grade])=>grade===location.hash.slice(1).toUpperCase()));
const choose=document.querySelector("#choose");
choose.innerHTML=[...topics.map(t=>t[0]),"全部卡面"].map((grade,i)=>
  `<button data-filter="${i}" aria-pressed="${i===focusGrade}">${grade}</button>`).join("");
choose.onclick=event=>{
  const button=event.target.closest("button");
  if (!button) return;
  focusGrade=Number(button.dataset.filter);
  for(const item of choose.children) item.setAttribute("aria-pressed",String(item===button));
  flip.setAttribute("aria-pressed","false");
  render();
};
const zoomButton=document.querySelector("#zoom");
zoomButton.onclick=()=>{
  zoomButton.setAttribute("aria-pressed",String(!pressed(zoomButton)));
  document.body.classList.toggle("all",!pressed(zoomButton));
  scaleOverview();
};
function scaleOverview() {
  const section=main.querySelector('section');
  if (!section) return;
  const columns = Number(getComputedStyle(main).getPropertyValue("--columns"));
  const width = 224*columns + 28*(columns-1);
  main.style.setProperty("--scale",String(Math.min(1,section.getBoundingClientRect().width/width)));
}
window.addEventListener("resize",scaleOverview);
function render() {
  const back=pressed(flip), full=pressed(lengthToggle);
  const single=focusGrade<topics.length || back;
  document.body.classList.toggle("single",single);
  document.body.classList.toggle("all",single || !pressed(zoomButton));
  zoomButton.hidden=single;
  main.className=full?"long":"";
  main.innerHTML = themes.map(([type,title,note],t)=>`<section class="${type}">
    <h2><small>${String(t+1).padStart(2,"0")}</small>${title}<span>${note}</span></h2>
    <div class="deck">${single ? card(t,back?0:focusGrade,back,full) : repeat(topics.length,i=>card(t,i,false,full))}</div>
    </section>`).join("");
  scaleOverview();
}
function reveal() {
  flip.setAttribute("aria-pressed","false");
  render();
  document.querySelectorAll(".deck").forEach(deck=>deck.classList.add("drawing"));
}
flip.onclick=()=>{
  if (pressed(flip)) return reveal();
  flip.setAttribute("aria-pressed","true");
  render();
};
lengthToggle.onclick=()=>{
  lengthToggle.setAttribute("aria-pressed",String(!pressed(lengthToggle)));
  flip.setAttribute("aria-pressed","false");
  render();
};
document.querySelector("#play").onclick=reveal;
main.onclick=event=>{
  const clicked=event.target.closest(".card");
  if (!clicked) return;
  if (pressed(flip)) return reveal();
  const [grade,,title,question,field]=topics[clicked.dataset.i];
  dialog.querySelector("small").textContent=(grade==="F"?"F 废牌":grade)+"　／　"+field;
  dialog.querySelector("h3").textContent=title.replace('|','');
  dialog.querySelector("p").textContent=question;
  dialog.querySelector("p+p").textContent=grade==="F"
    ? "本例的落选原因是与前作的重合情况待核。捞回思维池后仍保留 F 标记和风险。"
    : "选题卡排版试样。这里的题目和评级仅作展示。";
  dialog.showModal();
};
render();
