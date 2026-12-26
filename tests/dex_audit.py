import zipfile, struct, sys, collections
def uleb(data, off):
    r=0; s=0
    while True:
        b=data[off]; off+=1; r|=(b&0x7f)<<s; s+=7
        if not b&0x80: return r,off
def parse_dex(data):
    # header: string_ids_size@56, string_ids_off@60, type_ids_size@64, type_ids_off@68, class_defs_size@96, class_defs_off@100
    sids,soff,tids,toff = struct.unpack_from('<IIII',data,56)
    cdef_size,cdef_off = struct.unpack_from('<II',data,96)
    strings=[]
    for i in range(sids):
        o=struct.unpack_from('<I',data,soff+4*i)[0]
        ln,p=uleb(data,o)
        strings.append(data[p:p+ln].decode('utf-8','replace'))
    types=[]
    for i in range(tids):
        di=struct.unpack_from('<I',data,toff+4*i)[0]
        types.append(strings[di])
    defined=set()
    for i in range(cdef_size):
        ci=struct.unpack_from('<I',data,cdef_off+32*i)[0]
        defined.add(types[ci])
    return set(types), defined
apk=sys.argv[1]
z=zipfile.ZipFile(apk)
alltypes=set(); defined=set(); perdex={}
for n in sorted(z.namelist()):
    if n.endswith('.dex'):
        t,d=parse_dex(z.read(n)); alltypes|=t; defined|=d; perdex[n]=d
missing=sorted(t for t in alltypes-defined if t.startswith('Lai/koog/'))
print('defined total',len(defined),'koog defined',len([d for d in defined if d.startswith('Lai/koog/')]))
print('MISSING koog referenced-not-defined:',len(missing))
for m in missing: print(' ',m)
for target in ['Lai/koog/utils/io/Coroutines_jvmKt;','Lai/koog/utils/io/Coroutines_androidKt;']:
    print(target, [n for n,d in perdex.items() if target in d])
print('--- missing non-framework ---')
fw=('Landroid/','Ljava/','Ljavax/','Lkotlin/','Lkotlinx/','Lorg/jetbrains/','Ldalvik/','Lsun/','Ljdk/')
mm=[t for t in sorted(alltypes-defined) if not t.startswith(fw) and not t.startswith('[')]
print(len(mm))
for m in mm[:80]: print(' ',m)
