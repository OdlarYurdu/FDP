"""Pairs of a clean page and a photo of it, all drawn by this file: no photos of others are needed."""
import cv2,numpy as np,random,subprocess,math,os
from PIL import Image,ImageDraw,ImageFont
cv2.setNumThreads(1)
FONTS=sorted({l.split(':')[0] for l in subprocess.run(['fc-list',':lang=az','file'],capture_output=True,text=True).stdout.split('\n') if l.strip()})
def good(f):
    try: t=ImageFont.truetype(f,24)
    except Exception: return False
    m=[bytes(t.getmask(c)) for c in 'abəğS3']; return len(set(m))==6
FONTS=[f for f in FONTS if good(f)]
A='abcçdeəfgğhxıijkqlmnoöprsştuüvyz'; UP='ABCÇDEƏFGĞHXIİJKQLMNOÖPRSŞTUÜVYZ'; D='0123456789'; P='.,;:!?-()/%+=<>[]"\'*&@#'; M='∫∑√∞≤≥≈≠±×÷∂∇αβγδεθλμπρσφωΔΩ→'
def word(r):
    k=r.random()
    if k<.08: return ''.join(r.choice(D) for _ in range(r.randint(1,6)))+r.choice(['','.','%',',5'])
    if k<.11: return ''.join(r.choice(M) for _ in range(r.randint(1,3)))
    w=''.join(r.choice(A) for _ in range(r.randint(1,11)))
    if k<.25: w=r.choice(UP)+w
    elif k<.30: w=w.upper()
    if r.random()<.18: w+=r.choice(P)
    return w
def noise(rng,n,cells,sig=None):
    c=max(2,int(cells)); return cv2.resize(rng.normal(0,1,(c+2,c+2)).astype(np.float32),(n,n),interpolation=cv2.INTER_CUBIC)
TONES=os.environ.get('TONES')=='1'     # for clean.onnx: colours, grounds and pictures keep how bright they are; for print.onnx all ink becomes black
def tone(c):
    """how bright something printed stays: dark grey was meant to be black, and nearly white paper"""
    if c in ('white',255): return 255
    if isinstance(c,int): c=(c,)*3
    l=.3*c[0]+.59*c[1]+.11*c[2]
    return 0 if max(c)-min(c)<25 and l<=95 else 255 if l>=250 else round(l)
class Twin:
    """draws the page as it is printed and, next to it, as the scan should look: ink becomes black, light grounds white"""
    def __init__(s,n,ground,want): s.a=Image.new('RGB',(n,n),ground); s.b=Image.new('L',(n,n),want); s.d=ImageDraw.Draw(s.a); s.e=ImageDraw.Draw(s.b)
    def text(s,p,t,font,ink,want):
        if TONES: want=tone(ink)
        s.d.text(p,t,fill=ink,font=font); s.e.text(p,t,fill=want,font=font)
    def line(s,q,ink,want,**k):
        if TONES: want=tone(ink)
        s.d.line(q,fill=ink,**k); s.e.line(q,fill=want,**k)
    def box(s,q,fill,edge,want,wantedge,w):
        if TONES: want=None if fill is None else tone(fill); wantedge=None if edge is None else tone(edge)
        s.d.rectangle(q,fill=fill,outline=edge,width=w); s.e.rectangle(q,fill=want,outline=wantedge,width=w)
def scene(n,r,rng):
    """something like a photograph: light from one side, things with soft and hard edges, detail of every size"""
    yy,xx=np.mgrid[0:n,0:n].astype(np.float32)/n; f=sum(noise(rng,n,c)*c**-r.uniform(.7,1.2)*2 for c in (2,4,8,16,32,64) if c<n/2)
    p=np.stack([r.uniform(60,190)+f*r.uniform(20,75)+(xx-.5)*r.uniform(-90,90)+(yy-.5)*r.uniform(-90,90) for _ in range(3)],-1); m=p.mean(-1,keepdims=True); p=m+(p-m)*r.uniform(0,.8)
    for _ in range(r.randint(2,9)):
        a,b,u,v=r.uniform(.03,.3),r.uniform(.03,.45),r.random(),r.random(); d=((xx-u)/a)**2+((yy-v)/b)**2+noise(rng,n,5)*r.uniform(0,.5); w=1/(1+np.exp(np.clip((d-1)*r.choice([4,12,40]),-30,30)))
        c=np.array([r.uniform(5,245)]*3)+np.array([r.uniform(-45,45) for _ in range(3)]); lit=1+(xx-u)/a*r.uniform(-.35,.35)+(yy-v)/b*r.uniform(-.35,.35); p=p*(1-w[...,None])+c*np.clip(lit,.3,1.6)[...,None]*w[...,None]
    return p*1.
def clean(n,r,rng):
    """the page as printed (RGB) and what the scan should make of it (from 0 to 255)"""
    dark=r.random()<.07     # a dark page or slide with light letters
    g=tuple(r.choice([(20,20,24),(35,35,40),(20,35,80),(60,60,66),(15,60,60),(90,20,30)])) if dark else 'white'; t=Twin(n,g,(tone(g) if TONES else 0) if dark else 255); ink=255 if dark else 0
    def col():
        if dark: return r.choice([(255,)*3,(255,)*3,(235,)*3,(255,240,170),(190,215,255)])
        k=r.random()
        if k<.72: g=r.choice([0,0,0,15,30,60,90]); return (g,g,g)
        if k<.9: c=[r.randint(0,60),r.randint(0,90),r.randint(90,190)]; r.shuffle(c) if r.random()<.5 else None; return tuple(c)
        g=r.randint(100,150); return (g,g,g)
    if r.random()<(.34 if TONES else .10):      # a picture: it has edges and details, unlike a shadow
        x,y=r.randint(-30,n//2),r.randint(-30,n//2); w,h=r.randint(60,n*3//4),r.randint(60,n*3//4); p=np.stack([noise(rng,max(w,h),r.choice([12,25,50]))*r.uniform(25,70)+r.randint(60,190) for _ in range(3)],-1)[:h,:w]
        if TONES and r.random()<.65: p=scene(max(w,h),r,rng)[:h,:w]
        if r.random()<.5: p=p.mean(-1,keepdims=True).repeat(3,-1)
        if TONES and r.random()<.3:  # printed with a screen of dots
            yy,xx=np.mgrid[0:h,0:w]; k=r.uniform(.9,2.4); u=r.uniform(0,1.5); p=p+r.uniform(10,60)*(np.sin((xx*np.cos(u)+yy*np.sin(u))*k)*np.sin((yy*np.cos(u)-xx*np.sin(u))*k))[...,None]
        p=Image.fromarray(np.clip(p,0,248 if TONES else 235).astype(np.uint8)); e=ImageDraw.Draw(p)
        for _ in range(r.randint(3,14)): u,v,k=r.randint(-10,w),r.randint(-10,h),r.randint(5,80); (e.ellipse if r.random()<.6 else e.rectangle)([u,v,u+k,v+r.randint(5,80)],fill=tuple(r.randint(0,230) for _ in range(3)))
        t.a.paste(p,(x,y)); t.b.paste(p.convert('L'),(x,y))
    for _ in range(r.choice([0,0,0,1,2,5]) if not dark else 0):   # boxes and rows of tables
        x,y=r.randint(-40,n),r.randint(-40,n); w,h=r.randint(30,n*2),r.randint(18,120); f=r.choice([None,(225,)*3,(205,)*3,(190,)*3,(235,240,250),(250,235,215),(200,220,245),(205,235,200),(40,40,40),(30,60,120),(120,30,30)]); e=r.choice([None,(0,0,0),(90,90,90)]); solid=bool(f) and sum(f)<400
        t.box([x,y,x+w,y+h],f,e,None if not f else 0 if solid else 255,None if not e else 0,r.choice([1,1,2,3]))
        if solid:
            ft=ImageFont.truetype(r.choice(FONTS),r.randint(14,max(15,h-4) if h<60 else 50)); t.text((x+10,y+2),' '.join(word(r) for _ in range(12)),ft,'white',255)
    if r.random()<.2:
        for _ in range(r.randint(1,8)):
            y=r.randint(0,n); t.line([(0,y),(n,y)],col(),ink,width=r.choice([1,1,2,3]))
        for _ in range(r.randint(0,4)): x=r.randint(0,n); t.line([(x,0),(x,n)],col(),ink,width=r.choice([1,1,2]))
    if not dark and r.random()<.22:      # a printed band or box of plain grey or colour: a ground, not ink, so it becomes white
        g=r.randint(118,205); f=(g,g,g) if r.random()<.6 else tuple(min(235,max(90,g+r.randint(-45,45))) for _ in range(3))
        if r.random()<.6: w=r.randint(n//6,n); x0=r.choice([-10,-10,r.randint(0,n-20),n-w]); q=[x0,r.choice([-10,-10,r.randint(0,n//2)]),x0+w,n+10] if r.random()<.6 else [-10,x0,n+10,x0+w]
        else: x0,y0=r.randint(-60,n-60),r.randint(-60,n-60); q=[x0,y0,x0+r.randint(60,n),y0+r.randint(40,n)]
        t.box(q,f,None,255,None,1)
        if r.random()<.5:                # printed with dots
            c=np.asarray(t.a).astype(np.float32); m=(np.abs(c-np.array(f)).max(-1)<2)[...,None]; yy,xx=np.mgrid[0:n,0:n]; k=r.uniform(.6,2.4); u=r.uniform(0,1.5)
            c=c+m*r.uniform(6,40)*(np.sin((xx*np.cos(u)+yy*np.sin(u))*k)*np.sin((yy*np.cos(u)-xx*np.sin(u))*k))[...,None]; t.a=Image.fromarray(np.clip(c,0,255).astype(np.uint8)); t.d=ImageDraw.Draw(t.a)
    y=r.randint(-30,20)
    if r.random()<.93:
        base=int(np.exp(r.uniform(math.log(13),math.log(44)))); f=r.choice(FONTS); c=col(); x0=r.choice([-60,-60,r.randint(0,n//2)])
        while y<n:
            if r.random()<.2: f=r.choice(FONTS)
            s=base if r.random()<.85 else min(90,int(base*r.uniform(1.2,2.4)))
            if r.random()<.15: c=col()
            if r.random()<.1: y+=r.randint(10,90)
            try: ft=ImageFont.truetype(f,s)
            except Exception: f=r.choice(FONTS); continue
            q=''
            while len(q)<2.6*n/s+6: q+=word(r)+' '
            t.text((x0+(r.randint(-10,10)),y),q,ft,c,ink); y+=int(s*r.uniform(1.15,1.7))
    if r.random()<.10 and not dark:      # a dark box with several lines of light text
        w,h=r.randint(n//3,n+200),r.randint(n//6,n); x,y=r.randint(-100,n-60),r.randint(-60,n-40); t.box([x,y,x+w,y+h],r.choice([(25,)*3,(40,)*3,(60,)*3,(30,60,120),(110,25,30),(20,90,60),(80,80,86)]),None,0,None,1); c=r.choice([(255,)*3,(255,)*3,(225,)*3,(250,220,90),(170,200,250)]); u=y+r.randint(4,16)
        while u<min(n,y+h-14):
            k=r.randint(13,40)
            if u+k*1.3>y+h: break
            f=ImageFont.truetype(r.choice(FONTS),k); q=word(r)
            while f.getlength(q+' m')<w-60 and len(q)<60: q+=' '+word(r)
            if f.getlength(q)<w-12: t.text((x+8,u),q,f,c,255)
            u+=int(k*r.uniform(1.25,1.8))
    if r.random()<.22 and not dark:      # a hand
        c=r.choice([(20,30,140),(10,10,10),(30,60,190),(170,30,40)]); w=r.uniform(1.4,4)
        for _ in range(r.randint(1,7)):
            x,yy=r.uniform(0,n),r.uniform(0,n); q=[(x,yy)]; a=r.uniform(-1,1); st=r.uniform(3,9); b=r.uniform(-.4,.4)
            for k in range(r.randint(20,160)): b=.85*b+r.gauss(0,.22); a+=b; x+=st*(math.cos(a)*.7+.35); yy+=st*math.sin(a); q.append((x,yy))
            t.line(q,c,0,width=max(1,round(w)),joint='curve')
    return np.asarray(t.a).astype(np.float32),np.asarray(t.b).astype(np.float32)
def shade(n,r,rng):
    """how much light every place gets, about 1"""
    s=np.ones((n,n),np.float32); yy,xx=np.mgrid[0:n,0:n].astype(np.float32)/n
    s*=np.exp(noise(rng,n,2)*r.uniform(0,.22))
    k=r.random()
    if k<.55:               # creases: planes that meet in sharp edges
        o=r.uniform(-1,1),r.uniform(-1,1); f=np.zeros((n,n),np.float32)
        for _ in range(r.randint(1,5)):
            a=r.uniform(0,np.pi); t=np.cos(a)*(xx-r.random())+np.sin(a)*(yy-r.random())+noise(rng,n,3)*.02; w=r.choice([.002,.01,.05,.2])
            kind=r.random()
            if kind<.4: f+=np.tanh(t/w)*r.uniform(.03,.16)
            elif kind<.75: f-=np.abs(t)*r.uniform(-.8,.8)
            else: f+=np.exp(-(t/r.choice([.004,.01,.03]))**2)*r.uniform(-.35,.2)
        s*=np.exp(np.clip(f,-.8,.35))
    if r.random()<.35:      # crumpled
        f=np.zeros((n,n),np.float32); 
        for c in (3,6,12): f+=np.abs(noise(rng,n,c))*r.uniform(-.12,.12)
        s*=np.exp(f)
    if r.random()<.6:       # shadows of a hand, a phone, a lamp
        for _ in range(r.randint(1,2)):
            a=r.uniform(0,2*np.pi); t=np.cos(a)*(xx-r.random())+np.sin(a)*(yy-r.random())+noise(rng,n,4)*r.choice([0,.02,.08]); w=np.exp(r.uniform(math.log(.002),math.log(.3))); s*=1-r.uniform(.15,.7)/(1+np.exp(-np.clip(t/w,-30,30)))
    return s
def photo(c,r,rng):
    n=c.shape[0]; ref=c/255
    if r.random()<.25:      # the other side shines through
        o=clean(n,r,rng)[0][:, ::-1]; ref=ref*(1-(1-cv2.GaussianBlur(o,(0,0),r.uniform(1,3))/255)*r.uniform(.04,.2))
    fade=r.choice([0,0,r.uniform(0,.35)]); ref=fade+ref*(1-fade)
    if r.random()<.15:
        m=np.clip(noise(rng,n,r.choice([2,4]))-r.uniform(.6,1.4),0,.6); ref=ref*(1-m[...,None]*np.array([.15,.3,.55])*r.uniform(.3,1.1))
    paper=np.array([r.uniform(.86,1),r.uniform(.86,1),r.uniform(.78,1)])
    if r.random()<.08: paper=np.array([r.uniform(.6,1) for _ in range(3)])
    im=ref*paper*shade(n,r,rng)[...,None]*r.uniform(.45,.98)
    im*=1+rng.normal(0,r.choice([0,.008,.02]),(n,n,1))
    if r.random()<.35: im=im+r.uniform(0,.12)*np.exp(noise(rng,n,2)*.4)[...,None]      # haze
    b=r.uniform(0,1.5)
    if b>.35: im=cv2.GaussianBlur(im,(0,0),b)
    if r.random()<.15:
        k=r.randint(2,5); K=np.zeros((k,k),np.float32); K[(k//2,slice(None)) if r.random()<.5 else (slice(None),k//2)]=1/k; im=cv2.filter2D(im,-1,K)
    if r.random()<.4: z=r.uniform(.5,.95); im=cv2.resize(cv2.resize(im,None,fx=z,fy=z,interpolation=cv2.INTER_AREA),(n,n),interpolation=cv2.INTER_LINEAR)
    im=np.clip(im,0,1)**r.uniform(.85,1.2)*255+rng.normal(0,r.uniform(0,7),(n,n,3))
    if r.random()<.5: im=im+cv2.GaussianBlur(rng.normal(0,1,(n,n,1)).astype(np.float32),(0,0),1.2)[...,None]*r.uniform(0,10)
    if r.random()<.35: g=cv2.GaussianBlur(im,(0,0),1.5); im=im+(im-g)*r.uniform(.3,1.2)   # cameras sharpen
    im=np.clip(im,0,255).astype(np.uint8)
    return cv2.imdecode(cv2.imencode('.jpg',im,[1,r.randint(55,97)])[1],1)
def pair(seed,n=256):
    r=random.Random(seed); rng=np.random.default_rng(seed); c,y=clean(n+32,r,rng)
    if r.random()<.5:
        M=cv2.getRotationMatrix2D((n/2+16,n/2+16),r.gauss(0,1.5) if r.random()<.9 else r.choice([90,180,270]),1); c,y=(np.clip(cv2.warpAffine(v,M,(n+32,n+32),flags=cv2.INTER_CUBIC,borderMode=cv2.BORDER_REPLICATE),0,255) for v in (c,y))
    p=photo(c,r,rng); return p[16:-16,16:-16],(y/255)[16:-16,16:-16].astype(np.float32)
