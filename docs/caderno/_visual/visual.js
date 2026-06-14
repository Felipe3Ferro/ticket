// Motor dos visual.html: monta a página a partir de window.PAGINA e anima cada cartão.
//
// PAGINA = { cap, titulo, md, anterior, proximo, cartoes: [cartão] }
// cartão = { num, titulo, def, pm: [[sinal, texto]], codigo, ligacao, grade, nos: [nó], cenas }
// nó     = { n: id, t: texto, s: subtexto, c: coluna, r: linha, x: classe extra }
//        | { a: id, de: id, para: id, s: legenda, c, r }    (reserva a célula e dá legenda à seta de→para)
//        | { g: id, t: rótulo, filhos: [nó], c, r }          (grupo tracejado)
// cenas  = { 'nome da aba': [passo] }
// passo  = { d: [[de, para, tipo]], on, ok, bad, t: { idDoNó: subtexto }, c: legenda, v: 'ok' | 'bad' }
//          tipo da bolinha: (vazio) roxa · 'ok' verde · 'red' vermelha que chega · 'bad' para no meio com ✘
//
// Setas: o motor desenha uma linha de borda a borda para cada caminho [de, para] que a
// bolinha percorre na aba atual, e só para eles: toda seta tem animação e toda animação
// tem seta. Ida e volta entre as mesmas caixas viram duas linhas lado a lado; um caminho
// que só aparece como 'bad' fica tracejado.
(function () {
  const P = window.PAGINA;
  // REPETE_MS: pausado, a bolinha refaz só o caminho do passo atual depois dessa pausa.
  const SEG_MS = 650, PASSO_MS = 1300, FIM_MS = 2800, REPETE_MS = 1500;
  // FOLGA: distância entre a ponta da seta e a borda · LADO: afastamento da ida e da volta.
  const FOLGA = 3, LADO = 4, PONTA = 7;
  const reduzido = matchMedia('(prefers-reduced-motion: reduce)').matches;
  const SVG = 'http://www.w3.org/2000/svg';
  const espera = ms => new Promise(r => setTimeout(r, ms));
  const el = (tag, cls, html) => {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (html != null) e.innerHTML = html;
    return e;
  };
  const svg = (tag, attrs) => {
    const e = document.createElementNS(SVG, tag);
    for (const k in attrs) e.setAttribute(k, attrs[k]);
    return e;
  };
  const pos = (e, s) => { if (s.c) e.style.gridColumn = s.c; if (s.r) e.style.gridRow = s.r; };

  const main = document.getElementById('pagina');
  document.title = `Cap. ${P.cap} · ${P.titulo} — visual`;
  const links = [
    P.anterior && `<a href="${P.anterior}">‹ anterior</a>`,
    `<a href="../00-indice.md">índice</a>`,
    `<a href="${P.md}">texto completo</a>`,
    P.proximo && `<a href="${P.proximo}">próximo ›</a>`,
  ].filter(Boolean).join(' · ');
  const header = el('header');
  header.append(el('div', 'num', `capítulo ${P.cap} de 11`), el('h1', null, P.titulo),
                el('div', 'nav', links),
                el('p', 'sub', '▶ roda sozinho · ‹ › passo a passo · roxa = indo · verde = confirmação · ✘ vermelho = falha'));
  main.append(header);

  // A seta declarada vira só uma célula vazia: a linha é desenhada por cima, entre as caixas.
  function fazNo(s, setas) {
    if (s.g) {
      const g = el('div', 'grupo');
      g.dataset.n = s.g; g.dataset.rotulo = s.t;
      s.filhos.forEach(f => g.append(fazNo(f, setas)));
      pos(g, s); return g;
    }
    if (s.a) {
      setas.push(s);
      const a = el('div', 'arw'); pos(a, s); return a;
    }
    const n = el('div', 'n' + (s.x ? ' ' + s.x : ''), s.t);
    const sm = el('small', null, s.s || '');
    sm.dataset.t = s.n;
    n.append(sm); n.dataset.n = s.n; pos(n, s); return n;
  }

  P.cartoes.forEach(c => {
    const card = el('section', 'card');
    const esq = el('div');
    esq.append(el('div', 'num', c.num), el('h2', null, c.titulo), el('p', 'def', c.def));
    if (c.pm) {
      const ul = el('ul', 'pm');
      c.pm.forEach(([s, t]) => { const li = el('li', null, t); li.dataset.s = s; ul.append(li); });
      esq.append(ul);
    }
    if (c.codigo) esq.append(el('div', 'codigo', c.codigo));
    const dir = el('div'), abas = el('div', 'abas'), dg = el('div', 'dg');
    dg.style.gridTemplateColumns = c.grade || 'auto 50px auto 50px auto';
    const setas = [];
    c.nos.forEach(s => dg.append(fazNo(s, setas)));
    dir.append(abas, dg);
    const topo = el('div', 'topo'); topo.append(esq, dir);
    const rod = el('div', 'rodape');
    const cap = el('div', 'cap'), pontos = el('div', 'pontos'), ctl = el('div', 'ctl');
    rod.append(cap, pontos, ctl);
    card.append(topo, rod);
    main.append(card);
    if (c.ligacao) main.append(el('p', 'ligacao', c.ligacao));
    anima(card, abas, dg, cap, pontos, ctl, c.cenas, setas);
  });

  const rodape = el('footer', null, links);
  main.append(rodape);

  function anima(card, abas, dg, cap, pontos, ctl, cenas, setas) {
    const nomes = Object.keys(cenas);
    const nos = [...card.querySelectorAll('[data-n]')];
    const textos = [...card.querySelectorAll('[data-t]')];
    const padrao = new Map(textos.map(e => [e, e.textContent]));
    const fios = svg('svg', { class: 'fios' }), rotulos = el('div', 'rotulos');
    const bola = el('span', 'bola');
    dg.prepend(fios);
    dg.append(rotulos, bola);
    let cena = nomes[0], i = 0, tocando = !reduzido, timer, vez = 0, animacao;
    let ligacoes = [], desenhadas = new Map(), passoAtual = {}, cenaDesenhada;

    const botao = (rotulo, titulo, fn) => {
      const b = el('button', null, rotulo); b.title = titulo; b.onclick = fn; return b;
    };
    if (nomes.length > 1) nomes.forEach(n => abas.append(botao(n, 'cenário', () => { cena = n; i = 0; mostra(true); })));
    const bPlay = botao('', 'tocar / pausar', () => { tocando = !tocando; mostra(tocando); });
    ctl.append(botao('‹', 'passo anterior', () => ir(-1, false)), bPlay,
               botao('›', 'próximo passo', () => ir(1, true)),
               botao('↺', 'recomeçar', () => { i = 0; mostra(true); }));

    function ir(d, animar) { tocando = false; const t = cenas[cena].length; i = (i + d + t) % t; mostra(animar); }

    const no = id => card.querySelector(`[data-n="${id}"]`);
    const chave = (de, para) => de + '>' + para;

    // Setas da aba atual: exatamente os caminhos que a bolinha percorre nela (seta sem
    // bolinha não existe, e vice-versa). A seta declarada só dá a legenda.
    const legendas = new Map(setas.map(s => [chave(s.de, s.para), s.s]));
    const percorridos = new Set(Object.values(cenas).flat()
      .flatMap(p => (p.d || []).map(([de, para]) => chave(de, para))));
    setas.filter(s => !percorridos.has(chave(s.de, s.para)))
      .forEach(s => console.warn('seta declarada sem bolinha em nenhuma aba', s.de, s.para));

    function calculaLigacoes() {
      const m = new Map();
      cenas[cena].forEach(p => (p.d || []).forEach(([de, para, tipo]) => {
        const l = m.get(chave(de, para));
        if (!l) m.set(chave(de, para), { de, para, rotulo: legendas.get(chave(de, para)), falha: tipo === 'bad' });
        else if (tipo !== 'bad') l.falha = false;
      }));
      ligacoes = [...m.values()];
    }

    // Ponto na borda do retângulo `de`, na direção do centro de `alvo`.
    function borda(de, alvo) {
      const b = dg.getBoundingClientRect(), r = de.getBoundingClientRect(), a = alvo.getBoundingClientRect();
      const cx = r.left + r.width / 2 - b.left, cy = r.top + r.height / 2 - b.top;
      const dx = a.left + a.width / 2 - b.left - cx, dy = a.top + a.height / 2 - b.top - cy;
      const t = Math.min(dx ? r.width / 2 / Math.abs(dx) : Infinity, dy ? r.height / 2 / Math.abs(dy) : Infinity);
      return [cx + dx * t, cy + dy * t];
    }

    // Linha de borda a borda; se também existe a volta, cada sentido se afasta para um lado.
    function trajeto(de, para) {
      const A = no(de), B = no(para);
      if (!A || !B) { console.error('nó inexistente', de, para); return null; }
      const [x1, y1] = borda(A, B), [x2, y2] = borda(B, A);
      const len = Math.hypot(x2 - x1, y2 - y1) || 1, ux = (x2 - x1) / len, uy = (y2 - y1) / len;
      const nx = uy, ny = -ux;   // normal: à esquerda de quem anda de `de` para `para`
      const lado = ligacoes.some(l => l.de === para && l.para === de) ? LADO : 0;
      const f = Math.min(FOLGA, len / 4);
      return { x1: x1 + nx * lado + ux * f, y1: y1 + ny * lado + uy * f,
               x2: x2 + nx * lado - ux * f, y2: y2 + ny * lado - uy * f, ux, uy, nx, ny, lado };
    }

    function desenha() {
      fios.replaceChildren(); rotulos.replaceChildren(); desenhadas = new Map();
      ligacoes.forEach(l => {
        const t = trajeto(l.de, l.para);
        if (!t) return;
        const g = svg('g', { class: 'fio' + (l.falha ? ' falha' : '') });
        const bx = t.x2 - t.ux * PONTA, by = t.y2 - t.uy * PONTA, w = PONTA / 2;
        g.append(svg('line', { x1: t.x1, y1: t.y1, x2: bx, y2: by }),
                 svg('polygon', { points: `${t.x2},${t.y2} ${bx + t.nx * w},${by + t.ny * w} ${bx - t.nx * w},${by - t.ny * w}` }));
        fios.append(g);
        desenhadas.set(chave(l.de, l.para), g);
        if (l.rotulo) rotula(l.rotulo, t);
      });
      acende();
    }

    // Legenda encostada na linha, do lado de fora do par ida/volta; se sair do cartão, troca de lado.
    function rotula(texto, t) {
      const r = el('span', 'rotulo', texto);
      rotulos.append(r);
      const mx = (t.x1 + t.x2) / 2 - t.nx * t.lado, my = (t.y1 + t.y2) / 2 - t.ny * t.lado;
      const coloca = lado => {
        const nx = t.nx * lado, ny = t.ny * lado, d = t.lado + 3;
        r.style.left = mx + nx * d + 'px';
        r.style.top = my + ny * d + 'px';
        r.style.transform = `translate(${-50 + nx * 50}%, ${-50 + ny * 50}%)`;
      };
      coloca(1);
      const b = dg.getBoundingClientRect(), q = r.getBoundingClientRect();
      if (q.left < b.left || q.right > b.right || q.top < b.top || q.bottom > b.bottom) coloca(-1);
    }

    // Pinta as setas do passo atual com a cor da bolinha que passou por elas.
    function acende() {
      desenhadas.forEach(g => g.classList.remove('roxo', 'verde', 'verm'));
      (passoAtual.d || []).forEach(([de, para, tipo]) => {
        const g = desenhadas.get(chave(de, para));
        if (g) g.classList.add(tipo === 'ok' ? 'verde' : tipo ? 'verm' : 'roxo');
      });
    }

    // Caixa que muda de tamanho (subtexto novo, janela, fonte) move as bordas: redesenha.
    const ro = new ResizeObserver(() => desenha());
    ro.observe(dg);
    nos.forEach(n => ro.observe(n));

    async function viaja([de, para, tipo], minhaVez) {
      const t = trajeto(de, para);
      if (!t) return;
      const [ex, ey] = tipo === 'bad' ? [(t.x1 + t.x2) / 2, (t.y1 + t.y2) / 2] : [t.x2, t.y2];
      bola.className = 'bola ' + (tipo || ''); bola.textContent = ''; bola.style.opacity = 1;
      animacao = bola.animate(
        [{ transform: `translate(${t.x1}px,${t.y1}px)` }, { transform: `translate(${ex}px,${ey}px)` }],
        { duration: SEG_MS, easing: 'ease-in-out', fill: 'forwards' });
      await animacao.finished.catch(() => {});
      if (minhaVez !== vez) return;
      if (tipo === 'bad') { bola.classList.add('x'); bola.textContent = '✘'; await espera(550); }
      bola.style.opacity = 0;
      await espera(60);
    }

    function pinta(p) {
      nos.forEach(n => n.classList.remove('on', 'ok', 'bad'));
      for (const cls of ['on', 'ok', 'bad'])
        (p[cls] || []).forEach(id => card.querySelectorAll(`[data-n="${id}"]`).forEach(n => n.classList.add(cls)));
      textos.forEach(e => { e.textContent = (p.t && p.t[e.dataset.t]) ?? padrao.get(e); });
      passoAtual = p;
      acende();
    }

    // Mostra o passo i: a bolinha percorre o caminho e só então as caixas acendem.
    // Pausado, repete o caminho do mesmo passo de tempos em tempos (repetindo = true).
    async function mostra(animar, repetindo = false) {
      const minhaVez = ++vez;
      clearTimeout(timer);
      if (animacao) animacao.cancel();
      bola.style.opacity = 0;
      if (cenaDesenhada !== cena) { cenaDesenhada = cena; calculaLigacoes(); desenha(); }
      const passos = cenas[cena], p = passos[i];
      if (i === 0 && !repetindo) pinta({});
      cap.textContent = `${i + 1}. ${p.c}`;
      cap.className = 'cap ' + (p.v || '');
      pontos.innerHTML = passos.map((_, k) => `<i class="${k === i ? 'at' : ''}"></i>`).join('');
      abas.querySelectorAll('button').forEach(b => b.classList.toggle('sel', b.textContent === cena));
      bPlay.textContent = tocando ? '⏸' : '▶';
      if (animar && !reduzido && p.d)
        for (const seg of p.d) { await viaja(seg, minhaVez); if (minhaVez !== vez) return; }
      pinta(p);
      if (!tocando) {
        if (p.d && !reduzido) timer = setTimeout(() => mostra(true, true), REPETE_MS);
        return;
      }
      const fim = i === passos.length - 1;
      timer = setTimeout(() => { i = fim ? 0 : i + 1; mostra(true); }, fim ? FIM_MS : PASSO_MS);
    }
    mostra(true);
  }
})();
