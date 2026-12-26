"""Which words go in, and how often they are used. Read by pack.py"""
import sys,re,math,json,gzip,pickle,struct,os
D=os.environ['WORDS'].rstrip('/')+'/'
from collections import Counter,defaultdict
from bad import isbad,WF,LIST
SC=8.5
def f_of(p): return max(0,min(250,int(255+SC*math.log2(p)+.5))) if p>0 else 0
fs=[D+'soda.pkl']
S=[Counter() for _ in range(4)]
for f in fs:
    for a,b in zip(S,pickle.load(open(f,'rb'))): a.update(b)
print('soda tokens',sum(S[0].values()),fs)
tat,tm=pickle.load(open(D+'other.pkl','rb'))
scale=max(1,sum(S[0].values())/41e6)
wt,wm=3*scale,1*scale
def mix(i,m=1):
    R=Counter(S[i])
    for s,w in((tat,wt),(tm,wm)):
        for k,v in s[i].items():
            if v>=m: R[k]+=v*w
    return R
U=mix(0);C=mix(3);B=mix(1);T=mix(2,2)
# ---- cased forms ----
form={}
g=defaultdict(dict)
for w,n in C.items(): g[w.lower()][w]=n
for l,d in g.items():
    d={w:n for w,n in d.items() if not(len(w)>1 and w.isupper() and n<.6*sum(d.values()))} or d
    form[l]=max(d,key=d.get)
old={};oldb=defaultdict(list);olds=defaultdict(list)
for l in open(D+'old.txt'):
    p=l.rstrip('\n').split('\t')
    if p[0]=='W': old[p[1]]=(int(p[2]),p[3])
    elif p[0]=='B': oldb[p[1]].append((p[2],int(p[3])))
    else: olds[p[1]].append((p[2],int(p[3])))
low=defaultdict(list)
for w in old: low[w.lower()].append(w)
N=sum(v for k,v in U.items() if k!='<s>')
def P(l):
    w=10**(-WF[l]/100) if l in WF else 0
    c=U.get(l,0)/N
    return .5*w+.5*c if w else (.3*c if U.get(l,0)>=30*scale else 0)
DAYS=set("monday tuesday wednesday thursday friday saturday sunday january february march april june july august september october november december christmas thanksgiving easter halloween english spanish french american america i'm i i've i'll i'd god facebook google amazon youtube instagram netflix uber zoom".split())
def isname(l):
    f=form.get(l,l)
    return f[0].isupper() and l not in DAYS
# ---- unigrams ----
W={}
for l,ws in low.items():
    p=P(l)
    tot=sum(2**(old[w][0]/SC) for w in ws if old[w][0]>0) or 1
    for w in ws:
        f,fl=old[w]
        if fl[1]=='1' or f==0: W[w]=(f,fl); continue      # shortcuts and entries the dictionary hides
        if p: nf=f_of(p*2**(f/SC)/tot*(.2 if w[0].isupper() and w.endswith("'s") else 1)) # "Tom's" is not what "tom" begins
        else: nf=min(f,20)
        W[w]=(max(1,nf),fl)
new=[]
ADD="""lol omg tbh btw idk lmk ttyl brb jk np thx pls omw imo fyi nvm smh bday haha hahaha ahh aww ohh yea nah cuz hmm hmmm mmm yay yep yup nope whoa ugh oops meh woohoo congrats gonna gotta wanna kinda sorta lemme gimme dunno outta
selfie selfies emoji emojis meme memes smartphone smartphones app apps vlog podcast podcasts hashtag hashtags livestream livestreams livestreaming crypto blockchain millennials vibe vibes influencer influencers login screenshot screenshots wifi DIY VIP LLC COVID COVID-19 lockdown quarantine
Bitcoin Biden Uber Brexit Reddit Netflix iPhone iPhones iPad iPads MacBook Airbnb TikTok WhatsApp Instagram Snapchat YouTube ChatGPT Alexa Tesla Lyft DoorDash Venmo Zelle PayPal FaceTime AirPods Spotify Costco Walmart Starbucks Gmail Pinterest LinkedIn Roku Hulu Etsy Shopify Android Galaxy
gluten vegan keto probiotic probiotics turmeric collagen kombucha avocado smoothie smoothies latte lattes Pilates onboarding startup startups freelancing freelancer freelancers rebranding brainstorming
driveway fundraiser fundraisers handyman walkthrough makeover makeovers touchscreen dropdown inbox voicemail voicemails bestie besties hangout hangouts foodie foodies staycation glamping upcycle upcycled thrifting preorder preordered unboxing unfollow unfriend retweet retweets googled googling texted texting facetimed livestreamed downsize downsizing onsite offsite signup signups meetup meetups webinar webinars coworking crowdfunding""".split()
for fm in ADD:
    l=fm.lower()
    if fm in W and W[fm][0]>0 and W[fm][1]=='000' : continue
    if any(x in W and W[x][0]>0 for x in (l,fm)): continue
    p=P(l) or 2e-7
    new.append((l,fm)); W[fm]=(max(60,f_of(max(p,2e-7))),'000')
# a real word is never turned into another one ("nut" was corrected to "but"); only a missing apostrophe is put in
for w in list(olds):
    if W.get(w,(0,))[0]>0:
        olds[w]=[x for x in olds[w] if "'" in x[0]]
        if not olds[w]: del olds[w]
# only known as a name or abbreviation, but just as often a plain word
for w in 'Axe Eco Dev Del Lil Vax Sim'.split():
    if w in W and w.lower() not in W: W[w.lower()]=(min(W.pop(w)[0],90),'000')
for w in list(W):
    if isbad(w): W[w]=(0,W[w][1][:2]+'1')
for w in sorted(LIST):    # valid to type, never offered
    if w not in W and WF.get(w,999)<620: W[w]=(0,'001')
print('words',len(W),'new',len(new),'bad',sum(v[1][2]=='1' for v in W.values()))
