/* The step-through used by every chapter that follows running code.
   makeStepper(root, capture, examples, note)
     capture   output of capture/Capture.java
     examples  [{id, tab, intro}], ids match capture.examples
     note      (step, {id, run, text}) => one or two sentences about the instruction */
function makeStepper(root, capture, examples, note) {
  const esc = s => String(s).replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
  root.classList.add('stepper');
  root.innerHTML = `
    <div class="tabs" role="tablist" aria-label="Examples">${examples.map(e =>
      `<button role="tab" id="tab-${e.id}" aria-controls="stage" data-ex="${e.id}">${esc(e.tab)}</button>`).join('')}</div>
    <p class="intro" id="intro"></p>
    <div class="ctl"><button id="prev">Previous</button><button id="next">Next instruction</button><button id="play">Play</button>
      <label><span id="pos"></span><input id="scrub" type="range" min="0" aria-label="Step"></label><div class="runs" id="runs"></div></div>
    <div class="stage" id="stage" role="tabpanel"><div class="src"><p class="lab" id="srclab"></p><pre id="src"></pre></div>
      <div class="bc"><p class="lab">Its bytecode</p><pre id="bc"></pre></div>
      <div class="state"><div id="frames"></div><div class="heap" id="heap"></div></div></div>
    <div class="say" id="say" aria-live="polite"></div>`;
  const $ = i => root.querySelector('#' + i);
  let ex = examples[0], run = 0, k = 0, timer = 0;
  const runs = () => capture.examples[ex.id], steps = () => runs()[run].steps;

  // The source lines of one method, found from its line numbers.
  const cache = {};
  function source(m) {
    if (cache[m]) return cache[m];
    const src = capture.source, name = m.split('.').pop(), first = Math.min(...capture.methods[m].code.map(c => c[2])) - 1;
    if (name === '<init>' || name.startsWith('lambda$')) return cache[m] = [[first + 1, src[first].trim()]];
    let a = first;
    while (!src[a].includes(name + '(')) a--;
    const pad = src[a].match(/^ */)[0], out = [];
    for (let i = a; ; i++) { out.push([i + 1, src[i].slice(pad.length)]); if (src[i] === pad + '}') break; }
    return cache[m] = out;
  }
  const label = m => m.endsWith('.<init>') ? m.replace('.<init>', '’s constructor') : m.includes('lambda$') ? 'The lambda’s body' : m;
  const slots = (now, before) => now.map(([n, v], i) =>
    `<div class="slot${before && before[i] && before[i][1] !== v ? ' ch' : ''}"><span>${esc(n)}</span><b>${v === null ? '–' : esc(v)}</b></div>`).join('');

  function draw() {
    const all = steps(), s = all[k], p = all[k - 1], m = s.m || runs()[run].method, code = capture.methods[m].code;
    const last = k === all.length - 1, cur = code.find(c => c[0] === s.at);
    $('intro').textContent = ex.intro;
    for (const b of root.querySelectorAll('[data-ex]')) b.setAttribute('aria-selected', b.dataset.ex === ex.id);
    $('runs').innerHTML = runs().length < 2 ? '' : runs().map((r, i) => `<button data-run="${i}" aria-pressed="${i === run}">${esc(r.label)}</button>`).join('');
    $('srclab').textContent = m.endsWith('<init>') ? 'Your Java: javac wrote this constructor' : m.includes('lambda$') ? 'Your Java: the lambda' : 'Your Java: ' + m;
    $('src').innerHTML = source(m).map(([n, t]) => `<div class="ln${cur && cur[2] === n ? ' on' : ''}">${esc(t)}</div>`).join('');
    // Grey out what already ran since this method was entered.
    const seen = new Set(), deep = x => x.frames.length;
    for (let i = k - 1; i > 0 && !(all[i].m === m && all[i].at === 0); i--) if (all[i].m === m) seen.add(all[i].at);
    if (s.at) seen.add(0);
    $('bc').innerHTML = code.map(c => `<div class="ln${c[0] === s.at ? ' on' : seen.has(c[0]) ? ' seen' : ''}">${String(c[0]).padStart(2)}  ${esc(c[1])}</div>`).join('');
    const fs = s.frames, top = fs[fs.length - 1];
    const was = p && p.frames.length === fs.length ? p.frames[fs.length - 1].locals : null;
    $('frames').innerHTML = top ? `<div class="fr"><h4>${esc(label(top.m))}</h4><p class="lab">Operand stack</p>
      <div class="stk" style="height:${capture.methods[top.m].stack * 40 + 6}px">${top.stack.map((v, i) => `<div>${esc(v)}${i === top.stack.length - 1 ? '<small>top</small>' : ''}</div>`).join('')}</div>
      <p class="lab">Local variables</p><div class="slots">${slots(top.locals.map(([n, v], i) => [i + ': ' + n, v]), was)}</div></div>` +
      fs.slice(0, -1).reverse().map(f => `<div class="fr wait"><h4>${esc(label(f.m))}</h4>waiting, stack ${f.stack.length ? 'holds ' + f.stack.map(esc).join(', ') : 'empty'}</div>`).join('')
      : `<div class="fr wait"><h4>The frame is gone</h4>The caller has ${esc(runs()[run].result)}.</div>`;
    $('heap').innerHTML = s.heap.length ? '<p class="lab">Heap</p>' + s.heap.map((o, i) => {
      const b = p && p.heap[i], f = Object.entries(o.fields);
      return `<div class="obj"><strong>${esc(o.name)}</strong>${f.length ? `<div class="slots">${slots(f, b && Object.entries(b.fields))}</div>` : ''}</div>`;
    }).join('') : '';
    $('say').innerHTML = `<b>${esc(s.say)}</b><p>${esc(note(s, { id: ex.id, run, text: cur ? cur[1] : '' }))}</p>`;
    $('pos').textContent = `Step ${k} of ${all.length - 1}`;
    $('scrub').max = all.length - 1; $('scrub').value = k;
    $('prev').disabled = k === 0; $('next').disabled = last;
  }
  // Give the stage the height of its tallest step, so the page doesn't move while stepping.
  function fit() {
    const at = k, st = $('stage');
    let h = 0;
    st.style.minHeight = '';
    for (k = 0; k < steps().length; k++) { draw(); h = Math.max(h, st.offsetHeight); }
    st.style.minHeight = h + 'px';
    k = at; draw();
  }
  const stop = () => { clearInterval(timer); timer = 0; $('play').textContent = 'Play'; };
  function go(n) { k = Math.max(0, Math.min(steps().length - 1, n)); if (k === steps().length - 1) stop(); draw(); }
  function open(id) { const e = examples.find(x => x.id === id); if (!e) return; stop(); ex = e; run = 0; k = 0; fit(); }

  $('prev').onclick = () => { stop(); go(k - 1); };
  $('next').onclick = () => { stop(); go(k + 1); };
  $('play').onclick = () => {
    if (timer) return stop();
    if (k === steps().length - 1) go(0);
    $('play').textContent = 'Pause'; timer = setInterval(() => go(k + 1), 1500);
  };
  $('scrub').oninput = e => { stop(); go(+e.target.value); };
  $('runs').onclick = e => { const b = e.target.closest('[data-run]'); if (b) { stop(); run = +b.dataset.run; k = 0; fit(); $('runs').children[run].focus(); } };
  root.querySelector('.tabs').onclick = e => { const b = e.target.closest('[data-ex]'); if (b) { history.replaceState(null, '', '#' + b.dataset.ex); open(b.dataset.ex); } };
  root.addEventListener('keydown', e => {
    if (e.target.id === 'scrub' || !['ArrowLeft', 'ArrowRight'].includes(e.key)) return;
    const d = e.key === 'ArrowRight' ? 1 : -1;
    e.preventDefault();
    if (e.target.dataset.ex) { // in the tab row, arrows change tab
      const n = examples[(examples.indexOf(ex) + d + examples.length) % examples.length];
      open(n.id); $('tab-' + n.id).focus();
    } else { stop(); go(k + d); }
  });
  addEventListener('hashchange', () => open(location.hash.slice(1)));

  const hot = window.claude && window.claude.hot; // keeps the reader's place when a hosted page updates
  const start = d => { open((d && d.ex) || location.hash.slice(1)); if (d && d.ex && runs()[d.run]) { run = d.run; fit(); go(d.k); } };
  fit();
  let wide = innerWidth;
  addEventListener('resize', () => { if (innerWidth !== wide) { wide = innerWidth; fit(); } });
  if (document.fonts) document.fonts.ready.then(fit);
  if (hot && hot.snapshot) hot.snapshot(() => ({ ex: ex.id, run, k }));
  if (hot && hot.ready) hot.ready(start); else start(hot && hot.data);
}
