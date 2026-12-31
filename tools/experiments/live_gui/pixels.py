"""OpenGL records are bottom-up BGRA read before swap. Work with row order matching the screenshots."""
import zlib,struct,sys
from pathlib import Path
import numpy as np
def records(path):
    dec=zlib.decompressobj()
    cache=bytearray()
    with Path(path).open('rb') as stream:
        while raw:=stream.read(16384):
            cache.extend(dec.decompress(raw))
            off=0
            while len(cache)-off>=16:
                num,w,h=struct.unpack_from('>qii',cache,off)
                if not (0<w<=8192 and 0<h<=8192):raise ValueError((num,w,h))
                end=off+16+w*h*4
                if end>len(cache):break
                buf=cache[off+16:end]
                yield num,np.frombuffer(buf,np.uint8).reshape(h,w,4)[::-1,:,2::-1]
                off=end
            if off:del cache[:off]
    if cache or not dec.eof:raise ValueError("Incomplete pixel stream")
def roi(im,scale):
    h,w=im.shape[:2]
    x=w//2-(88-7)*scale
    y=h//2-(111-17)*scale
    if h==112*scale:
        # Compact strip starts at y=-93 GUI units. The first of two diagnostic rows is outside it.
        # Keep only pixels that were captured, including the second full diagnostic row.
        return im[:89*scale,x:x+90*scale]
    return im[y:y+90*scale,x:x+90*scale]
def header(im,scale):
    line=im[scale//2,np.arange(30)*3*scale+int(1.5*scale),0]
    bits=(line>190)
    if not bits[-1] or not ((line<30)|(line>227)).all():return -1,-1
    val=int(bits@(1<<np.arange(30)))
    return (val>>24)&31,val&0xffffff
if __name__=='__main__':
    from PIL import Image
    name=Path(sys.argv[1])
    want=set(map(int,sys.argv[2:]))
    for n,im in records(name/'pixels.zlib'):
        if n in want:
            Image.fromarray(im).save(name/('capture-%s.png'%n))
            print(n,im.shape,header(roi(im,3),3))
            want.remove(n)
            if not want:break
