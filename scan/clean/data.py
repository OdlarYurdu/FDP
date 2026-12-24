"""Pairs of a clean page and a photo of it, all drawn by this file: no photos of others are needed."""
import cv2,numpy as np,random,subprocess,math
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
def clean(n,r,rng):
    """the page as printed: RGB, white paper"""
    im=Image.new('RGB',(n,n),'white'); d=ImageDraw.Draw(im)
    def col():
        k=r.random()
        if k<.72: g=r.choice([0,0,0,15,30,60,90]); return (g,g,g)
        if k<.9: c=[r.randint(0,60),r.randint(0,90),r.randint(90,190)]; r.shuffle(c) if r.random()<.5 else None; return tuple(c)
        g=r.randint(100,150); return (g,g,g)
    if r.random()<.10:      # a picture
        x,y=r.randint(-60,n//2),r.randint(-60,n//2); w,h=r.randint(60,n),r.randint(60,n); p=np.stack([noise(rng,max(w,h),r.choice([3,6,14,30]))*r.uniform(20,60)+r.randint(60,190) for _ in range(3)],-1)[:h,:w]
        if r.random()<.5: p=p.mean(-1,keepdims=True).repeat(3,-1)
        im.paste(Image.fromarray(np.clip(p,0,235).astype(np.uint8)),(x,y))
    for _ in range(r.choice([0,0,0,1,2])):   # boxes and rows of tables
        x,y=r.randint(-40,n),r.randint(-40,n); w,h=r.randint(30,n*2),r.randint(18,120); f=r.choice([None,(225,)*3,(205,)*3,(235,240,250),(250,235,215),(40,40,40),(30,60,120)]); d.rectangle([x,y,x+w,y+h],fill=f,outline=r.choice([None,(0,0,0),(90,90,90)]),width=r.choice([1,1,2,3]))
        if f and sum(f)<400:
            ft=ImageFont.truetype(r.choice(FONTS),r.randint(14,max(15,h-4) if h<60 else 50)); d.text((x+10,y+2),' '.join(word(r) for _ in range(12)),fill='white',font=ft)
    if r.random()<.2:
        for _ in range(r.randint(1,8)):
            y=r.randint(0,n); d.line([(0,y),(n,y)],fill=col(),width=r.choice([1,1,2,3]))
        for _ in range(r.randint(0,4)): x=r.randint(0,n); d.line([(x,0),(x,n)],fill=col(),width=r.choice([1,1,2]))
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
            t=''; 
            while len(t)<2.6*n/s+6: t+=word(r)+' '
            d.text((x0+(r.randint(-10,10)),y),t,fill=c,font=ft); y+=int(s*r.uniform(1.15,1.7))
    if r.random()<.22:      # a hand
        c=r.choice([(20,30,140),(10,10,10),(30,60,190),(170,30,40)]); w=r.uniform(1.4,4)
        for _ in range(r.randint(1,7)):
            x,yy=r.uniform(0,n),r.uniform(0,n); q=[(x,yy)]; a=r.uniform(-1,1); st=r.uniform(3,9); b=r.uniform(-.4,.4)
            for k in range(r.randint(20,160)): b=.85*b+r.gauss(0,.22); a+=b; x+=st*(math.cos(a)*.7+.35); yy+=st*math.sin(a); q.append((x,yy))
            d.line(q,fill=c,width=max(1,round(w)),joint='curve')
    a=np.asarray(im).astype(np.float32)
    return a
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
        o=clean(n,r,rng)[:, ::-1]; ref=ref*(1-(1-cv2.GaussianBlur(o,(0,0),r.uniform(1,3))/255)*r.uniform(.04,.2))
    fade=r.choice([0,0,r.uniform(0,.45)]); ref=fade+ref*(1-fade)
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
def target(c):
    g=c@np.array([.299,.587,.114],np.float32); return np.clip((g-8)/(246-8),0,1)
def pair(seed,n=256):
    r=random.Random(seed); rng=np.random.default_rng(seed); c=clean(n+32,r,rng)
    if r.random()<.5:
        M=cv2.getRotationMatrix2D((n/2+16,n/2+16),r.gauss(0,1.5) if r.random()<.9 else r.choice([90,180,270]),1); c=cv2.warpAffine(c,M,(n+32,n+32),flags=cv2.INTER_CUBIC,borderValue=(255,)*3); c=np.clip(c,0,255)
    p=photo(c,r,rng); return p[16:-16,16:-16],target(c)[16:-16,16:-16].astype(np.float32)
