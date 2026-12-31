"""Build one contact sheet from actual frames and log the sequence-to-frame mapping."""
from pathlib import Path
import sys,csv
from PIL import Image,ImageDraw,ImageFont
d=Path(sys.argv[1])
rows=list(csv.DictReader((d/'links.csv').open()))
targets=[(100,'Target 1'),(200,'Target 6'),(280,'Target 10'),(400,'Reverse'),
         (500,'Door'),(530,'Pause'),(550,'Turn paused'),(585,'Resume'),
         (600,'Outline'),(610,'Opening'),(640,'Isolate'),(650,'Opening'),
         (700,'Model A'),(750,'Model B'),(830,'Model A'),(1090,'Reset')]
w,h=258,302
sheet=Image.new('RGB',(w*4,h*4),(21,29,36))
draw=ImageDraw.Draw(sheet)
font=ImageFont.load_default(size=14)
used=[]
for i,(tick,label) in enumerate(targets):
    item=next(row for row in rows if int(row['t'])==tick and row['first_frame'])
    num=item['first_frame']
    source=d/'keyframes'/(num+'.png')
    with Image.open(source) as im:
        im.thumbnail((w-8,w-8))
        x=i%4*w;y=i//4*h
        sheet.paste(im,(x+4,y+2))
        draw.text((x+9,y+254),label+'    #'+item['seq']+'    f'+num,font=font,fill='#eaf7ff')
        detail=f"{float(item['yaw'])%360:.1f} deg   {float(item['zoom']):.2f}x   phase {float(item['phase']):.2f}"
        draw.text((x+9,y+273),detail,font=font,fill='#83d8cd')
        used.append(item)
sheet.save(d/'keyframes/sequence.png')
with (d/'keyframes/sequence.csv').open('w',newline='',encoding='utf8') as f:
    w=csv.DictWriter(f,fieldnames=list(rows[0]))
    w.writeheader()
    w.writerows(used)
