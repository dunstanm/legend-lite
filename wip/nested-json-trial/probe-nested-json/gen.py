# nested JSON through model-to-model: the nine plain cases and the harder ones, for legend-engine (j.pure, args) and lite (ZzNest2Test.java)
import json, os
out=os.path.dirname(os.path.abspath(__file__))
MODEL='''Class demo::Person { who: String[1]; }
Class demo::Firm { code: String[1]; name: String[1]; staff: demo::Person[*]; }
Class demo::Src { k: String[1]; firms: demo::Firm[*]; main: demo::Firm[0..1]; }
Class demo::TPerson { who: String[1]; }
Class demo::TFirm { name: String[1]; headcount: Integer[0..1]; staff: demo::TPerson[*]; }
Class demo::Tgt { k: String[1]; n: Integer[0..1]; mainName: String[0..1]; names: String[*]; firms: demo::TFirm[*]; main: demo::TFirm[0..1]; }
Class demo::TopFirm { name: String[1]; }
Class demo::Top { k: String[1]; firms: demo::TopFirm[*]; }
'''
TF='demo::TFirm: Pure { ~src demo::Firm name: $src.name }'
D1=[{"k":"a","main":{"code":"c0","name":"M","staff":[{"who":"w0"}]},"firms":[{"code":"c1","name":"F","staff":[{"who":"w1"},{"who":"w2"}]},{"code":"c2","name":"G","staff":[]}]},{"k":"b","firms":[]}]
D2=[{"k":"a","main":None,"firms":[{"code":"c1","name":"F","staff":[]}]},{"k":"b","firms":[]},{"k":"c","firms":[{"code":"c1","name":"F","staff":[]}]},{"k":"c","firms":[{"code":"c1","name":"F","staff":[]}]}]
D3=[{"k":"a","firms":[{"code":"c1","name":"F","staff":[]},{"code":"c1","name":"F","staff":[]}]},{"k":"b"}]
cases=[ # name, tree, root set, other sets, data
 ('one','k, main{name}','k: $src.k, main: $src.main',[TF],D1),
 ('many','k, firms{name}','k: $src.k, firms: $src.firms',[TF],D1),
 ('deep','k, firms{name, staff{who}}','k: $src.k, firms: $src.firms',['demo::TFirm: Pure { ~src demo::Firm name: $src.name, staff: $src.staff }','demo::TPerson: Pure { ~src demo::Person who: $src.who }'],D1),
 ('calc','k, firms{name}','k: $src.k, firms: $src.firms',["demo::TFirm: Pure { ~src demo::Firm name: $src.code + '-' + $src.name }"],D1),
 ('kept','k, firms{name}',"k: $src.k, firms: $src.firms->filter(f|$f.name != 'G')",[TF],D1),
 ('childFilter','k, firms{name}','k: $src.k, firms: $src.firms',["demo::TFirm: Pure { ~src demo::Firm ~filter $src.name != 'G' name: $src.name }"],D1),
 ('rootFilter','k, firms{name}',"~filter $src.main.name == 'M' k: $src.k, firms: $src.firms",[TF],D1),
 ('count','k, n, firms{name, headcount}','k: $src.k, n: $src.firms->size(), firms: $src.firms',['demo::TFirm: Pure { ~src demo::Firm name: $src.name, headcount: $src.staff->size() }'],D1),
 ('flat','k, mainName, names','k: $src.k, mainName: $src.main.name, names: $src.firms.name',[],D1),
 # the harder ones
 ('nullOne','k, main{name}','k: $src.k, main: $src.main',[TF],D2),
 ('sameRecords','k, firms{name}','k: $src.k, firms: $src.firms',[TF],D2),
 ('sameElements','k, firms{name}','k: $src.k, firms: $src.firms',[TF],D3),
 ('absentList','k, n, names','k: $src.k, n: $src.firms->size(), names: $src.firms.name',[],D3),
 ('firstOf','k, main{name}','k: $src.k, main: $src.firms->first()',[TF],D1),
 ('mainStaff','k, names','k: $src.k, names: $src.main.staff.who',[],D1),
 ('deepNames','k, names','k: $src.k, names: $src.firms.staff.who',[],D1),
 ('existsIn','k',"~filter $src.firms->exists(f|$f.name == 'G') k: $src.k",[],D1),
 ('deepExists','k',"~filter $src.firms.staff->exists(p|$p.who == 'w2') k: $src.k",[],D1),
 ('emptyMain','k',"~filter $src.main->isEmpty() k: $src.k",[],D1),
 ('sorted','k, names',"k: $src.k, names: $src.firms->sortBy(f|$f.name)->reverse().name",[],D1),
 ('joined','k, mainName',"k: $src.k, mainName: $src.firms.name->joinStrings('+')",[],D1),
]
def mapping(n,root,sets): return 'Mapping demo::M_%s ( demo::Tgt: Pure { ~src demo::Src %s }\n %s )\n'%(n,root,'\n '.join(sets))
def url(dd): return "data:application/json,"+json.dumps(dd,separators=(',',':'))
MAPPINGS=''.join(mapping(n,r,s) for n,_,r,s,_ in cases)
# a chain of two mappings: Top over Tgt over the JSON
MAPPINGS+='Mapping demo::M_chainLow ( demo::Tgt: Pure { ~src demo::Src k: $src.k, firms: $src.firms }\n %s )\n'%TF
MAPPINGS+="Mapping demo::M_chain ( include demo::M_chainLow demo::Top: Pure { ~src demo::Tgt k: $src.k + '!', firms: $src.firms }\n demo::TopFirm: Pure { ~src demo::TFirm name: $src.name + '?' } )\n"
def runtime(n,dd,conn): return "Runtime demo::R_%s { mappings: [ demo::M_%s ]; connections: [ %sModelStore: [ json: #{ JsonModelConnection { class: demo::Src; url: '%s'; } }# ] ]; }\n"%(n,n,conn,url(dd))
qs=[(n,'demo::Tgt.all()->graphFetch(#{demo::Tgt{%s}}#)->serialize(#{demo::Tgt{%s}}#)'%(t,t)) for n,t,_,_,_ in cases]
qs.append(('chain','demo::Top.all()->graphFetch(#{demo::Top{k, firms{name}}}#)->serialize(#{demo::Top{k, firms{name}}}#)'))
datas={n:dd for n,_,_,_,dd in cases}; datas['chain']=D1
def build(conn):
    return ''.join(runtime(n,datas[n],conn) for n,_ in qs).replace("mappings: [ demo::M_chain ]; connections: [ %sModelStore: [ "%conn, "mappings: [ demo::M_chain ]; connections: [ %sModelStore: [ chain: #{ ModelChainConnection { mappings: [ demo::M_chainLow ]; } }#, "%conn)
svc=''; args=[]
for n,q in qs:
    svc+='''Service demo::S_%s
{
  pattern: '/demo/%s';
  documentation: 'x';
  execution: Single { query: |%s; mapping: demo::M_%s; runtime: demo::R_%s; }
  testSuites: [ s_%s: { tests: [ t: { serializationFormat: PURE; asserts: [ a: EqualToJson #{ expected: ExternalFormat #{ contentType: 'application/json'; data: '[]'; }#; }# ] } ] } ]
}
'''%(n,n.lower(),q,n,n,n)
    args.append('--testable=demo::S_'+n)
open(out+'/j.pure','w').write('###Pure\n'+MODEL+'###Mapping\n'+MAPPINGS+'###Relational\nDatabase store::TestDb ()\n###Runtime\n'+build('')+'###Service\n'+svc)
open(out+'/args','w').write(' '.join(args))
open(out+'/lite.pure','w').write('###Pure\n'+MODEL+'###Mapping\n'+MAPPINGS+'###Runtime\n'+build('store::TestDb: [ env: store::TestConnection ], '))
open(out+'/queries','w').write(''.join('%s\t%s\n'%(n,q) for n,q in qs))
