import sys,math; sys.path.insert(0,'tools')
from pools import *
e=1/math.cos(math.radians(37.7240))
for p in sys.argv[1:]:
    n,x0,z0,mpb,a=load(p+'-closed'); _,_,_,_,b=load(p+'-open')
    wet=(a[...,1].astype(int)&1)>0; ca=np.where(wet,a[...,4]-62,np.nan); cb=b[...,4]-62.
    print('==',p,'wet cells',int(wet.sum()))
    rows=[]
    for v in np.unique(ca[~np.isnan(ca)]):
        l,c=nd.label(ca==v)
        for i in range(1,c+1):
            m=l==i
            if m.sum()<100: continue
            ch=m&(cb!=ca)
            w,k=np.unique(cb[m],return_counts=True); yx=np.argwhere(m).mean(0)
            rows.append((int(ch.sum()),int(m.sum()),int(v),{int(q):int(t) for q,t in zip(w,k) if t>20},round(float(np.quantile(a[...,0][m],.25)),1),round(float(np.median(a[...,0][m])),1),round(math.degrees(math.atan(math.sinh(-(yx[0]*8+z0)*e/6378137))),4),round(math.degrees((yx[1]*8+x0)*e/6378137),4)))
    for r in sorted(rows,reverse=True)[:14]:
        if r[0]>40 or r[1]>3000: print(r)
