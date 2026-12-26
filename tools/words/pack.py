"""Writes the main dictionary (format 202) and the next word file into the keyboard. Step 2, see README.md"""
from build import *
from build import S
OUT=os.path.join(os.path.dirname(os.path.abspath(__file__)),'../../keyboard/src/main/assets/')
BAN={('kill',x) for x in 'yourself myself himself herself themselves them him her me you us it your my'.split()}|{('blow',x) for x in('me','job','jobs','your','him','you')}|{('hand','job'),('hand','jobs'),('hang','yourself'),('hang','myself'),('hurt','yourself'),('hurt','myself'),('eat','me'),('shut','up'),('shut','the'),('hate','you'),('go','down'),('end','it'),('hit','her'),('turn','me'),('turned','me'),('want','die'),('to','die'),('want','inside'),('my','ass'),('on','drugs')}
ok=lambda l:not isbad(l) and (l not in form or not isname(l))
best={}
for w,(f,fl) in W.items():
    l=w.lower()
    if fl!='000' or f==0: continue
    if l not in best or (W[w][0]+(5 if w==form.get(l) else 0))>(W[best[l]][0]+(5 if best[l]==form.get(l) else 0)): best[l]=w
KEEPB=int(os.environ.get('NB','330000'))
# ---- bigrams ----
ctx=defaultdict(list)
for (a,b),n in B.items():
    if a=='<s>' or n<5*scale or a not in best or b not in best or not ok(b) or isbad(a) or (a,b) in BAN: continue
    ctx[a].append((n,b))
cand=[]
for a,l in ctx.items():
    l.sort(reverse=True);tot=U[a]
    for r,(n,b) in enumerate(l[:80]):
        fb=f_of(n/(tot+20*scale)); fu=W[best[b]][0]
        if fb>fu: cand.append((n*(math.log2(1+ (fb-fu))) ,a,b,fb))
cand.sort(reverse=True);cand=cand[:KEEPB]
big=defaultdict(dict)
for _,a,b,fb in cand: big[best[a]][best[b]]=fb
for w,l in oldb.items():
    if w not in W or W[w][0]<30 or w in big or w.lower() in ctx and w.lower() in best and best[w.lower()] in big: continue
    for b,e in l:
        if b in W and W[b][0]>=40 and W[b][1]=='000' and not isbad(b) and ok(b.lower()): big[w][b]=min(e,250)
nb=sum(map(len,big.values()));print('bigrams',nb,'contexts',len(big))
# ---- trie ----
class Nd: __slots__=('c','kids','w','pos','size','cp')
for w in [w for w in W if len(w)>48 or not w]: del W[w]
ws=sorted(W)
def mk(lst,d):
    out=[];i=0
    while i<len(lst):
        j=i
        while j<len(lst) and lst[j][d]==lst[i][d]: j+=1
        grp=lst[i:j];a,b=grp[0],grp[-1];k=d+1
        while k<len(a) and k<len(b) and a[k]==b[k]: k+=1
        n=Nd();n.c=a[d:k];n.w=a if len(a)==k else None
        rest=grp[1:] if n.w else grp
        n.kids=mk(rest,k) if rest else None
        out.append(n);i=j
    return out
root=mk(ws,0)
def enc(s): 
    o=b''
    for ch in s:
        x=ord(ch); o+=bytes([x]) if 0x20<=x<=0xFF else x.to_bytes(3,'big')
    return o
arrays=[];node={}
def collect(arr):
    st=[arr]
    while st:
        a=st.pop();arrays.append(a)
        for n in a:
            if n.w: node[n.w]=n
        st.extend(n.kids for n in reversed(a) if n.kids)
collect(root)
SH={}
for w,l in olds.items():
    if w not in W: continue
    b=b''
    l=[(t,p) for t,p in l if not any(isbad(x) for x in t.split())]
    for i,(t,p) in enumerate(l): b+=bytes([(0x80 if i<len(l)-1 else 0)|(p&15)])+enc(t)+b'\x1f'
    if l: SH[w]=(len(b)+2).to_bytes(2,'big')+b
apos={};KS={};BS={}
def asz(d): return 1 if d<256 else 2 if d<65536 else 3
for a in arrays: 
    for n in a: n.pos=0
for it in range(40):
    p=0;ch=False
    for a in arrays:
        if apos.get(id(a))!=p: ch=True;apos[id(a)]=p
        p+=1 if len(a)<128 else 2
        for n in a:
            if n.pos!=p: n.pos=p;ch=True
            q=p+1+len(enc(n.c))+(1 if len(n.c)>1 else 0)+(1 if n.w else 0)
            if n.kids:
                KS[id(n)]=3 if it<1 else max(KS[id(n)] if it>1 else 1,asz(max(0,apos.get(id(n.kids),0)-q)));q+=KS[id(n)]
            if n.w:
                q+=len(SH.get(n.w,b''))
                for t in big.get(n.w,()):
                    o=q+1;K=(n.w,t);BS[K]=3 if it<1 else max(BS[K] if it>1 else 1,asz(abs(node[t].pos-o)));q=o+BS[K]
            p=q
    if not ch: break
print('passes',it+1,'converged',not ch)
buf=bytearray()
for a in arrays:
    assert len(buf)==apos[id(a)]
    buf+=bytes([len(a)]) if len(a)<128 else bytes([0x80|len(a)>>8,len(a)&255])
    for n in a:
        assert len(buf)==n.pos
        f,fl=W[n.w] if n.w else (0,'000')
        flags=(0x20 if len(n.c)>1 else 0)|(0x10 if n.w else 0)
        bs=sorted(big.get(n.w,{}).items(),key=lambda x:-x[1]) if n.w else []
        if n.w:
            if n.w in SH: flags|=8
            if bs: flags|=4
            if fl[1]=='1': flags|=2
            if fl[2]=='1': flags|=1
        body=enc(n.c)+(b'\x1f' if len(n.c)>1 else b'')+(bytes([f]) if n.w else b'')
        at=n.pos+1+len(body);k=b''
        if n.kids:
            d=apos[id(n.kids)]-at;s=KS[id(n)];assert d>0;flags|=s<<6;k=d.to_bytes(s,'big')
        o=bytes([flags])+body+k+(SH.get(n.w,b'') if n.w else b'')
        buf+=o
        for i,(t,fb) in enumerate(bs):
            uf=W[t][0];step=(255-uf)/16.5
            e=max(0,min(15,int((fb-uf)/step-1+.5)))
            org=len(buf)+1;d=node[t].pos-org;s=BS[n.w,t]
            buf+=bytes([(0x80 if i<len(bs)-1 else 0)|(0x40 if d<0 else 0)|s<<4|e])+abs(d).to_bytes(s,'big')
at={'date':'1798243200','dictionary':'main:en_us','description':'English (US)','locale':'en_US','version':'55'}
h=b''.join(k.encode()+b'\x1f'+v.encode()+b'\x1f' for k,v in at.items())
open(OUT+'dicts/main_en-US.dict','wb').write(bytes.fromhex('9bc13afe00ca0000')+(12+len(h)).to_bytes(4,'big')+h+buf)
print('dict',len(buf)+12+len(h))
# ---- next words: sentence starts and what follows two words ----
MAXC=int(os.environ.get('NC','40000'))
tc=defaultdict(list)
for (a,b,c),n in T.items():
    if n>=4*scale and c in best and b in best and (a in best or a=='<s>') and ok(c) and not isbad(b) and not isbad(a) and (b,c) not in BAN: tc[a,b].append((n,c))
start=[(n,b) for (a,b),n in S[1].items() if a=='<s>' and b in best and ok(b)]
start=sorted(start,reverse=True)[:24]
print('starts',start)
items=[]
for (a,b),l in tc.items():
    l.sort(reverse=True);l=l[:4]
    tot=sum(n for n,_ in l);
    # worth its place only where it says something else than the word before alone
    bl=[c for _,c in sorted(ctx.get(b,[]),reverse=True)[:3]]
    gain=sum(n for n,c in l[:3])-sum(T.get((a,b,c),0) for c in bl)
    items.append((gain+.02*tot,a,b,l))
items.sort(key=lambda x:-x[0]);items=items[:MAXC]
voc=['<s>'];vid={'<s>':0}
def v(l):
    if l not in vid: vid[l]=len(voc);voc.append(l)
    return vid[l]
rec=[]
for g,a,b,l in items:
    d=B.get((a,b),0) or 1
    rec.append((v(a),v(b),[(v(c),f_of(n/(d+3*scale))) for n,c in l]))
ns=sum(n for (a,b),n in S[1].items() if a=='<s>')
srec=[(v(b),f_of(n/ns)) for n,b in start]
assert len(voc)<65536
rec.sort()
o=bytearray(b'NXW1')
text='\n'.join('' if w=='<s>' else best[w] for w in voc).encode()
o+=struct.pack('<IIII',len(voc),len(text),len(rec),len(srec))
o+=text
while len(o)%4:o+=b'\0'
for a,b,_ in rec:o+=struct.pack('<I',a<<16|b)
for i in range(4):
    for _,_,l in rec:o+=struct.pack('<H',l[i][0] if i<len(l) else 0)
for i in range(4):
    for _,_,l in rec:o+=bytes([l[i][1] if i<len(l) else 0])
while len(o)%4:o+=b'\0'
for w,f in srec:o+=struct.pack('<HH',w,f)
open(OUT+'words/next_en.bin','wb').write(o)
import zlib;print('next',len(rec),len(voc),len(o),'zipped',len(zlib.compress(bytes(o),9)),'dict zipped',len(zlib.compress(bytes(buf),9)))
