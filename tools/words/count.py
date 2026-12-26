"""Counts words, pairs and triples in the conversations. Step 1, see README.md"""
import os,re,sys,json,csv,pickle
from collections import Counter
from multiprocessing import Pool
import pyarrow.parquet as pq
D=os.environ['WORDS'].rstrip('/')+'/'
W=re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*|[.!?]+|[,;:]|\S")
def toks(line):
    """sentences as lists of words; commas are dropped, anything else unknown breaks the sentence"""
    out=[];s=[]
    for t in W.findall(line.replace('’',"'")):
        if t[0].isalpha(): s.append(t)
        elif t[0] in ',;"\'()-': continue
        else:
            if s: out.append((s,True)); s=[]
    if s: out.append((s,True))
    return out
def count(lines):
    U=Counter();B=Counter();T=Counter();C=Counter()
    for l in lines:
        for s,_ in toks(l):
            for w in s[1:]: C[w]+=1
            l2=['<s>']+[w.lower() for w in s]
            U.update(l2);B.update(zip(l2,l2[1:]));T.update(zip(l2,l2[1:],l2[2:]))
    return U,B,T,C
def merge(rs):
    R=[Counter() for _ in range(4)]
    for r in rs:
        for a,b in zip(R,r): a.update(b)
    return R
def soda(g):
    t=pq.ParquetFile(D+'soda_train.parquet').read_row_group(g[0],columns=['dialogue'])['dialogue'].to_pylist()
    r=count(u for d in t[g[1]::4] for u in d)
    return tuple(Counter({k:v for k,v in c.items() if v>1}) for c in r)
def tm(f):
    return count(u['text'] for d in json.load(open(D+f)) for u in d['utterances'])
def other(k):
    if k=='tat': return count(l.split('\t',1)[1] for l in open(D+'tat_en.txt',encoding='utf8'))
    return tm(k)
if __name__=='__main__':
    pf=pq.ParquetFile(D+'soda_train.parquet');n=pf.num_row_groups;print(n,pf.metadata.num_rows)
    import glob,os
    with Pool(4) as p:
        o=p.map(other,['tat']+[os.path.basename(f) for f in glob.glob(D+'tm_*')],1)
        pickle.dump((o[0],merge(o[1:])),open(D+'other.pkl','wb'))
        import random;gs=[(g,0) for g in range(n)]
        s=p.map(soda,gs,1)
    pickle.dump(merge(s),open(D+'soda.pkl','wb'))
