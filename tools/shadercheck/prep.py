import re, json, subprocess, math, base64
import os
R=os.path.join(os.path.dirname(os.path.abspath(__file__)),'../../app/src/main/java/com/editforge/android/')
src=open(R+'Effects.kt').read()+open(R+'Moving.kt').read()+open(R+'MoreEffects.kt').read()+open(R+'Echo.kt').read()+open(R+'Person.kt').read()
head=re.search(r'const val HEAD = """(.*?)"""', src, re.S).group(1)
vert=re.search(r'const val VERTEX = """(.*?)"""', src, re.S).group(1)
sh={}
for name in ['COPY','CROP','GRADE','TRANSITION','RGB_SPLIT','BLUR','GLOW','LENS','SPLIT','NEGATIVE','ROTATE','LIGHT','BARS','EDGES','PARTICLES','ECHO']:
    sh[name]=head+re.search(r'const val %s = HEAD \+ """(.*?)"""'%name, src, re.S).group(1)
mask_head=re.search(r'const val MASK_HEAD = HEAD \+ """(.*?)"""', src, re.S).group(1)
for name in ['CLONES','PERSON']:
    sh[name]=head+mask_head+re.search(r'const val %s = MASK_HEAD \+ """(.*?)"""'%name, src, re.S).group(1)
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

# ---- Second batch (FxMath) ----
fps=25
lut="'clip((val-128)*2,0,255)'"
cases.append(dict(name='glow', shader='GLOW', ref=ff(f"format=gbrap,split[a][b];[b]lutrgb=r={lut}:g={lut}:b={lut},gblur=sigma={0.02*H}:planes=7[c];[a][c]blend=all_mode=screen:c0_opacity={a}:c1_opacity={a}:c2_opacity={a}:c3_opacity=0"),
  u={'uSize':[W,H],'uSigma':0.02*H,'uOpacity':a}))
cases.append(dict(name='fisheye', shader='LENS', ref=ff(f"format=gbrap,lenscorrection=k1={-0.5*a}:k2=0:i=bilinear"), u={'uSize':[W,H],'uK':-0.5*a}))
n=3; cw=round(W/n); ch=round(H/n)
cols=''.join(f'[s{i}]' for i in range(n)); rows=''.join(f'[r{i}]' for i in range(n))
cases.append(dict(name='split 3x3', shader='SPLIT', ref=ff(f"format=gbrap,scale={cw}:{ch},split={n}{cols};{cols}hstack=inputs={n},split={n}{rows};{rows}vstack=inputs={n},scale={W}:{H}"), u={'uSize':[W,H],'uN':n}))
cases.append(dict(name='negative', shader='NEGATIVE', ref=ff("format=gbrap,negate"), u={}))
t=0.36; amax=0.14*a; z=math.cos(amax)+math.sin(amax)*max(W,H)/min(W,H); ang=amax*math.sin(2*math.pi*t/1.2)
zw=max(W,round(W*z/2)*2); zh=max(H,round(H*z/2)*2)
cases.append(dict(name='swing', shader='ROTATE', ref=ff(f"scale={zw}:{zh},rotate=a='{amax}*sin(2*PI*t/1.2)':ow={W}:oh={H}:c=none", t), u={'uSize':[W,H],'uAngle':ang,'uZoom':z}))
def light(strip, rgb, scroll, mode, t, a=a):
    qw=max(2,round(strip*W/4)); qh=max(2,round(H/4))
    return (f"format=gbrap[m];color=c=black:s={qw}x{qh}:r={fps}:d={1/fps},format=gbrp,geq=r='{rgb[0]}':g='{rgb[1]}':b='{rgb[2]}',scale={strip*W}:{H}:flags=bilinear,loop=loop=-1:size=1,"
            f"setpts=N/({fps}*TB)+{t}/TB,crop=w={W}:h={H}:x='floor(({scroll})*{W})':y=0,format=gbrap[p];[m][p]blend=all_mode={mode}:c0_opacity={a}:c1_opacity={a}:c2_opacity={a}:c3_opacity=0:shortest=1")
u_="(3*X/W)"; v_="(Y/H)"
la=f"exp(-pow(({u_}-1.5)/0.22,2)-pow(({v_}-0.4)/0.7,2))"; lb=f"exp(-pow(({u_}-1.7)/0.12,2)-pow(({v_}-0.75)/0.3,2))"
t=1.0; sc=2*mod(t/2.5+0.25,1)
cases.append(dict(name='light leak', shader='LIGHT', ref=ff(light(3,[f"255*min(1,{la}+0.7*{lb})",f"255*min(1,0.5*{la}+0.21*{lb})",f"255*min(1,0.15*{la}+0.28*{lb})"],"2*mod(t/2.5+0.25,1)","screen",t), t),
  u={'uSize':[W,H],'uScroll':math.floor(sc*W),'uKind':0,'uOpacity':a}))
u_="(2*X/W)"; t=0.6; sc=mod(t/2,1)
cases.append(dict(name='rainbow', shader='LIGHT', ref=ff(light(2,[f"255*(0.5+0.5*cos(2*PI*({u_}-{p})))" for p in (0,1/3,2/3)],"mod(t/2,1)","screen",t,a*0.6), t),
  u={'uSize':[W,H],'uScroll':math.floor(sc*W),'uKind':1,'uOpacity':a*0.6}))
b=round(H*0.13*a)
cases.append(dict(name='bars', shader='BARS', ref=ff(f"drawbox=x=0:y=0:w=iw:h={b}:c=black:t=fill,drawbox=x=0:y=ih-{b}:w=iw:h={b}:c=black:t=fill"), u={'uSize':[W,H],'uBar':b}))
t=0.12; k=1-0.9*a  # dark half of a blink
cases.append(dict(name='strobe', shader='GRADE', ref=ff(f"drawbox=x=0:y=0:w=iw:h=ih:c=black@{0.9*a}:t=fill:enable='gte(mod(t,{1/6}),{0.5/6})'", t), u={'uR':[k,0,0],'uG':[0,k,0],'uB':[0,0,k]}))
sc_=0.5+2.5*a; tint=[0.35,0.85,1.0]; L=[0.299,0.587,0.114]; mx=[tint[i//3]*L[i%3] for i in range(9)]
cases.append(dict(name='edge glow', shader='EDGES', ref=ff(f"format=gbrap,split[a][b];[b]sobel=planes=7:scale={sc_},colorchannelmixer={mx[0]}:{mx[1]}:{mx[2]}:0:{mx[3]}:{mx[4]}:{mx[5]}:0:{mx[6]}:{mx[7]}:{mx[8]}:0[c];[a][c]blend=all_mode=screen:c3_opacity=0"),
  u={'uSize':[W,H],'uScale':sc_,'uTint':tint}))
# Echo: five earlier frames of moving footage and the current one, vs tmix on the same frames.
subprocess.run(['ffmpeg','-loglevel','error','-y','-f','lavfi','-i',f'testsrc2=s={W}x{H}:r=25:d=0.24','-frames:v','6','f%d.png'],check=True)
k=0.55+0.35*a; ew=[k**(5-j) for j in range(6)]
eref=base64.b64encode(subprocess.run(['ffmpeg','-loglevel','error','-framerate','25','-i','f%d.png','-vf',f"format=yuv444p,tmix=frames=6:weights='{' '.join(map(str,ew))}',format=rgb24",
  '-f','rawvideo','-pix_fmt','rgb24','-'],capture_output=True,check=True).stdout[-W*H*3:]).decode()
frames={f'f{i}':base64.b64encode(open(f'f{i}.png','rb').read()).decode() for i in range(1,7)}
cases.append(dict(name='echo', shader='ECHO', input='f6', textures={f'uH{j}':f'f{j+1}' for j in range(5)}, ref=eref, u={f'uW{j}':ew[j]/sum(ew) for j in range(6)}))
# Person effects: the shaders with a made-up mask (soft ellipse, ring outline) vs the Windows filter chain (RenderGraph.person).
import numpy as np
from PIL import Image
N=256
yy,xx=np.mgrid[0:N,0:N]; d=np.hypot((xx+0.5-0.45*N)/(0.18*N),(yy+0.5-0.5*N)/(0.32*N))
m0=np.clip((1.15-d)/0.3,0,1); ring=np.clip(1-np.abs(d-1.25)/0.12,0,1); cut=np.maximum(m0,ring)
lay=np.stack([m0,ring,cut,np.ones_like(m0)],-1)
Image.fromarray((lay*255+0.5).astype(np.uint8),'RGBA').save('layers.png')
for i,ch in enumerate([m0,ring,cut]):
    Image.fromarray(np.dstack([np.full((N,N,3),255,np.uint8),(ch*255+0.5).astype(np.uint8)]),'RGBA').save(f'm{i}.png')
def ffp(graph, mask, fmt='rgb24'):
    cmd=['ffmpeg','-loglevel','error','-i','in.png','-i',mask,'-filter_complex',graph+f',format={fmt}','-frames:v','1','-f','rawvideo','-pix_fmt',fmt,'-']
    return base64.b64encode(subprocess.run(cmd,capture_output=True,check=True).stdout).decode()
up=f'setsar=1,scale={W}:{H}:flags=bilinear,format=rgba'
cases.append(dict(name='person outline', shader='PERSON', person='outline', ref=ffp(f'[1]{up}[o];[0]format=yuva444p[p];[p][o]overlay=0:0:format=auto','m1.png'), u={'uOutline':1,'uBlur':0,'uCut':0}))
sig=0.6*0.025*H; sp_=max(1,sig/4)
cases.append(dict(name='person blur background', shader='PERSON', person='blur', blur={'uSigma':sig/sp_,'step':sp_},
  ref=ffp(f'[1]{up},alphaextract[m];[0]format=yuva444p,split[a][b];[a]gblur=sigma={sig}[c];[b][m]alphamerge[bp];[c][bp]overlay=0:0:format=auto','m0.png'), u={'uOutline':0,'uBlur':1,'uCut':0}))
shift=0.16+0.18*0.5; dx=round(shift*W)
cases.append(dict(name='person clones', shader='CLONES', person='clones', ref=ffp(f'[1]{up},alphaextract,split[m1][m2];[0]format=yuva444p,split=3[ka][kb][kc];[kb][m1]alphamerge,split[kl][kr];'
  f'[ka][kl]overlay=x=-{dx}:y=0:format=auto[k1];[k1][kr]overlay=x={dx}:y=0:format=auto[k2];[kc][m2]alphamerge[kp];[k2][kp]overlay=0:0:format=auto','m0.png'), u={'uShift':shift}))
cases.append(dict(name='person cut-out (alpha)', shader='PERSON', person='cut', ref=ffp(f'[1]{up},alphaextract[c];[0]format=yuva444p[p];[p][c]alphamerge','m2.png','rgba'), u={'uOutline':0,'uBlur':0,'uCut':1}))
oc=os.path.join(os.path.dirname(os.path.abspath(__file__)),'../../core/build/overlay-cases.json')
overlays=json.load(open(oc)) if os.path.isfile(oc) else []
json.dump(dict(layers=base64.b64encode(open('layers.png','rb').read()).decode(), vert=vert, shaders=sh, W=W, H=H, overlays=overlays, frames=frames, input=base64.b64encode(open('in.png','rb').read()).decode(),
   grey=base64.b64encode(open('grey.png','rb').read()).decode(), cases=cases), open('cases.json','w'))
print(len(cases),'cases')
