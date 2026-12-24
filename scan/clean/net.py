"""The network: about 300 000 weights; gets RGB from 0 to 1 and gives the brightness of the clean page, for any size that 32 divides."""
import torch,torch.nn as nn,torch.nn.functional as F
class B(nn.Module):
    def __init__(s,c,d=1):
        super().__init__(); s.a=nn.Conv2d(c,c,3,padding=d,dilation=d,groups=c,bias=False); s.n=nn.BatchNorm2d(c); s.b=nn.Conv2d(c,c*2,1); s.c=nn.Conv2d(c*2,c,1)
    def forward(s,x): return x+s.c(F.relu(s.b(s.n(s.a(x)))))
class Net(nn.Module):
    def __init__(s,C=(24,32,48,64,80)):
        super().__init__(); s.i=nn.Conv2d(12,C[0],3,padding=1); s.e=nn.ModuleList([nn.Sequential(B(c),B(c)) for c in C[:-1]]); s.d=nn.ModuleList([nn.Conv2d(a,b,2,stride=2) for a,b in zip(C,C[1:])]); s.m=nn.Sequential(B(C[-1]),B(C[-1],2),B(C[-1],4),B(C[-1]))
        s.u=nn.ModuleList([nn.Conv2d(a,b,1) for a,b in zip(C[:0:-1],C[-2::-1])]); s.f=nn.ModuleList([nn.Sequential(B(c),B(c)) for c in C[-2::-1]]); s.o=nn.Conv2d(C[0],4,3,padding=1)
    def forward(s,x):
        x=s.i(F.pixel_unshuffle(x*2-1,2)); k=[]
        for e,d in zip(s.e,s.d): x=e(x); k.append(x); x=d(x)
        x=s.m(x)
        for u,f in zip(s.u,s.f): x=f(F.interpolate(u(x),scale_factor=2.,mode='nearest')+k.pop())
        return torch.sigmoid(F.pixel_shuffle(s.o(x),2))
if __name__=='__main__': n=Net(); print(sum(p.numel() for p in n.parameters()))
