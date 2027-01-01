import struct as s,sys,pathlib
U=lambda b,o,n:int.from_bytes(b[o:o+n],'little')
class Meta:
 def __init__(self,p):
  self.b=b=pathlib.Path(p).read_bytes()
  pe=U(b,60,4); coff=pe+4; opt=coff+20; n=U(b,coff+2,2); off=opt+U(b,coff+16,2)
  self.secs=[(U(b,x+12,4),max(U(b,x+8,4),U(b,x+16,4)),U(b,x+20,4)) for x in range(off,off+n*40,40)]
  cli=self.rva(U(b,opt+(112 if U(b,opt,2)==0x20b else 96)+14*8,4)); md=self.rva(U(b,cli+8,4))
  o=md+16+U(b,md+12,4); ns=U(b,o+2,2);o+=4; streams={}
  for _ in range(ns):
   a,z=s.unpack_from('<II',b,o);end=b.index(0,o+8); name=b[o+8:end].decode();streams[name]=b[md+a:md+a+z];o=(end+4)&~3
  self.st=streams['#Strings']; self.blob=streams['#Blob']; self.guid=streams['#GUID'];t=streams.get('#~',streams.get('#-')); h=t[6]
  sizes={ 's':4 if h&1 else 2,'g':4 if h&2 else 2,'b':4 if h&4 else 2,'u2':2,'u4':4}
  valid=U(t,8,8);o=24; counts={}
  for i in range(64):
   if valid>>i&1:counts[i]=U(t,o,4);o+=4
  self.counts=counts
  coded={'TDOR':(2,[2,1,27]),'RS':(2,[0,26,35,1]),'MRP':(3,[2,1,26,6,27]),'HC':(2,[4,8,23]),'HCA':(5,[6,4,1,2,8,9,10,0,14,23,20,17,26,27,32,35,38,39,40,42,44,43]),'CAT':(3,[None,None,6,10]),'HFM':(1,[4,8]),'HDS':(2,[2,6,32]),'HS':(1,[20,23]),'MDOR':(1,[6,10]),'MF':(1,[4,6]),'IMP':(2,[38,35,39]),'TOM':(1,[2,6])}
  self.coded=coded
  schemas={0:'u2 s g g g',1:'RS s s',2:'u4 s s TDOR 4 6',3:'4',4:'u2 s b',5:'6',6:'u4 u2 u2 s b 8',7:'8',8:'u2 u2 s',9:'2 TDOR',10:'MRP s b',11:'u2 HC b',12:'HCA CAT b',13:'HFM b',14:'u2 HDS b',15:'u2 u4 2',16:'u4 4',17:'b',18:'2 20',19:'20',20:'u2 s TDOR',21:'2 23',22:'23',23:'u2 s b',24:'u2 6 HS',25:'2 MDOR MDOR',26:'s',27:'b',28:'u2 MF s 26',29:'u4 4',30:'u4 u4',31:'u4',32:'u4 u2 u2 u2 u2 u4 b s s',33:'u4',34:'u4 u4 u4',35:'u2 u2 u2 u2 u4 b s s b',36:'u4 35',37:'u4 u4 u4 35',38:'u4 s b',39:'u4 u4 s s IMP',40:'u4 u4 s IMP',41:'2 2',42:'u2 u2 TOM s',43:'MDOR b',44:'42 TDOR'}
  for i in range(45):sizes[str(i)]=4 if counts.get(i,0)>=65536 else 2
  for k,(bits,ts) in coded.items():sizes[k]=4 if max([counts.get(i,0) for i in ts if i is not None],default=0)>=(1<<(16-bits)) else 2
  self.rows={}
  for i,n in counts.items():
   schema=schemas[i].split(); lens=[sizes[x] for x in schema];rs=[]
   for _ in range(n):
    r=[]
    for z in lens:r.append(U(t,o,z));o+=z
    rs.append(r)
   self.rows[i]=[None]+rs
  self.owner={}
  for i,r in enumerate(self.rows[2][1:],1):
   end=self.rows[2][i+1][5] if i+1<len(self.rows[2]) else len(self.rows[6])
   for m in range(r[5],end):self.owner[m]=i
 def rva(self,v):
  return next(p+v-a for a,n,p in self.secs if a<=v<a+n)
 def string(self,i):return self.st[i:self.st.index(0,i)].decode(errors='replace')
 def tn(self,t,i):
  if not i:return '?'
  r=self.rows[t][i]
  if t==27:return 'TypeSpec#'+str(i)
  return '.'.join(filter(None,[self.string(r[2]),self.string(r[1])]))
 def dec(self,k,v):
  bits,ts=self.coded[k];return ts[v&((1<<bits)-1)],v>>bits
 def token(self,v):
  t,i=v>>24,v&0xffffff
  try:
   r=self.rows[t][i]
   if t==6:return self.tn(2,self.owner[i])+'::'+self.string(r[3])
   if t==10:
    pt,pi=self.dec('MRP',r[0]);return (self.tn(pt,pi) if pt in [1,2,27] else str((pt,pi)))+'::'+self.string(r[1])
   if t==43:
    pt,pi=self.dec('MDOR',r[0]);return self.token(pt<<24|pi)
   if t in [1,2,27]:return self.tn(t,i)
  except Exception:pass
  return hex(v)
 def il(self,i):
  r=self.rows[6][i]
  if not r[0]:return
  b=self.b;o=self.rva(r[0])
  if b[o]&3==2:n=b[o]>>2;o+=1
  else:n=U(b,o+4,4);o+=(U(b,o,2)>>12)*4
  end=o+n
  # ECMA-335 operand sizes, decode genuine operand boundaries
  tok=set([0x27,0x28,0x29,0x6f,0x70,0x71,0x72,0x73,0x74,0x75,0x79,0x7b,0x7c,0x7d,0x7e,0x7f,0x80,0x81,0x8c,0x8d,0x8f,0xa3,0xa4,0xa5,0xc2,0xc6,0xd0,0xfe06,0xfe07,0xfe15,0xfe16,0xfe1c])
  one=set(range(0x0e,0x14))|{0x1f,0xde,0xfe12,0xfe19}|set(range(0x2b,0x38))
  four=set(range(0x38,0x45))|{0x20,0x22,0xdd}
  start=o
  while o<end:
   at=o-start; op=b[o];o+=1
   if op==0xfe:op=op*256+b[o];o+=1
   if op in tok:
    v=U(b,o,4);o+=4;yield at,op,self.token(v)
   elif op==0x45:o+=4+4*U(b,o,4)
   elif op in one:o+=1
   elif op in four:o+=4
   elif op in [0x21,0x23]:o+=8
   elif 0xfe09<=op<=0xfe0e:o+=2
if __name__=='__main__':
 m=Meta(sys.argv[1])
 import re
 pattern=re.compile(sys.argv[2] if len(sys.argv)>2 else '.',re.I)
 print('counts',m.counts)
 print('refs', [m.string(r[6]) for r in m.rows[35][1:]])
 for i,r in enumerate(m.rows[6][1:],1):
  name=m.token(0x06000000|i)
  if pattern.search(name):
   print(f'{i:04x} {name}')
   if len(sys.argv)>3:
    for at,op,ref in m.il(i) or []:
     if op in (0x28,0x6f,0x73,0xfe06,0xfe07): print(' ',hex(at),ref)
