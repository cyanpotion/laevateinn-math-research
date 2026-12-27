// 试样使用固定的虚构研究问题。仅渲染本地资源，不接触存档。
const themes = [
  ["scene", "晨昏学院", "从钟楼到温室，每个选题都有一处风景。"],
  ["orbit", "星轨秘仪", "深色纸面上，以星盘和曲线勾出不同的数学问题。"],
  ["paper", "植物手札", "一页研究笔记，夹着一枚植物标本。"],
  ["print", "构形书系", "用大字、几何版画和留白，排成一套数学丛书。"]
];
const topics = [
  ["A", "集券的胜负次序", "公平集券机制的任意概率|反转与指定胜负次序", "能否指定任意胜负排序？", "概率论"],
  ["B", "随机树的高度", "带指定路径的随机树|高度及其极限分布", "最长路径会如何增长？", "组合数学"],
  ["C", "稀疏图的团覆盖", "带边权限制的稀疏图|最小团覆盖及其稳定性", "最少需要多少个团？", "图论"],
  ["D", "格点计数的余项", "凸区域内整格点计数|的余项与边界曲率", "暂缓 · 缺少边界估计", "再议 · 补齐上界"],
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

const flip = document.querySelector("#flip"), lengthToggle = document.querySelector("#length");
const pressed = button => button.getAttribute("aria-pressed")==="true";
function card(theme,i,back,full) {
  const [grade,name,longTitle,question,field] = topics[i];
  const [dark,light,hue,ink,paper] = palette[i];
  const [type] = themes[theme];
  const bg = type==="scene" ? (back ? '<i class="art"></i>' :
    `<i class="art" style="background-position:${i%3*50}% ${i>2?100:0}%"></i>`) : "";
  const color = back ? (theme===2 ? "#45614c" : "#ffe2a0") : ["var(--l)","var(--l)","var(--h)","var(--fg)"][theme];
  const drawing = [gilded,constellation,herbarium,printArt][theme](i,back);
  const svg = `<svg viewBox="0 0 224 278" fill="none" stroke="currentColor" stroke-width=".85"
    style="color:${color}" aria-hidden="true">${drawing}</svg>`;
  const face = back ? "" : `<span class="letter">${grade}</span>
    <span class="copy"><b>${full ? longTitle.replace("|","<br>") : name}</b><em>${question}</em><span>${field}</span></span>`;
  return `<button class="card${back?" back":""}" data-i="${i}"
    style="--order:${i};--d:${dark};--l:${light};--h:${hue};--p:${ink};--fg:${paper}"
    aria-label="${back ? "揭开所有卡片" : grade+" · "+longTitle.replace("|","")}">${bg}${svg}${face}</button>`;
}
function render() {
  const back=pressed(flip), full=pressed(lengthToggle);
  main.className=full?"long":"";
  main.innerHTML = themes.map(([type,title,note],t)=>`<section class="${type}">
    <h2><small>0${t+1}</small>${title}<span>${note}</span></h2>
    <div class="deck">${repeat(5,i=>card(t,i,back,full))}</div>
    </section>`).join("")+
    '<p class="view">点击卡片细读题目。五枚字母并列仅供比较，X 为手录示例，抽取不会生成 X。</p>';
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
  dialog.querySelector("small").textContent=grade+"　／　"+field;
  dialog.querySelector("h3").textContent=title.replace('|','');
  dialog.querySelector("p").textContent=question;
  dialog.querySelector("p+p").textContent="选题卡排版试样。这里的题目和评级仅作展示。";
  dialog.showModal();
};
render();
