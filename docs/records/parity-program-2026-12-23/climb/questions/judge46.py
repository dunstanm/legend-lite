import json,re,sys,collections
P='/tmp/claude-0/s/540416824707/scratchpad/m2m/'; L=sys.argv[1]; W=sys.argv[2:4]; want=json.load(open(P+'zz46.want'))
rd=lambda w:dict(l[2:].rstrip('\n').split(' = ',1) for l in open(P+'%s-%s.txt'%(L,w)) if l.startswith('P ') and ' = ' in l)
A={w:rd(w) for w in W}
def rows(a): return sorted('['+x+']' for x in re.split(r'\], \[',a[2:-2])) if a!='[]' else []
def j(q,a):
    if a.startswith('!!'):
        m=re.match(r'!! (\w+)',a).group(1); return 'refused' if m in('NotImplementedException','MappingResolutionException','ModelException','TypeInferenceException','SpecException') else 'ERR'
    g=rows(a); w=want[q]
    if g==w: return 'right'
    n=lambda l:sorted(re.sub(r', (null|0|)\]$',', ~]',x) for x in l)
    return 'none' if q.split('_')[-1] in ('join','sum','sumtw') and n(g)==n(w) else 'WRONG'
c=collections.defaultdict(list)
for q in want: c[tuple(j(q,A[w].get('D/'+q,'!! Missing')) for w in W)].append(q)
for k,v in sorted(c.items(),key=lambda x:-len(x[1])): print(len(v),k,' '.join(v if 'WRONG' in k[-1] or 'ERR' in k[-1] else v[:14]))
for q in sys.argv[4:]: print(q,'\n  want',want[q],*('\n  %s %s'%(w,A[w].get('D/'+q)[:400]) for w in W))
