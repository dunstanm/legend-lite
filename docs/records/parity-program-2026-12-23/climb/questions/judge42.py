import json,re,sys,collections
P='/tmp/claude-0/s/540416824707/scratchpad/m2m/'; L=sys.argv[1] if len(sys.argv)>1 else 'zz42'; want=json.load(open(P+'zz42.want')); show=sys.argv[2:] 
rd=lambda w:dict(l[2:].rstrip('\n').split(' = ',1) for l in open(P+'%s-%s.txt'%(L,w)) if l.startswith('P ') and ' = ' in l)
A={w:rd(w) for w in('main','rehearse')}
def judge(q,a):
    if a.startswith('!!'):
        m=re.match(r'!! (\w+)',a).group(1); return 'refused' if m in('NotImplementedException','MappingResolutionException','ModelException','TypeInferenceException','SpecException') else 'ERR '+m
    w=want[q]
    if w is None: return 'answered'
    if isinstance(w,str): return 'right' if a==w else 'WRONG'
    got=[json.loads(x) for x in re.split(r'\], \[(?=\{)',a[2:-2])] if a!='[]' else []
    if got==w: return 'right'
    s=lambda l:sorted(json.dumps(x,sort_keys=True) if not isinstance(x.get('firms'),list) else json.dumps({**x,'firms':sorted(json.dumps(y) for y in x['firms'])}) for x in l)
    return 'order' if s(got)==s(w) else 'WRONG'
c=collections.defaultdict(list)
for q in want: c[tuple(judge(q,A[w].get(q,'!! Missing')) for w in('main','rehearse'))].append(q)
for k,v in sorted(c.items(),key=lambda x:-len(x[1])): print(len(v),k,' '.join(v[:400 if k[1].startswith(('ERR','WRONG')) else 12]))
for q in show: print(q,'\n   want',want.get(q),'\n   main',A['main'][q][:300],'\n   now ',A['rehearse'][q][:400])
