"""Trains the network that turns a photo of a page into black letters on white paper. Usage: train.py MINUTES
Goes on from n.pt when that exists. T and W are the numbers of threads and of processes that draw pages."""
import sys,time,math,os,torch,torch.nn.functional as F,numpy as np; from torch.utils.data import DataLoader,IterableDataset; from net import Net; from data import pair
torch.set_num_threads(int(os.environ.get('T','2'))); MIN=float(sys.argv[1]); W=int(os.environ.get('W','2')); BS=int(os.environ.get('BS','6')); SIZE=384
class D(IterableDataset):
    def __iter__(s):
        w=torch.utils.data.get_worker_info(); k=int(time.time()*1000)%10**9*100+w.id
        while True: a,b=pair(k,SIZE); k+=W; yield torch.from_numpy(a.copy()).permute(2,0,1),torch.from_numpy(b)[None]
def lossf(p,y):
    """letters count more than paper, whether dark or light, and grey on what should be white paper counts most"""
    stroke=((F.max_pool2d(y,9,1,4)-y>.25)|(y+F.max_pool2d(-y,9,1,4)>.25)).float(); paper=(y>.97).float()
    g=((p[...,1:]-p[...,:-1])-(y[...,1:]-y[...,:-1])).abs().mean()+((p[...,1:,:]-p[...,:-1,:])-(y[...,1:,:]-y[...,:-1,:])).abs().mean()
    return ((p-y).abs()*(1+2*stroke)).mean()+.5*g+((p-y)**2).mean()+(F.relu(.96-p)*paper).sum()/paper.sum().clamp(min=1)
if __name__=='__main__':
    n=Net().to(memory_format=torch.channels_last); s=0
    if os.path.exists('n.pt'): c=torch.load('n.pt'); n.load_state_dict(c['n']); s=c['s']
    elif os.path.exists('start.pt'): n.load_state_dict(torch.load('start.pt')['n'])      # knows letters and shadows already
    e=Net(); e.load_state_dict(n.state_dict()); o=torch.optim.AdamW(n.parameters(),1e-3,weight_decay=1e-4); t0=time.time(); av=0; L0=float(os.environ.get('LR','2.5e-3'))
    for a,b in DataLoader(D(),batch_size=BS,num_workers=W,prefetch_factor=4):
        f=(time.time()-t0)/60/MIN
        if f>=1: break
        for g in o.param_groups: g['lr']=L0*min(1,(s+1)/200)*(.5+.5*math.cos(math.pi*f))+1e-5
        l=lossf(n(a.float().div(255).to(memory_format=torch.channels_last)),b); o.zero_grad(); l.backward(); torch.nn.utils.clip_grad_norm_(n.parameters(),1.); o.step(); s+=1; av=.98*av+.02*l.item() if av else l.item()
        with torch.no_grad():
            k=min(.998,s/(s+20))
            for p,q in zip(e.state_dict().values(),n.state_dict().values()): p.lerp_(q,1-k) if p.is_floating_point() else p.copy_(q)
        if s%100==0: print(s,round(av,4),round((time.time()-t0)/60,1),flush=True); torch.save({'n':e.state_dict(),'s':s},'n.pt.tmp'); os.replace('n.pt.tmp','n.pt')
        if s%2000==0: torch.save({'n':e.state_dict(),'s':s},f'n-{s}.pt')      # to choose from on photos of real pages
    torch.save({'n':e.state_dict(),'s':s},'n.pt'); print('done',s,av)
