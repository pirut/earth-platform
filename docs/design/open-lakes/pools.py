import sys,os,numpy as np
from scipy import ndimage as nd
W=os.path.expanduser('~/.cache/earth-100x/open-lakes/p/raw/')
WHY=['LEVEL','NOT','SEA','GLAC','SLOPES','BIG','?6','?7','?8','?9','?10']
def load(p):
    b=open(W+p+'.bin','rb').read(); n,x,z=np.frombuffer(b[:12],'>i4'); m=np.frombuffer(b[12:20],'>f8')[0]
    return n,x,z,m,np.frombuffer(b[20:],'>f4').reshape(n,n,6).astype(float)
def pools(p,least=60,show=30):
    n,x0,z0,mpb,a=load(p+'-closed'); _,_,_,_,b=load(p+'-open')
    f=a[...,1].astype(int); wet=(f&1)>0; deck=(f&2)>0; sea=62
    ca=a[...,4]-sea; cb=b[...,4]-sea; ca[~wet]=np.nan
    print(f'== {p} {mpb:.2f} m/block, deck cells {int(deck.sum())}, water {int(wet.sum())}')
    lab=np.zeros((n,n),int); k=0
    for v in np.unique(ca[wet]):
        l,c=nd.label(ca==v); l[l>0]+=k; lab+=l; k+=c
    size=np.bincount(lab.ravel(),minlength=k+1); ids=[i for i in np.argsort(-size) if i and size[i]>=least]
    near=nd.grey_dilation(np.where(deck,1,0),size=(5,5))>0
    tot={}
    for i in ids[:show]:
        m=lab==i; c=ca[m][0]; o=cb[m]; vals,cnt=np.unique(np.where(o<-1000,np.nan,o),return_counts=True); j=np.argsort(-cnt)[:3]
        h=a[...,0][m]; why=np.bincount(a[...,2][m].astype(int)+1).argmax()-1; whyo=np.bincount(b[...,2][m].astype(int)+1).argmax()-1
        jo=((a[...,1][m].astype(int)&16)>0).mean(); joo=((b[...,1][m].astype(int)&16)>0).mean(); sw=((b[...,1][m].astype(int)&8)>0).mean()
        ys,xs=np.where(m)
        print(f'{i:4d} cells {size[i]:6d} {"edge" if ys.min()==0 or xs.min()==0 or ys.max()==n-1 or xs.max()==n-1 else "    "} closed {c:+.0f} {WHY[why]:6s} open '+' '.join(f'{vals[q]:+.0f}:{100*cnt[q]//size[i]}%' for q in j)+f' {WHY[whyo]:6s} joins {jo:.2f}->{joo:.2f} seaW {sw:.2f} DEM q25 {np.quantile(h,.25):+.1f} med {np.median(h):+.1f} q75 {np.quantile(h,.75):+.1f} deck-adj {int((near&m).sum())} at {int(xs.mean()*8+x0)},{int(ys.mean()*8+z0)}')
    ch=wet&(a[...,4]!=b[...,4]); print('changed water cells',int(ch.sum()))
    # each crossing: water on either side
    dl,dn=nd.label(deck,np.ones((3,3)))
    rows=[]
    for s,i in zip(nd.find_objects(dl),range(1,dn+1)):
        if (dl[s]==i).sum()<4: continue
        s=tuple(slice(max(0,q.start-10),q.stop+10) for q in s); d=dl[s]==i
        r=nd.binary_dilation(d,iterations=8)&wet[s]&~nd.binary_dilation(d,iterations=1); c,cn=nd.label(r)
        sides=sorted([(int((c==q).sum()),float(np.median(a[...,0][s][c==q])),float(np.median(ca[s][c==q])),float(np.median(cb[s][c==q]))) for q in range(1,cn+1) if (c==q).sum()>12],reverse=True)[:3]
        if len(sides)>1 and len({q[2] for q in sides})>1: rows.append((i,int(d.sum()),sides))
    for i,c,sides in rows[:20]: print(f'  deck {i} cells {c}: '+' | '.join(f'{q[0]} cells DEM {q[1]:+.1f} closed {q[2]:+.0f} open {q[3]:+.0f}' for q in sides))
if __name__=='__main__':
    for p in sys.argv[1:]: pools(p)
