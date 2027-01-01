import sys; sys.path.insert(0,'tools')
from pools import *
def rule(p,share=.5,least=12):
    n,x0,z0,mpb,a=load(p+'-closed'); _,_,_,_,b=load(p+'-open')
    f=a[...,1].astype(int); g=b[...,1].astype(int); wet=(f&1)>0; deck=(f&2)>0
    ca=np.where(wet,a[...,4]-62,np.nan); cb=np.where(wet|deck,b[...,4]-62,np.nan); ca[ca<-1000]=np.nan; cb[cb<-1000]=np.nan
    lab=np.zeros((n,n),int); k=0
    for v in np.unique(ca[~np.isnan(ca)]):
        l,c=nd.label(ca==v); l[l>0]+=k; lab+=l; k+=c
    js=((g&24)>0)&(b[...,2]==2)   # open: joins the sea or is it, and the finder says so
    size=np.bincount(lab.ravel(),minlength=k+1); hit=np.bincount(lab.ravel(),js.ravel(),minlength=k+1)
    was=np.zeros(k+1); was[lab.ravel()]=np.nan_to_num(ca.ravel())
    sea=(hit>=share*size)&(size>=least); sea[0]=False
    r=np.where(sea[lab]&~np.isnan(ca),0,ca)
    dl,dn=nd.label(deck,np.ones((3,3))); out=[]
    for s,i in zip(nd.find_objects(dl),range(1,dn+1)):
        if (dl[s]==i).sum()<4: continue
        s=tuple(slice(max(0,q.start-10),q.stop+10) for q in s); d=dl[s]==i
        c,cn=nd.label(nd.binary_dilation(d,iterations=6)&~np.isnan(ca[s]))
        sides=[(c==q) for q in range(1,cn+1) if (c==q).sum()>8]
        t=lambda m: [int(np.nan_to_num(np.nanmedian(m[s][q]),nan=-99)) for q in sides]
        o=t(cb) if not any(np.isnan(cb[s][q]).all() for q in sides) else [int(np.nan_to_num(np.nanmedian(cb[s][q]),nan=-99)) for q in sides]
        yx=np.argwhere(dl==i).mean(0); X=(yx[1]*8+x0); Z=(yx[0]*8+z0); R=6378137.; e=EQ[p] 
        lon=np.degrees(X*e/R); lat=np.degrees(np.arctan(np.sinh(-Z*e/R)))
        out.append((i,int(d.sum()),t(ca),t(r),o,[round(float(np.median(a[...,0][s][q])),1) for q in sides],lat,lon))
    st=lambda v: len(v)>1 and max(v)!=min(v)
    print(f'== {p}: crossings {len(out)}, steps closed {sum(st(q[2]) for q in out)}, rule {sum(st(q[3]) for q in out)}, all open {sum(st([v for v in q[4] if v>-99]) for q in out)}; cells changed by the rule {int((np.nan_to_num(r)!=np.nan_to_num(ca)).sum())}, by all open {int((np.nan_to_num(cb)!=np.nan_to_num(ca))[wet].sum())}')
    for i in np.where(sea&(was!=0))[0]:
        m=lab==i; yx=np.argwhere(m).mean(0); X=(yx[1]*8+x0); Z=(yx[0]*8+z0); h=a[...,0][m]
        print(f'   to sea: {size[i]} cells from {was[i]:+.0f} share {hit[i]/size[i]:.2f} DEM q25 {np.quantile(h,.25):+.1f} med {np.median(h):+.1f} at {np.degrees(np.arctan(np.sinh(-Z*EQ[p]/6378137.))):.4f},{np.degrees(X*EQ[p]/6378137.):.4f}')
    for q in out:
        if st(q[2]) or st(q[3]): print(f'   step deck {q[0]} {q[1]} cells closed {q[2]} rule {q[3]} open {q[4]} DEM {q[5]} at {q[6]:.4f},{q[7]:.4f}')
import math
EQ=None
if __name__=='__main__':
    EQ=dict.fromkeys(sys.argv[1:],1/math.cos(math.radians(37.7240)))
    for p in sys.argv[1:]: rule(p)
