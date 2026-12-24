"""Makes the models smaller without training them anew: weights are kept as 8-bit numbers with a scale for every channel, and the
text model forgets the signs of scripts that FDP does not read. Usage: shrink.py DIR_WITH_DOWNLOADS OUTPUT_DIR"""
import sys,onnx,numpy as np,yaml,unicodedata
from onnx import numpy_helper as nh, helper, TensorProto as T
def small(m,least=2048):
    g=m.graph; new=[]
    for i in list(g.initializer):
        if i.data_type!=T.FLOAT: continue
        w=nh.to_array(i)
        if w.size<least or w.ndim<2: continue
        ax=1 if w.ndim==2 else 0                       # columns of a matrix, filters of a convolution
        r=tuple(a for a in range(w.ndim) if a!=ax); s=np.abs(w).max(axis=r,keepdims=True)/127; s[s==0]=1
        q=np.clip(np.round(w/s),-127,127).astype(np.int8); n=i.name; g.initializer.remove(i)
        g.initializer.extend([nh.from_array(q,n+'_8'),nh.from_array(s.astype(np.float32),n+'_s')])
        new+= [helper.make_node('Cast',[n+'_8'],[n+'_f'],to=T.FLOAT),helper.make_node('Mul',[n+'_f',n+'_s'],[n])]
    for k,x in enumerate(new): g.node.insert(k,x)
    del g.value_info[:]
    for i in [i for i in g.input if any(i.name+'_8'==x.name for x in g.initializer)]: g.input.remove(i)
    return m
def keep(c):
    if len(c)!=1: return False
    o=ord(c)
    if o<0x250 or c in 'əẞ': return True            # Latin with ə, ğ, ı, ş …
    if 0x370<=o<0x400 and unicodedata.category(c)[0]=='L': return True   # Greek
    return 0x2010<=o<0x2070 or 0x2070<=o<0x20a0 or 0x20a0<=o<0x20d0 or 0x2100<=o<0x2300 or 0x25a0<=o<0x2600 or 0x2700<=o<0x27c0 or o in (0x2ab0,0x2aaf,0x2a7d,0x2a7e)
def fewer(m,chars):
    g=m.graph; I={i.name:i for i in g.initializer}; w=nh.to_array(I['linear_8.w_0']); b=nh.to_array(I['linear_8.b_0'])
    k=[0]+[i+1 for i,c in enumerate(chars) if keep(c)]+[len(chars)+1]; assert w.shape[1]==len(chars)+2
    I['linear_8.w_0'].CopyFrom(nh.from_array(w[:,k],'linear_8.w_0')); I['linear_8.b_0'].CopyFrom(nh.from_array(b[...,k],'linear_8.b_0'))
    del g.value_info[:]; g.output[0].type.tensor_type.shape.dim[2].dim_value=len(k)
    return m,''.join(chars[i-1] for i in k[1:-1])
if __name__=='__main__':
    a,o=sys.argv[1:3]; import os; os.makedirs(o,exist_ok=True)
    ch=yaml.safe_load(open(a+'/rec-6small.yml'))['PostProcess']['character_dict']
    for f,t in (('corners','corners'),('uvdoc','flatten'),('det-6small','lines')): onnx.save(small(onnx.load(f'{a}/{f}.onnx')),f'{o}/{t}.onnx')
    m,c=fewer(onnx.load(a+'/rec-6small.onnx'),ch); onnx.save(small(m),o+'/letters.onnx'); open(o+'/letters.txt','w').write(c); print(len(c),c)
