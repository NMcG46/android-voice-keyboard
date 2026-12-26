"""The words that are never offered, read from CleanWords.kt so there is one list. How common words are, from wordfreq."""
import os,re,gzip,msgpack
K=open(os.path.join(os.path.dirname(os.path.abspath(__file__)),'../../keyboard/src/main/java/helium314/keyboard/latin/suggestions/CleanWords.kt'),encoding='utf8').read()
def words(name):
    part=K[re.search(r'val '+name+r'\b[^=]*=',K).end():]
    return ''.join(re.match(r'[\s(]*((?:"[^"]*"[\s+]*)+)',part)[1].split('"')[1::2]).split()
LIST,ROOTS,FINE=set(words('LIST')),words('ROOTS'),set(words('FINE'))
def isbad(w):
    n=w.lower().removesuffix("'s")
    if n in FINE: return False
    return n in LIST or any(r in n for r in ROOTS) or len(n)>4 and n.endswith('s') and n[:-1] in LIST
WF={}
for cb,ws in enumerate(msgpack.load(gzip.open(os.environ['WORDS']+'/wf/wordfreq/data/large_en.msgpack.gz'))[1:]):
    for w in ws: WF[w]=cb
