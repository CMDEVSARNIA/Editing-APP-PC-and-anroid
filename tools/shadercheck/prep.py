import re, json, subprocess, math, base64
import os
R=os.path.join(os.path.dirname(os.path.abspath(__file__)),'../../app/src/main/java/com/editforge/android/')
src=open(R+'Effects.kt').read()+open(R+'Moving.kt').read()
head=re.search(r'const val HEAD = """(.*?)"""', src, re.S).group(1)
vert=re.search(r'const val VERTEX = """(.*?)"""', src, re.S).group(1)
sh={}
for name in ['COPY','CROP','GRADE','TRANSITION','RGB_SPLIT','BLUR']:
    sh[name]=head+re.search(r'const val %s = HEAD \+ """(.*?)"""'%name, src, re.S).group(1)
W,H=320,180
def ff(vf, t=0.0, inp='in.png', fmt='rgb24'):
    cmd=['ffmpeg','-loglevel','error','-loop','1','-i',inp,'-vf',f'format=yuv444p,setpts=PTS-STARTPTS+{t}/TB,{vf},format={fmt}','-frames:v','1','-f','rawvideo','-pix_fmt',fmt,'-']
    return base64.b64encode(subprocess.run(cmd,capture_output=True,check=True).stdout).decode()
subprocess.run(['ffmpeg','-loglevel','error','-y','-f','lavfi','-i',f'testsrc2=s={W}x{H}:d=1','-vf','gblur=sigma=2','-frames:v','1','in.png'],check=True)
subprocess.run(['ffmpeg','-loglevel','error','-y','-f','lavfi','-i',f'color=c=0x808080:s={W}x{H}:d=1','-frames:v','1','grey.png'],check=True)
a=0.5
def mod(x,y): return x-y*math.floor(x/y)
step=25.5/219
cases=[]
# Shake
t=0.4; m=1-0.12*a
cases.append(dict(name='shake', shader='CROP', ref=ff(f"crop=w=iw*{m}:h=ih*{m}:x='(iw-ow)/2*(1+sin(t*31)*sin(t*7.3))':y='(ih-oh)/2*(1+cos(t*27)*sin(t*5.1))',scale={W}:{H}", t),
  u={'uWin':[(1-m)/2*(1+math.sin(t*31)*math.sin(t*7.3)),(1-m)/2*(1+math.cos(t*27)*math.sin(t*5.1)),m,m]}))
# Zoom pulse (as Windows now feeds zoompan: time 0, clock added in the formula)
t=0.12; z=1+0.3*a*max(0,1-mod(t,0.75)/0.45)**2; s=1/z
cases.append(dict(name='zoom', shader='CROP', ref=ff(f"setpts=PTS-STARTPTS,settb=1/30,zoompan=z='1+{0.3*a}*pow(max(0,1-mod(in_time+{t},0.75)/0.45),2)':x='iw/2-iw/zoom/2':y='ih/2-ih/zoom/2':d=1:s={W}x{H}:fps=30"),
  u={'uWin':[(1-s)/2,(1-s)/2,s,s]}))
# Flash at 0.05 s into a beat
t=2.04
cases.append(dict(name='flash', shader='GRADE', ref=ff(f"hue=b='{9*a}*pow(max(0,1-mod(t,1)/0.3),2)'", t), u={'uAdd':9*a*max(0,1-mod(t,1)/0.3)**2*step}))
# Old film without its grain (grain is random: checked by spread below)
t=0.32; sep=[.393,.769,.189,.349,.686,.168,.272,.534,.131]; idm=[1,0,0,0,1,0,0,0,1]; mm=[i+(x-i)*a for x,i in zip(sep,idm)]
cases.append(dict(name='old film', shader='GRADE', ref=ff("colorchannelmixer="+":".join([f"{mm[0]}:{mm[1]}:{mm[2]}:0",f"{mm[3]}:{mm[4]}:{mm[5]}:0",f"{mm[6]}:{mm[7]}:{mm[8]}"])+f",hue=b='{1.2*a}*sin(t*43)*sin(t*17)'", t),
  u={'uR':mm[0:3],'uG':mm[3:6],'uB':mm[6:9],'uAdd':1.2*a*math.sin(t*43)*math.sin(t*17)*step}))
# Glitch saturation, VHS saturation + scanlines
cases.append(dict(name='glitch saturation', shader='GRADE', ref=ff("hue=s=2.2"), u={'uSat':2.2}))
period=max(2,H//180)
cases.append(dict(name='vhs saturation + lines', shader='GRADE', ref=ff(f"hue=s={1-0.35*a},drawgrid=w=iw:h={period}:t=1:c=black@{0.3*a}"), u={'uSat':1-0.35*a,'uPeriod':period,'uDark':0.3*a}, skipcol0=True))
# Colour tearing (VHS amount): rgbashift with smeared edges
d=round(W*0.006*a)+1
cases.append(dict(name='vhs colour bleed', shader='RGB_SPLIT', ref=ff(f"rgbashift=rh=-{d}:bh={d}:edge=smear"), u={'uShift':d/W}))
# VHS softness: gblur vs two one-pixel-step passes
sig=0.3+0.0015*1080*a
cases.append(dict(name='vhs softness', shader='BLUR2', ref=ff(f"gblur=sigma={sig}"), u={'uSigma':sig}))
# Grain spread on flat grey (strength 20): FFmpeg's standard deviation vs the shader's
cases.append(dict(name='noise spread', shader='GRADE', input='grey', ref=ff("noise=c0s=20:c0f=t+u", inp='grey.png'), u={'uNoise':20/2/219,'uSeed':3.0}, spread=True))
json.dump(dict(vert=vert, shaders=sh, W=W, H=H, input=base64.b64encode(open('in.png','rb').read()).decode(),
   grey=base64.b64encode(open('grey.png','rb').read()).decode(), cases=cases), open('cases.json','w'))
print(len(cases),'cases')
