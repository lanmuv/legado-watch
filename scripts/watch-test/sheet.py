# 纯标准库拼图：sheet.py out.png a.png b.png ...
import sys,zlib,struct
def rd(p):
    d=open(p,'rb').read(); i=8; z=b''
    while i<len(d):
        n,=struct.unpack('>I',d[i:i+4]); t=d[i+4:i+8]; c=d[i+8:i+8+n]; i+=12+n
        if t==b'IHDR': w,h,b,ct=struct.unpack('>IIBB',c[:10])
        elif t==b'IDAT': z+=c
    bpp={2:3,6:4}[ct]; r=zlib.decompress(z); st=w*bpp; prev=bytearray(st); rows=[]
    for y in range(h):
        f=r[y*(st+1)]; l=bytearray(r[y*(st+1)+1:(y+1)*(st+1)])
        if f==1:
            for x in range(bpp,st): l[x]=(l[x]+l[x-bpp])&255
        elif f==2:
            for x in range(st): l[x]=(l[x]+prev[x])&255
        elif f==3:
            for x in range(st): l[x]=(l[x]+(((l[x-bpp] if x>=bpp else 0)+prev[x])>>1))&255
        elif f==4:
            for x in range(st):
                a=l[x-bpp] if x>=bpp else 0; b=prev[x]; c=prev[x-bpp] if x>=bpp else 0
                q=a+b-c; pa,pb,pc=abs(q-a),abs(q-b),abs(q-c)
                l[x]=(l[x]+(a if pa<=pb and pa<=pc else b if pb<=pc else c))&255
        prev=l; o=bytearray(w*3)
        for k in range(3): o[k::3]=l[k::bpp]
        rows.append(o)
    return w,h,rows
out,*ps=sys.argv[1:]; im=[rd(p) for p in ps]; W,H=im[0][:2]; cols=min(4,len(im)); g=6
res=[]
for r in range(0,len(im),cols):
    chunk=im[r:r+cols]
    for y in range(H):
        l=b''.join(bytes(c[2][y])+b'\x60'*(3*g) for c in chunk); res.append(l+b'\x60'*((W+g)*3*(cols-len(chunk))))
    res+= [b'\x60'*((W+g)*3*cols)]*g
raw=b''.join(b'\0'+l for l in res)
ck=lambda t,d: struct.pack('>I',len(d))+t+d+struct.pack('>I',zlib.crc32(t+d))
open(out,'wb').write(b'\x89PNG\r\n\x1a\n'+ck(b'IHDR',struct.pack('>IIBBBBB',(W+g)*cols,len(res),8,2,0,0,0))+ck(b'IDAT',zlib.compress(raw,3))+ck(b'IEND',b''))
