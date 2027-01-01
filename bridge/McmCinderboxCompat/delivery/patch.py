"""Version-locked ECMA-335 bootstrap transform. No third-party bytes embedded."""
import hashlib,struct,uuid
from pathlib import Path
from metadata import Meta,U
EXPECTED="1d8ade222590fb4a643d243530742e01962e00d210435ea2a7fcf30e3430caf5"
MVID="6e336f71-0873-4ac2-bc50-f514b8629bda"
HELPER="McmCinderboxCompat"
def sha(b):return hashlib.sha256(b).hexdigest()
def align(v,n):return (v+n-1)//n*n
def put(b,o,x,n=4):b[o:o+n]=int(x).to_bytes(n,"little")
def p2(*x):return struct.pack("<"+"H"*len(x),*x)
def p4(*x):return struct.pack("<"+"I"*len(x),*x)
def patch(path):
    path=Path(path); b=bytearray(path.read_bytes())
    if sha(b)!=EXPECTED:raise ValueError("unqualified MCM DLL SHA-256")
    m=Meta(path)
    if str(uuid.UUID(bytes_le=m.guid[:16]))!=MVID:raise ValueError("MVID mismatch")
    if m.token(0x06000078)!="ModernConfigMenu.ModEntry::Entry":raise ValueError("entry mismatch")
    pe=U(b,60,4);opt=pe+24; optsize=U(b,pe+20,2)
    sect=opt+optsize; nsec=U(b,pe+6,2)
    cli=m.rva(U(b,opt+96+14*8,4)); md=m.rva(U(b,cli+8,4))
    if U(b,cli+16,4)&8:raise ValueError("strong-name-signed input")
    if U(b,opt+96+4*8,4):raise ValueError("Authenticode-signed input")
    hdrsize=U(b,opt+60,4); fa=U(b,opt+36,4); sa=U(b,opt+32,4)
    # New metadata and IL in the last section, with a readable executable mapping.
    # Existing relocation directory remains intact at its original RVA.
    last=sect+40*(nsec-1); lastva=U(b,last+12,4); lastraw=U(b,last+20,4)
    if lastraw+U(b,last+16,4)!=len(b):raise ValueError("unexpected PE overlay")
    append=align(len(b),4); bodyrva=lastva+append-lastraw
    # Preserve all original IL and relative branches; shift EH offsets uniformly.
    o=m.rva(m.rows[6][0x78][0]); flags=U(b,o,2)
    if flags>>12!=3 or not flags&8:raise ValueError("unexpected entry method format")
    codesize=U(b,o+4,4); code=bytes(b[o+12:o+12+codesize]); e=align(o+12+codesize,4)
    if b[e]!=1 or b[e+1]!=28:raise ValueError("unexpected entry exception table")
    eh=bytearray(b[e:e+28])
    # Append assembly/type/member reference without changing existing row IDs.
    tableh=md+16+U(b,md+12,4); num=U(b,tableh+2,2); cur=tableh+4
    streams={}
    for _ in range(num):
        a,z=struct.unpack_from("<II",b,cur);end=b.index(0,cur+8)
        name=bytes(b[cur+8:end]).decode()
        streams[name]=bytes(b[md+a:md+a+z]);cur=align(end+1,4)
    t=bytearray(streams["#~"]); strings=bytearray(streams["#Strings"]); blob=bytearray(streams["#Blob"])
    if t[6]&7:raise ValueError("unexpected heap index widths")
    def string(s):
        v=len(strings);strings.extend(s.encode()+b"\0");return v
    def bl(data):
        v=len(blob);assert len(data)<128;blob.extend(bytes([len(data)])+data);return v
    assname=string(HELPER); typename=string("Bootstrap"); namespace=string(HELPER); membername=string("Install")
    sig=bl(bytes([0,2,1,0x1c,0x1c])) # static void(object, object)
    if max(len(strings),len(blob))>=65536:raise ValueError("heap width growth")
    counts=m.counts
    # These are the row widths from original metadata structure, validated against the exact input.
    # Extract widths using ECMA schemas shared with the independent parser.
    sizes={ "s":2,"g":2,"b":2,"u2":2,"u4":4 }
    for i in range(45):sizes[str(i)]=4 if counts.get(i,0)>=65536 else 2
    for k,(bits,ts) in m.coded.items():
        sizes[k]=4 if max([counts.get(i,0) for i in ts if i is not None],default=0)>=(1<<(16-bits)) else 2
    schemas={0:'u2 s g g g',1:'RS s s',2:'u4 s s TDOR 4 6',3:'4',4:'u2 s b',5:'6',6:'u4 u2 u2 s b 8',7:'8',8:'u2 u2 s',9:'2 TDOR',10:'MRP s b',11:'u2 HC b',12:'HCA CAT b',13:'HFM b',14:'u2 HDS b',15:'u2 u4 2',16:'u4 4',17:'b',18:'2 20',19:'20',20:'u2 s TDOR',21:'2 23',22:'23',23:'u2 s b',24:'u2 6 HS',25:'2 MDOR MDOR',26:'s',27:'b',28:'u2 MF s 26',29:'u4 4',30:'u4 u4',31:'u4',32:'u4 u2 u2 u2 u2 u4 b s s',33:'u4',34:'u4 u4 u4',35:'u2 u2 u2 u2 u4 b s s b',36:'u4 35',37:'u4 u4 u4 35',38:'u4 s b',39:'u4 u4 s s IMP',40:'u4 u4 s IMP',41:'2 2',42:'u2 u2 TOM s',43:'MDOR b',44:'42 TDOR'}
    ar=counts[35]+1; tr=counts[1]+1; mr=counts[10]+1
    # Confirm coded widths do not cross a threshold.
    newcounts=dict(counts)
    for k in (1,10,35):newcounts[k]+=1
    for k,(bits,ts) in m.coded.items():
        if sizes[k]!=(4 if max([newcounts.get(i,0) for i in ts if i is not None],default=0)>=(1<<(16-bits)) else 2):raise ValueError("coded index width change")
    assert all(sizes[k]==2 for k in ("RS","MRP","1","10","35"))
    add={1:p2(ar<<2|2,typename,namespace),10:p2(tr<<3|1,membername,sig),35:p2(1,0,0,0)+p4(0)+p2(0,assname,0,0)}
    cur=24+4*len(counts); tbl=bytearray(t[:24])
    for k in counts:tbl+=p4(newcounts[k])
    for k,c in counts.items():
        width=sum(sizes[v] for v in schemas[k].split()); chunk=bytearray(t[cur:cur+width*c]);cur+=width*c
        if k==6:put(chunk,(0x78-1)*width,bodyrva)
        tbl+=chunk+add.get(k,b"")
    tbl+=t[cur:]
    streams["#~"]=bytes(tbl);streams["#Strings"]=bytes(strings);streams["#Blob"]=bytes(blob)
    prefix=b"\x02\x03\x28"+p4(0x0a000000|mr)
    delta=len(prefix); assert delta==7
    # Small EH clauses. Adjust original try, handler and filter starts (not lengths).
    for at in range(4,len(eh),12):
        fl=U(eh,at,2);put(eh,at+2,U(eh,at+2,2)+delta,2);put(eh,at+5,U(eh,at+5,2)+delta,2)
        if fl&1:put(eh,at+8,U(eh,at+8,4)+delta)
    body=bytearray(b[o:o+12]);put(body,4,codesize+delta);body+=prefix+code
    body+=b"\0"*(align(len(body),4)-len(body));body+=eh
    b+=b"\0"*(append-len(b))+body
    mdnew=align(len(b),4); b+=b"\0"*(mdnew-len(b))
    root=bytearray(b[md:tableh+4]); headsize=len(root)+sum(8+align(len(name)+1,4) for name in streams)
    cursor=align(headsize,4);payload=bytearray(b"\0"*(cursor-headsize))
    for name,data in streams.items():
        root+=p4(cursor,len(data));raw=name.encode()+b"\0";root+=raw+b"\0"*(align(len(raw),4)-len(raw))
        payload+=data;pad=align(len(data),4)-len(data);payload+=b"\0"*pad;cursor+=len(data)+pad
    metadata=root+payload;b+=metadata
    put(b,cli+8,lastva+mdnew-lastraw);put(b,cli+12,len(metadata))
    virt=len(b)-lastraw;raw=align(virt,fa);b+=b"\0"*(raw-virt)
    put(b,last+8,virt);put(b,last+16,raw)
    oldchars=U(b,last+36,4);put(b,last+36,(oldchars&~0x02000000)|0x60000020)
    put(b,opt+56,align(lastva+virt,sa));put(b,opt+64,0)
    put(b,opt+4,U(b,opt+4,4)+raw-U(m.b,last+16,4))
    return bytes(b)
if __name__=="__main__":
    import sys
    p=Path(sys.argv[1]);out=Path(sys.argv[2]);out.write_bytes(patch(p));print(sha(out.read_bytes()))
