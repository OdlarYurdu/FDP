// What can be put into a formula, in the order LibreOffice Math shows it. "#?" is an empty place to fill in,
// "#@" takes what stands before the caret. An entry is what is inserted, or [what is shown, what is inserted].
const many = (s) => s.split(' ');
const box = (s) => [s.replace(/#[?@]/g, '\\square '), s];

export const GROUPS = [
  { id: 'greek', icon: '\\alpha\\beta', items: many('\\alpha \\beta \\gamma \\delta \\varepsilon \\zeta \\eta \\theta \\iota \\kappa \\lambda \\mu \\nu \\xi \\pi \\rho \\sigma \\tau \\upsilon \\varphi \\chi \\psi \\omega \\Gamma \\Delta \\Theta \\Lambda \\Xi \\Pi \\Sigma \\Upsilon \\Phi \\Psi \\Omega \\epsilon \\vartheta \\varkappa \\varpi \\varrho \\varsigma \\phi \\digamma') },
  { id: 'operators', icon: '\\int\\!\\sum', wide: true, items: [
    ...['\\int #?', '\\int_{#?}^{#?}#?', '\\int_{#?}#?', '\\iint #?', '\\iint_{#?}#?', '\\iiint #?', '\\iiint_{#?}#?', '\\oint #?', '\\oint_{#?}#?', '\\oiint_{#?}#?', '\\sum #?', '\\sum_{#?}#?', '\\sum_{#?}^{#?}#?',
      '\\prod_{#?}^{#?}#?', '\\coprod_{#?}^{#?}#?', '\\lim_{#?}#?', '\\lim_{#?\\to\\infty}#?', '\\limsup_{#?}#?', '\\liminf_{#?}#?', '\\bigcup_{#?}^{#?}#?', '\\bigcap_{#?}^{#?}#?',
      '\\frac{d}{d#?}#?', '\\frac{d#?}{d#?}', '\\frac{\\partial #?}{\\partial #?}', '\\frac{d^{2}#?}{d#?^{2}}', '\\frac{\\partial^{2}#?}{\\partial #?^{2}}', '\\left.#?\\right|_{#?}^{#?}'].map(box),
    '\\,dx', '\\,dy', '\\,dz', '\\,dt', '\\,dS', '\\,dV'] },
  { id: 'functions', icon: 'f(x)', wide: true, items: [
    ...['\\left|#@\\right|', '\\sqrt{#?}', '\\sqrt[#?]{#?}', '#@^{#?}', 'e^{#?}', '\\exp\\left(#?\\right)', '\\ln\\left(#?\\right)', '\\log\\left(#?\\right)', '\\log_{#?}\\left(#?\\right)', '\\lg\\left(#?\\right)'].map(box), '!',
    ...many('sin cos tan cot sec csc arcsin arccos arctan sinh cosh tanh coth').map((f) => [`\\${f}`, `\\${f}\\left(#?\\right)`]),
    ...['arccot', 'arsinh', 'arcosh', 'artanh', 'tg', 'ctg', 'arctg'].map((f) => [`\\operatorname{${f}}`, `\\operatorname{${f}}\\left(#?\\right)`]),
    ...['\\max_{#?}#?', '\\min_{#?}#?', '\\det\\left(#?\\right)', '\\left\\lVert#@\\right\\rVert', '\\left\\lfloor#?\\right\\rfloor', '\\left\\lceil#?\\right\\rceil'].map(box),
    ['\\operatorname{rot}', '\\operatorname{rot}#?'], ['\\operatorname{div}', '\\operatorname{div}#?'], ['\\operatorname{grad}', '\\operatorname{grad}#?']] },
  { id: 'formats', icon: '\\square^{\\square}', wide: true, items: [
    ...['\\frac{#@}{#?}', '#@^{#?}', '#@_{#?}', '#@_{#?}^{#?}', '{}_{#?}^{#?}#?', '\\binom{#?}{#?}', '\\overset{#?}{#?}', '\\underset{#?}{#?}',
      '\\begin{pmatrix}#?&#?\\\\#?&#?\\end{pmatrix}', '\\begin{pmatrix}#?&#?&#?\\\\#?&#?&#?\\\\#?&#?&#?\\end{pmatrix}', '\\begin{pmatrix}#?\\\\#?\\end{pmatrix}', '\\begin{pmatrix}#?\\\\#?\\\\#?\\end{pmatrix}', '\\begin{pmatrix}#?&#?\\end{pmatrix}',
      '\\begin{bmatrix}#?&#?\\\\#?&#?\\end{bmatrix}', '\\begin{bmatrix}#?&#?&#?\\\\#?&#?&#?\\\\#?&#?&#?\\end{bmatrix}', '\\begin{vmatrix}#?&#?\\\\#?&#?\\end{vmatrix}', '\\begin{vmatrix}#?&#?&#?\\\\#?&#?&#?\\\\#?&#?&#?\\end{vmatrix}', '\\begin{matrix}#?&#?\\\\#?&#?\\end{matrix}',
      '\\begin{cases}#?\\\\#?\\end{cases}', '\\begin{cases}#?\\\\#?\\\\#?\\end{cases}', '\\begin{cases}#?&#?\\\\#?&#?\\end{cases}'].map(box)] },
  { id: 'binary', icon: '\\pm\\times', items: many('+ - \\pm \\mp \\cdot \\times \\ast \\div / \\circ \\bullet \\star \\neg \\land \\lor \\oplus \\ominus \\otimes \\oslash \\odot \\dagger \\ddagger \\wr \\amalg \\sqcap \\sqcup \\uplus \\barwedge \\veebar \\%') },
  { id: 'relations', icon: '\\leq\\neq', items: many('= \\neq < > \\leq \\geq \\leqslant \\geqslant \\ll \\gg \\approx \\sim \\simeq \\cong \\equiv \\not\\equiv \\propto \\coloneqq \\parallel \\nparallel \\perp \\mid \\nmid \\prec \\succ \\preceq \\succeq \\asymp \\doteq \\triangleq \\Rightarrow \\Leftarrow \\Leftrightarrow \\models \\vdash \\dashv \\lessgtr \\nless \\ngtr') },
  { id: 'sets', icon: '\\in\\cup', items: many('\\in \\notin \\ni \\emptyset \\cap \\cup \\setminus \\subset \\subseteq \\supset \\supseteq \\subsetneq \\supsetneq \\not\\subset \\not\\supset \\nsubseteq \\nsupseteq \\aleph \\N \\Z \\Q \\R \\C \\mathbb{P} \\complement \\triangle').map((s) => ({ '\\N': '\\mathbb{N}', '\\Z': '\\mathbb{Z}', '\\Q': '\\mathbb{Q}', '\\R': '\\mathbb{R}', '\\C': '\\mathbb{C}' })[s] ?? s) },
  { id: 'attributes', icon: '\\vec{a}\\,\\hat{a}', items: [
    ...many('vec dot ddot dddot hat bar tilde acute grave breve check mathring').map((a) => [`\\${a}{a}`, `\\${a}{#@}`]),
    ...['overline', 'underline', 'overrightarrow', 'overleftarrow', 'widehat', 'widetilde', 'cancel', 'boxed'].map((a) => [`\\${a}{ab}`, `\\${a}{#@}`]),
    ['\\overbrace{ab}', '\\overbrace{#@}^{#?}'], ['\\underbrace{ab}', '\\underbrace{#@}_{#?}'],
    ...['mathbf', 'mathrm', 'mathbb', 'mathcal', 'mathfrak', 'mathsf', 'mathtt'].map((a) => [`\\${a}{Aa}`, `\\${a}{#@}`]), ['\\boldsymbol{\\alpha a}', '\\boldsymbol{#@}'], ['a^{\\prime}', '^{\\prime}'], ['a^{\\prime\\prime}', '^{\\prime\\prime}']] },
  { id: 'brackets', icon: '(\\,)', items: [
    ...['\\left(#@\\right)', '\\left[#@\\right]', '\\left\\{#@\\right\\}', '\\left\\langle#@\\right\\rangle', '\\left|#@\\right|', '\\left\\lVert#@\\right\\rVert', '\\left\\lfloor#@\\right\\rfloor', '\\left\\lceil#@\\right\\rceil', '\\left\\{#@\\right.', '\\left[#@\\right)', '\\left(#@\\right]', '\\left\\langle#?\\middle|#?\\right\\rangle'].map(box),
    ...many('( ) [ ] \\{ \\} \\langle \\rangle | \\Vert')] },
  { id: 'others', icon: '\\infty\\,\\partial', items: many('\\infty \\partial \\nabla \\forall \\exists \\nexists \\hbar \\ell \\Re \\Im \\wp \\angle \\measuredangle \\degree \\prime \\leftarrow \\rightarrow \\uparrow \\downarrow \\leftrightarrow \\updownarrow \\nearrow \\searrow \\swarrow \\nwarrow \\mapsto \\longrightarrow \\longleftarrow \\rightleftharpoons \\hookrightarrow \\ldots \\cdots \\vdots \\ddots \\therefore \\because \\square \\blacksquare \\Diamond \\top \\bot \\surd §').map((s) => (s === '\\degree' ? ['{}^{\\circ}', '^{\\circ}'] : s)) },
  { id: 'examples', icon: 'E\\!=\\!mc^2', wide: 'long', items: ['x_{1,2}=\\frac{-b\\pm\\sqrt{b^{2}-4ac}}{2a}', 'a^{2}+b^{2}=c^{2}', 'E=mc^{2}', 'C=2\\pi r', '\\int_{a}^{b}f(x)\\,dx=F(b)-F(a)', '\\int_{-\\infty}^{\\infty}e^{-x^{2}}\\,dx=\\sqrt{\\pi}',
    '\\oint_{\\partial S}\\vec{F}\\cdot d\\vec{r}=\\iint_{S}\\left(\\nabla\\times\\vec{F}\\right)\\cdot d\\vec{S}', '\\oiint_{\\partial V}\\vec{F}\\cdot d\\vec{S}=\\iiint_{V}\\nabla\\cdot\\vec{F}\\,dV',
    'f(x)=\\sum_{n=0}^{\\infty}\\frac{f^{(n)}(a)}{n!}(x-a)^{n}', '\\lim_{x\\to 0}\\frac{\\sin x}{x}=1', 'e^{i\\pi}+1=0', 'f(x)=\\frac{1}{\\sigma\\sqrt{2\\pi}}e^{-\\frac{(x-\\mu)^{2}}{2\\sigma^{2}}}',
    'F(s)=\\int_{0}^{\\infty}f(t)e^{-st}\\,dt', '\\nabla^{2}\\varphi=\\frac{\\partial^{2}\\varphi}{\\partial x^{2}}+\\frac{\\partial^{2}\\varphi}{\\partial y^{2}}', 'L=\\frac{1}{2}\\rho v^{2}SC_{L}', '\\begin{cases}x+y=5\\\\x-y=1\\end{cases}'] },
];

/** The first two panels are typed on like a keyboard. Entries: [shown, inserted, width]. */
export const NUMBERS = [
  ['x', 'y', 'z', '7', '8', '9', ['\\frac{\\square}{\\square}', '\\frac{#@}{#?}']],
  ['a', 'b', 'c', '4', '5', '6', ['\\times', '\\times ']],
  ['n', 'i', 't', '1', '2', '3', '-'],
  [['(', '\\left(#?\\right)'], ')', ',', '0', '.', '=', '+'],
  [['\\square^2', '#@^{2}'], ['\\square^{\\square}', '#@^{#?}'], ['\\square_{\\square}', '#@_{#?}'], ['\\sqrt{\\square}', '\\sqrt{#?}'], ['\\int_{\\square}^{\\square}', '\\int_{#?}^{#?}#?'], ['\\sum', '\\sum_{#?}^{#?}#?'], '\\pi'],
];
export const LETTERS = ['qwertyuiop', 'asdfghjkl', 'zxcvbnm'];
export const TEXT_LETTERS = ['qüertyuiopöğ', 'asdfghjklıə', 'zxcvbnmçşw'];
