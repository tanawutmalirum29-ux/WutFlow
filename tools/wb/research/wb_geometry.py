"""WB offline evidence prototype: grayscale geometry; no runtime, cloud or control.

All recognized masks are *candidates* from the supplied raster. Synthetic fixtures are
separate from real screenshot replay. No registry approval or game-rule inference.
"""
from __future__ import annotations
from dataclasses import dataclass, asdict
from itertools import combinations
from pathlib import Path
import argparse, hashlib, json
import numpy as np
from PIL import Image
from scipy import ndimage as ndi

@dataclass(frozen=True)
class Rect:
    x0:int; y0:int; x1:int; y1:int
    @property
    def width(self): return self.x1-self.x0
    @property
    def height(self): return self.y1-self.y0
    @property
    def center(self): return ((self.x0+self.x1)/2,(self.y0+self.y1)/2)
    def normalized(self,w,h):
        return [self.x0/w,self.y0/h,self.x1/w,self.y1/h]
    def crop(self,a): return a[self.y0:self.y1,self.x0:self.x1]
    def iou(self,other):
        area=max(0,min(self.x1,other.x1)-max(self.x0,other.x0))*max(0,min(self.y1,other.y1)-max(self.y0,other.y0))
        return area/(self.width*self.height+other.width*other.height-area)

def grayscale(path: str|Path, clockwise:int=0):
    if clockwise not in (0,90,180,270): raise ValueError("orientation must be explicit quarter turn")
    im=Image.open(path).convert('L')
    if clockwise: im=im.rotate(-clockwise,expand=True)
    return np.asarray(im,dtype=float)

def _components(mask,min_pixels):
    labels,n=ndi.label(mask)
    sizes=np.bincount(labels.ravel())
    objects=ndi.find_objects(labels)
    for i,s in enumerate(objects,1):
        if s is not None and sizes[i]>=min_pixels:
            yield Rect(s[1].start,s[0].start,s[1].stop,s[0].stop),int(sizes[i]),labels==i

def _axis_seams(b):
    n=b.shape[1];step=n/8
    if step<12: return []
    d=max(2,round(.18*step));tol=max(1,round(.08*step))
    # At each expected seam compare robust line intensity to symmetric inner-cell
    # samples. Same logic handles either dark or bright grid lines.
    def contrast(j):
        return float(np.median((b[:,j-d]+b[:,j+d])*0.5-b[:,j]))
    ans=[]
    for i in range(1,8):
        pos=round(i*step)
        peaks=[contrast(j) for j in range(pos-tol,pos+tol+1)]
        pk=max(peaks,key=abs)
        # Compare to non-lattice phases, not just arbitrary high gradients.
        off=max(abs(contrast(round(pos+k*step))) for k in (-.30,.30))
        ans.append((float(abs(pk)),float(off),float(pk)))
    return ans

def _grid_quality(a,rect):
    b=rect.crop(a)
    if min(b.shape)<96: return None
    axes=[_axis_seams(b),_axis_seams(b.T)]
    if any(not x for x in axes):return None
    qualities=[]
    for v in axes:
        good=[x for x in v if x[0]>=max(2.2,x[1]+1.35)]
        # Grid seams ought to have consistent sign; texture edges need not.
        consistent=max(sum(x[2]>0 for x in good),sum(x[2]<0 for x in good))
        if consistent<5:return None
        qualities.append((consistent,float(np.median([min(25,x[0]-x[1]) for x in v]))))
    aspect=abs(rect.width/rect.height-1)
    return min(q[0] for q in qualities)*3+sum(q[1] for q in qualities)-aspect*50

def detect_board(a):
    """Find an approximately square connected region and prove 8-cell periodic seams.

    Candidate coordinates are discovered, not pixel constants. Abstain on competing
    disjoint lattices, insufficient contrast or near-full/densely occluded backgrounds.
    """
    if a.ndim!=2 or min(a.shape)<160 or float(a.max()-a.min())<10:return None, "flat/too-small"
    h,w=a.shape
    factor=min(1.,720/max(h,w))
    small=np.asarray(Image.fromarray(a.astype(np.uint8)).resize((max(1,round(w*factor)),max(1,round(h*factor))),Image.Resampling.BILINEAR),float)
    sh,sw=small.shape
    thresholds=sorted(set(float(np.quantile(small,q)) for q in (.10,.18,.25,.32,.40,.48,.56,.65,.75,.86,.93)))
    seen=set(); ranked=[]
    for t in thresholds:
        for mask in (small<=t,small>=t):
            for r,n,_ in _components(mask, max(20,int(min(sw,sh)**2*.065))):
                if min(r.width,r.height)<.35*min(sw,sh) or max(r.width,r.height)>.99*min(sw,sh):continue
                if not .91<=r.width/r.height<=1.1 or n/(r.width*r.height)<.26:continue
                big=Rect(round(r.x0*w/sw),round(r.y0*h/sh),round(r.x1*w/sw),round(r.y1*h/sh))
                k=(big.x0,big.y0,big.x1,big.y1)
                if k in seen: continue
                seen.add(k)
                score=_grid_quality(a,big)
                if score is not None: ranked.append((score,big))
    if not ranked:return None,"no coherent 8x8 grid"
    ranked.sort(key=lambda z:z[0],reverse=True)
    q,r=ranked[0]
    if any(other.iou(r)<.72 and score>=q*.85 for score,other in ranked[1:]):
        return None,"competing grid candidates"
    return r,round(float(q),3)

def _cell_features(a,rect,cols,rows):
    features=[]
    for y in range(rows):
        row=[]
        for x in range(cols):
            sx=rect.width/cols;sy=rect.height/rows
            bx=rect.x0+x*sx;by=rect.y0+y*sy
            def p(xa,xb,ya,yb):
                patch=a[round(by+ya*sy):round(by+yb*sy),round(bx+xa*sx):round(bx+xb*sx)]
                return float(np.median(patch)) if patch.size else float('nan')
            center=p(.28,.72,.28,.72)
            edges=[p(.05,.18,.28,.72),p(.82,.95,.28,.72),p(.28,.72,.05,.18),p(.28,.72,.82,.95)]
            row.append((center,max(abs(center-e) for e in edges),max(edges)-min(edges)))
        features.append(row)
    return np.asarray(features,float)

def board_occupancy(a,rect):
    """Separate low-texture board surface and raised beveled cells using luminance only."""
    f=_cell_features(a,rect,8,8)
    # Calibrated theme limitation: require multiple coherent low-texture background cells.
    low=f[:,:,0][f[:,:,2]<6]
    if low.size<4: return None,"insufficient empty-surface reference"
    bg=float(np.median(low)); noise=float(np.median(abs(low-bg)))
    if noise>4:return None,"ambiguous background luminance"
    out=[]
    for row in f:
        states=[]
        for center,bevel,edge_range in row:
            delta=abs(center-bg)
            if delta<=max(5,noise*5) and bevel<7 and edge_range<8: states.append('0')
            elif delta>=max(12,noise*8) and edge_range>=12 and bevel>=8:states.append('1')
            # Matching center brightness can still be a cell if raised-bevel evidence is compelling.
            elif edge_range>=25 and bevel>=15: states.append('1')
            else:states.append('?')
        out.append(''.join(states))
    return '/'.join(out),{"background_median":bg,"background_mad":noise,"unknown_cells":sum(r.count('?') for r in out)}

def _fit_pitch(rects,board_cell):
    dims=np.array([d for r in rects for d in (r.width,r.height)],float)
    # Unknown common pitch and trailing component shadow; both inferred from
    # observed dimensions. Avoid aliases and unidentifiable all-square sizes.
    if np.ptp(dims)<.12*np.median(dims):return None
    solutions=[]
    for p in np.linspace(board_cell*.18,board_cell*.86,400):
        for shadow in np.linspace(0,.30*p,13):
            n=np.rint((dims-shadow)/p).astype(int)
            if np.any((n<1)|(n>8)) or np.ptp(n)==0: continue
            err=float(np.sqrt(np.mean(((dims-(n*p+shadow))/p)**2)))
            maxerr=float(np.max(abs(dims-(n*p+shadow))/p))
            if err<.08 and maxerr<.13:
                # biggest consistent pitch rejects harmonic half-cell aliases.
                solutions.append((float(p),float(shadow),err,n))
    if not solutions:return None
    biggest=max(s[0] for s in solutions)
    contenders=[s for s in solutions if s[0]>=biggest*.93]
    p,shadow,err,n=min(contenders,key=lambda s:s[2])
    return p,shadow,err,n

def _tray_proposal(a,board):
    h,w=a.shape;cell=(board.width+board.height)/16
    y0=board.y1+round(.06*cell)
    if h-y0<cell:return None,"tray region too short"
    area=a[y0:]
    med=float(np.median(area));noise=float(np.median(abs(area-med)))
    if noise>8:return None,"unstable tray background"
    fg=abs(area-med)>max(7,noise*6)
    # Scale-aware bridge for adjacent bevels, not a palette detector.
    fg=ndi.binary_closing(fg,iterations=max(1,round(cell*.025)))
    fg=ndi.binary_fill_holes(fg)
    components=[]
    for r,n,part in _components(fg,max(10,int(cell*cell*.045))):
        if min(r.width,r.height)<cell*.16 or max(r.width,r.height)>cell*3.8:continue
        if n/(r.width*r.height)<.28:continue
        components.append((Rect(r.x0,r.y0+y0,r.x1,r.y1+y0),n,part[r.y0:r.y1,r.x0:r.x1]))
    if len(components)>30:return None,"too many foreground groups"
    plans=[]
    for trip in combinations(components,3):
        trip=sorted(trip,key=lambda z:z[0].center[0])
        rects=[z[0] for z in trip]
        xx=[r.center[0] for r in rects]; yy=[r.center[1] for r in rects]
        gaps=np.diff(xx)
        if min(gaps)<cell*1.2 or max(gaps)/min(gaps)>1.45:continue
        if max(yy)-min(yy)>cell*.35:continue
        if any(x<board.x0 or x>board.x1 for x in xx):continue
        fit=_fit_pitch(rects,cell)
        if fit is not None:
            p,shadow,err,n=fit
            cost=err+float(np.ptp(yy))/cell+abs(gaps[0]-gaps[1])/cell
            plans.append((cost,trip,fit))
    if not plans:return None,"no coherent three-slot tray geometry"
    plans.sort(key=lambda z:z[0])
    best=plans[0]
    if len(plans)>1 and plans[1][0]<best[0]+.12:return None,"ambiguous tray groups"
    return (best[1],best[2]),{"background_median":med,"background_mad":noise,"component_count":len(components)}

def normalized_mask_id(rows):
    """Canonical orientation-preserving geometry ID, not a registry verification."""
    if not rows or len(rows)>8 or not rows[0] or len(rows[0])>8 or any(len(r)!=len(rows[0]) or set(r)-{'0','1'} for r in rows):
        raise ValueError("invalid binary mask")
    a=np.array([list(r) for r in rows])
    pts=np.argwhere(a=='1')
    if not pts.size:raise ValueError("empty mask")
    ymin,xmin=pts.min(axis=0);ymax,xmax=pts.max(axis=0)
    a=a[ymin:ymax+1,xmin:xmax+1]
    if ndi.label(a=='1')[1]!=1:raise ValueError("disconnected mask")
    mask='/'.join(''.join(row) for row in a)
    key=f'WB_SHAPE_V1:{a.shape[1]}x{a.shape[0]}:{mask}'
    return mask,hashlib.sha256(key.encode('ascii')).hexdigest()

def detect_tray(a,board):
    proposed,info=_tray_proposal(a,board)
    if proposed is None: return None,info
    trip,(pitch,shadow,err,ns)=proposed
    shapes=[]
    bg=info["background_median"];noise=info["background_mad"]
    for index,(r,area,part) in enumerate(trip):
        cols,rows=map(int,ns[index*2:index*2+2])
        # Component includes a right/bottom shadow; actual cell extent inferred by fit.
        # Symmetric center-core sampling is insensitive to the modest shadow offset.
        active=np.full((rows,cols),'?',dtype='<U1')
        for y in range(rows):
            for x in range(cols):
                bx=(r.width-cols*pitch)*.5+x*pitch
                by=(r.height-rows*pitch)*.5+y*pitch
                patch=part[round(by+.2*pitch):round(by+.8*pitch),round(bx+.2*pitch):round(bx+.8*pitch)]
                if patch.size==0:continue
                occ=float(np.mean(patch))
                if occ>=.77:active[y,x]='1'
                elif occ<=.16:active[y,x]='0'
        if '?' in active: return None,"ambiguous tray cell"
        occupied=np.argwhere(active=='1')
        if occupied.size==0:return None,"empty candidate group"
        ymin,xmin=occupied.min(axis=0); ymax,xmax=occupied.max(axis=0)
        active=active[ymin:ymax+1,xmin:xmax+1]
        # Shape must be one connected observed object; preserve orientation.
        if ndi.label(active=='1')[1]!=1:return None,"disconnected mask"
        mask,shape_id=normalized_mask_id([''.join(row) for row in active])
        shapes.append({"slot":index,"mask":mask,"shape_id":shape_id,"orientation":"observed_in_explicitly_normalized_screen","width":active.shape[1],"height":active.shape[0],"cell_count":int(np.sum(active=='1')),"rect_normalized":r.normalized(a.shape[1],a.shape[0]),"status":"pending"})
    info.update({"pitch":round(pitch,3),"shadow":round(shadow,3),"fit_error":round(err,4)})
    return shapes,info

def analyze(path,clockwise=0):
    a=grayscale(path,clockwise)
    board,quality=detect_board(a)
    report={"schema_version":1,"source":"unverified_static_image","rotation_clockwise":clockwise,"normalized_image_size":[a.shape[1],a.shape[0]],"decision":"abstain"}
    if board is None:return report|{"reason":quality}
    occupancy,board_info=board_occupancy(a,board)
    tray,tray_info=detect_tray(a,board)
    report.update(board_rect_normalized=board.normalized(a.shape[1],a.shape[0]),grid_quality=quality,board_mask=occupancy,board_info=board_info,tray=tray,tray_info=tray_info)
    if occupancy is not None and '?' not in occupancy and tray is not None:report["decision"]="candidate_observation"
    # This decision is NEVER a verified state, live authorization, or registry approval.
    return report
if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("image");p.add_argument("--rotate-clockwise",type=int,default=0,choices=(0,90,180,270))
    args=p.parse_args();print(json.dumps(analyze(args.image,args.rotate_clockwise),indent=2))
