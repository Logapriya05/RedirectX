"""Writes the brand SVGs. The wordmark is outlined, because GitHub shows README SVGs without web fonts.
Usage: python generate.py <Manrope variable .ttf> <docs/brand dir> <frontend/src/assets dir>   (needs: pip install fonttools)
The PNGs were exported from app-icon.svg. The React copy of the mark is in frontend/src/Brand.tsx.
"""
import sys
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
font, out, assets = sys.argv[1:]
LEG='M24 35 32.5 44Q36 47.5 41 47.5H57'
def mark(ink, lime):
    return f'''<mask id="gap" maskUnits="userSpaceOnUse" x="0" y="0" width="70" height="70"><path fill="#fff" d="M0 0h70v70H0z"/><path d="{LEG}" stroke="#000" stroke-width="13.5"/></mask>
  <g fill="none" stroke-width="8.5" stroke-linejoin="round"><path mask="url(#gap)" stroke="{ink}" d="M10 58V8H31a13.5 13.5 0 0 1 0 27H10"/><path stroke="{lime}" d="{LEG}"/><path stroke="{lime}" stroke-linecap="round" d="M49 36 60.5 47.5 49 59"/></g>'''
def text(s, wght, size, x, y, track, fill):
    f=instantiateVariableFont(TTFont(font),{'wght':wght}); gs=f.getGlyphSet(); cm=f.getBestCmap(); k=size/f['head'].unitsPerEm; r=''
    for c in s:
        g=gs[cm[ord(c)]]; p=SVGPathPen(gs, ntos=lambda v: f'{v:.1f}'.rstrip('0').rstrip('.')); g.draw(TransformPen(p,(k,0,0,-k,x,y)))
        if p.getCommands(): r+=f'<path fill="{fill(c)}" d="{p.getCommands()}"/>'
        x+=g.width*k+track
    return r,x
def w(p,s): open(p,'w').write(s+'\n')
for name,ink,lime,sub in(('light','#101713','#6FAE2B','#56615A'),('dark','#F7F8F5','#A8E65C','#AEBBB2')):
    a,x1=text('RedirectX',750,46,80,42,-.6,lambda c:lime if c=='X' else ink)
    b,x2=text('Shorten. Share. Connect.',500,15.5,82,62,.35,lambda c:sub)
    W=round(max(x1,x2))+4
    w(f'{out}/logo-{name}.svg',f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} 70" width="{W*2}" height="140" role="img" fill="none"><title>RedirectX: Shorten. Share. Connect.</title>\n  {mark(ink,lime)}\n  {a}{b}\n</svg>')
icon=lambda r,k:f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" fill="none"><title>RedirectX</title><rect width="64" height="64" rx="{r}" fill="#101713"/><g transform="translate({32-35*k:g} {32-33.5*k:g}) scale({k})">\n  {mark("#F7F8F5","#A8E65C")}\n</g></svg>'
w(f'{assets}/favicon.svg',icon(14,.84)); w(f'{out}/app-icon.svg',icon(14,.7))
